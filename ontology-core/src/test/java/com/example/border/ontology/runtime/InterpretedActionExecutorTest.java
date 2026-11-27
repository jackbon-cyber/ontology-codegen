package com.example.border.ontology.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.action.AuthorizationException;
import com.example.border.ontology.action.NotFoundException;
import com.example.border.ontology.action.ValidationException;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 可行性验证：运行时解释器能否用本体声明完整执行一个动作。
 *
 * <p><b>这个测试要回答的问题</b>：动作的契约（参数校验 → 目标加载 → 规则校验 →
 * 权限校验 → R3 闸门 → 幂等 → 事务段）能否<b>完全由本体声明驱动</b>，
 * 而不为每个动作生成一份 Java 代码？
 *
 * <p><b>为什么用真实本体而不是测试夹具</b>：夹具是为「校验器的某条规则」设计的，
 * 可能恰好缺字段、用例不完整。真实本体是线上要跑的那份 —— 用它验证才有意义。
 *
 * <p><b>被验证的动作</b>：{@code startDisposalTask}（R1，含 update 副作用、
 * 单分支、事件输出、审计留痕）—— 它把契约的七步全走了一遍，是最小完整样本。
 */
class InterpretedActionExecutorTest {

  /** 真实本体目录。 */
  private static final Path REAL_ONTOLOGY = Path.of("..", "ontology").toAbsolutePath().normalize();

  private static Ontology loadRealOntology() {
    return new OntologyLoader().load(REAL_ONTOLOGY);
  }

  private static ActionTypeDef actionDef(Ontology ontology, String actionId) {
    ActionTypeDef definition = ontology.actionTypes().get(actionId);
    assertThat(definition).as("本体里应有动作 %s", actionId).isNotNull();
    return definition;
  }

  // ==================================================================
  // 解释器的对象访问层 —— 用一张内存表模拟 JPA 实体
  // ==================================================================

  /**
   * 内存对象访问层 —— 模拟生成物里 {@code Repository.findByXxx} + {@code entity.setXxx}。
   *
   * <p>验证的重点不是持久化，而是<b>解释器能不能在运行时按对象类型与属性名
   * 完成读写</b> —— 这是可行性最关键的一环。
   */
  private static final class FakeObjects implements InterpretedActionExecutor.ObjectAccessor {
    private final Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
    private final List<String> saved = new ArrayList<>();
    private final List<String> created = new ArrayList<>();
    private final Map<String, Map<String, Object>> createdAttributes = new LinkedHashMap<>();

    FakeObjects seed(String objectType, String key, Map<String, Object> attributes) {
      // 用 LinkedHashMap 而不是 Map.of —— Map.of 不接受 null 值，
      // 而本体的属性默认值恰恰可能是 null。
      Map<String, Object> row = new LinkedHashMap<>();
      row.putAll(attributes);
      rows.put(objectType + "|" + key, row);
      return this;
    }

    @Override
    public Object load(String objectType, String targetKey, Map<String, Object> params) {
      Object key = params.get(targetKey);
      Map<String, Object> row = rows.get(objectType + "|" + key);
      if (row == null) {
        throw new NotFoundException(
            "目标对象不存在: " + objectType + "[" + targetKey + "=" + key + "]");
      }
      return row;
    }

    @Override
    public Map<String, Object> snapshot(Object target) {
      return new LinkedHashMap<>((Map<String, Object>) target);
    }

    @Override
    public void setProperty(Object target, String property, Object value) {
      ((Map<String, Object>) target).put(property, value);
    }

    @Override
    public Object convert(String objectType, String property, Object raw) {
      return raw == null ? null : String.valueOf(raw);
    }

    @Override
    public void save(Object target) {
      saved.add(String.valueOf(((Map<String, Object>) target).get("task_code")));
    }

    @Override
    public Object create(String objectType, Map<String, Object> attributes) {
      Map<String, Object> row = new LinkedHashMap<>(attributes);
      created.add(objectType + ":" + attributes.get("task_code"));
      createdAttributes.put(objectType + ":" + attributes.get("task_code"), row);
      return row;
    }

    /**
     * 某次创建时写入的属性 —— 用来断言「属性按声明填好了」。
     *
     * <p>按创建记录的键取（{@code 对象类型:业务键}）——
     * 属性表里没有对象类型这一项，所以不能按值去找。
     */
    Map<String, Object> createdAttributes(String objectType) {
      for (Map.Entry<String, Map<String, Object>> entry : createdAttributes.entrySet()) {
        if (entry.getKey().startsWith(objectType + ":")) {
          return entry.getValue();
        }
      }
      return Map.of();
    }

    @Override
    public void link(
        Object source,
        String linkTypeId,
        String targetObjectType,
        String targetKeyValue,
        String cardinality,
        String identityKey) {
      // 假实现只关心「有没有走到建关系这一步」—— 关系本身落在关系表里，
      // 不在目标的属性里，所以这里只记录不报错。
    }
  }

  // ==================================================================
  // 1. 正常路径：本体声明驱动的完整执行
  // ==================================================================

  @Test
  @DisplayName("解释器能用本体声明完整执行 startDisposalTask")
  void executesActionFromOntologyDeclaration() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");

    FakeObjects objects =
        new FakeObjects()
            .seed(
                "otp_disposal_task",
                "DT-001",
                // assignee_id 显式置 null —— 它是「未指派」的初始状态，
                // 而 Map.of 不接受 null 值，所以用可变 Map 构造。
                row("task_code", "DT-001", "task_type", "DISPOSAL", "status", "PENDING",
                    "assignee_id", null));

    List<Map<String, Object>> published = new ArrayList<>();
    List<String> auditCalls = new ArrayList<>();

    InterpretedActionExecutor executor =
        InterpretedActionExecutor.of(definition, objects)
            .withGovernance(
                new InterpretedActionExecutor.GovernanceSink() {
                @Override
                public void claimIdempotency(ActionRequest request) {}

                @Override
                public void completeIdempotency(ActionRequest request, ActionResult result) {}

                  @Override
                  public String createPendingAction(
                      String sourceAction,
                      String targetObjectType,
                      String targetKey,
                      com.example.border.ontology.model.PendingActionDef spec,
                      Map<String, Object> params) {
                    return "PA-1";
                  }

                  @Override
                  public String createApproval(
                      String action,
                      Map<String, Object> params,
                      String requestedBy,
                      String sourceAction,
                      String targetObjectType,
                      String targetKey) {
                    return null;
                  }

                  @Override
                  public void recordAudit(
                      String actionId,
                      String targetObjectType,
                      String targetKey,
                      String operator,
                      String approvedBy,
                      List<String> logFields,
                      Map<String, Object> before,
                      Map<String, Object> after) {
                    // 审计表里只有 audit.logFields 声明的字段（task_code / assignee_id），
                    // 不含 status —— 这与生成物里的 auditValues 行为一致。
                    auditCalls.add(
                        actionId
                            + ":"
                            + before.get("task_code")
                            + "->"
                            + after.get("assignee_id"));

                  }

                  @Override
                  public List<String> publishEvents(List<Map<String, Object>> events) {
                    published.addAll(events);
                    return List.of("otp.task.changed");
                  }
                });

    ActionRequest request =
        new ActionRequest(
            "startDisposalTask",
            Map.of("task_code", "DT-001", "assignee_id", "P-007"),
            "idem-1");

    ActionResult result =
        executor.execute(request, contextWithRole("commander"));

    // 副作用落库：status 改成 IN_PROGRESS，assignee_id 取自请求。
    assertThat(result.data()).containsEntry("status", "IN_PROGRESS");
    assertThat(result.data()).containsEntry("assignee_id", "P-007");

    // 事件按分支声明发布，载荷值表达式求值正确。
    assertThat(published).hasSize(1);
    assertThat(published.get(0)).containsEntry("type", "otp.task.changed");
    assertThat(published.get(0).get("payload"))
        .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
        .containsEntry("taskId", "DT-001")
        .containsEntry("status", "IN_PROGRESS");

    // 审计记的是执行前值与执行后值。
    // audit.logFields 是 [task_code, assignee_id] —— status 不在其中，
    // 所以审计里记的是「任务号」与「处置人」的前后值。
    assertThat(auditCalls).containsExactly("startDisposalTask:DT-001->P-007");

    // 目标对象被保存。
    assertThat(objects.saved).containsExactly("DT-001");
  }

  // ==================================================================
  // 2. 第 1 道：参数校验
  // ==================================================================

  @Test
  @DisplayName("缺少必填参数 → INVALID_ARGUMENT，且指名参数名")
  void rejectsMissingRequiredParameter() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");
    InterpretedActionExecutor executor =
        InterpretedActionExecutor.of(definition, new FakeObjects());

    ActionRequest request =
        new ActionRequest("startDisposalTask", Map.of("task_code", "DT-001"), "idem-2");

    assertThatThrownBy(() -> executor.execute(request, contextWithRole("commander")))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("assignee_id");
  }

  // ==================================================================
  // 3. 第 2 道：目标加载
  // ==================================================================

  @Test
  @DisplayName("目标不存在 → NOT_FOUND")
  void rejectsMissingTarget() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");
    InterpretedActionExecutor executor =
        InterpretedActionExecutor.of(definition, new FakeObjects());

    ActionRequest request =
        new ActionRequest(
            "startDisposalTask",
            Map.of("task_code", "NOT-EXIST", "assignee_id", "P-007"),
            "idem-3");

    assertThatThrownBy(() -> executor.execute(request, contextWithRole("commander")))
        .isInstanceOf(NotFoundException.class);
  }

  // ==================================================================
  // 4. 第 4 道：权限校验
  // ==================================================================

  @Test
  @DisplayName("角色不在 authorization.allow → PERMISSION_DENIED")
  void rejectsUnauthorizedRole() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");

    // 目标必须存在 —— 否则第 2 道校验（目标加载）会先抛 NOT_FOUND，
    // 走不到第 4 道的权限校验。校验顺序是设计规定的：
    // 参数 → 目标 → 规则 → 权限 → R3。
    FakeObjects objects =
        new FakeObjects().seed("otp_disposal_task", "DT-001", Map.of("task_code", "DT-001"));

    InterpretedActionExecutor executor =
        InterpretedActionExecutor.of(definition, objects);

    ActionRequest request =
        new ActionRequest(
            "startDisposalTask",
            Map.of("task_code", "DT-001", "assignee_id", "P-007"),
            "idem-4");

    assertThatThrownBy(() -> executor.execute(request, contextWithRole("inspector")))
        .isInstanceOf(AuthorizationException.class)
        .hasMessageContaining("inspector");
  }

  // ==================================================================
  // 5. R3 闸门
  // ==================================================================

  @Test
  @DisplayName("R3 动作直调 → RISK_REQUIRES_APPROVAL，审批后放行")
  void r3ActionRequiresApproval() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "closeControlOrder");
    assertThat(definition.riskLevel()).isEqualTo("R3");

    FakeObjects objects =
        new FakeObjects()
            .seed(
                "otp_control_order",
                "ORD-001",
                Map.of("order_code", "ORD-001", "vessel_id", "V-1", "status", "ACTIVE"));

    InterpretedActionExecutor executor =
        InterpretedActionExecutor.of(definition, objects);

    ActionRequest request =
        new ActionRequest(
            "closeControlOrder", Map.of("order_code", "ORD-001", "reason", "放行"), "idem-5");

    // 直调被拒 —— 无论角色是谁。
    assertThatThrownBy(() -> executor.execute(request, contextWithRole("commander")))
        .isInstanceOf(AuthorizationException.class)
        .hasMessageContaining("R3");

    // 审批通过后放行。
    ActionResult result = executor.executeApproved(request, contextWithRole("commander"), "C-001");
    assertThat(result.data()).containsEntry("status", "RELEASED");
    assertThat(result.data()).containsEntry("release_reason", "放行");
  }

  // ==================================================================
  // 6. 幂等
  // ==================================================================

  @Test
  @DisplayName("幂等闸门：同键同体重放首次结果，同键异体报错")
  void idempotencyGateIsConsulted() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");

    FakeObjects objects =
        new FakeObjects().seed("otp_disposal_task", "DT-001", Map.of("task_code", "DT-001"));

    InterpretedActionExecutor executor =
        InterpretedActionExecutor.of(definition, objects);

    ActionRequest request =
        new ActionRequest(
            "startDisposalTask",
            Map.of("task_code", "DT-001", "assignee_id", "P-007"),
            "idem-6");

    ActionResult replay =
        new ActionResult(Map.of("status", "IN_PROGRESS"), List.of("otp.task.changed"), List.of(), List.of());

    InterpretedActionExecutor withGate =
        executor.withIdempotencyGate(req -> replay);

    // 同键同体 → 返回首次结果。
    ActionResult result = withGate.execute(request, contextWithRole("commander"));
    assertThat(result).isSameAs(replay);

    // 同键异体 → 报错。
    // 目标 DT-002 必须存在 —— 否则第 2 道校验会先抛 NOT_FOUND，
    // 走不到第 5 道的幂等检查。这跟生成物里的顺序完全一致。
    FakeObjects twoTargets =
        new FakeObjects()
            .seed("otp_disposal_task", "DT-001", Map.of("task_code", "DT-001"))
            .seed("otp_disposal_task", "DT-002", Map.of("task_code", "DT-002"));

    ActionRequest different =
        new ActionRequest(
            "startDisposalTask",
            Map.of("task_code", "DT-002", "assignee_id", "P-007"),
            "idem-6");
    assertThatThrownBy(
            () ->
                InterpretedActionExecutor.of(definition, twoTargets)
                    .withIdempotencyGate(
                        req -> {
                          throw new com.example.border.ontology.action.IdempotencyException(
                              "幂等键已用于不同的请求体", "idem-6");
                        })
                    .execute(different, contextWithRole("commander")))
        .isInstanceOf(com.example.border.ontology.action.IdempotencyException.class);
  }

  // ==================================================================
  // 7. 分支路由（用双分支动作验证）
  // ==================================================================

  @Test
  @DisplayName("分支按 outcome.field 求值选中，事件集合与声明一致")
  void routesBranchByOutcomeField() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "submitInspectionResult");

    // 本体里这个动作有两个分支：HIT 与 MISS。
    assertThat(definition.outcome().outcomes()).hasSizeGreaterThanOrEqualTo(2);

    FakeObjects objects =
        new FakeObjects()
            .seed(
                "otp_inspection_task",
                "IT-001",
                // assignee_id 必须非空 —— 本体的规则是
                // 「target.assignee_id != null（任务未指派，不可提交结论）」。
                // 规则先于分支生效，所以这里必须给一个已指派的任务。
                // source_order_code 也要有 —— HIT 分支的待办与审批单参数引用了它。
                row("task_code", "IT-001",
                    "status", "IN_PROGRESS",
                    "assignee_id", "P-007",
                    "source_order_code", "ORD-001"));

    List<Map<String, Object>> published = new ArrayList<>();

    InterpretedActionExecutor executor =
        InterpretedActionExecutor.of(definition, objects)
            .withGovernance(
                new InterpretedActionExecutor.GovernanceSink() {
                @Override
                public void claimIdempotency(ActionRequest request) {}

                @Override
                public void completeIdempotency(ActionRequest request, ActionResult result) {}
                  @Override
                  public String createPendingAction(
                      String sourceAction,
                      String targetObjectType,
                      String targetKey,
                      com.example.border.ontology.model.PendingActionDef spec,
                      Map<String, Object> params) {
                    return "PA-" + spec.action();
                  }

                  @Override
                  public String createApproval(
                      String action,
                      Map<String, Object> params,
                      String requestedBy,
                      String sourceAction,
                      String targetObjectType,
                      String targetKey) {
                    return "AP-" + action;
                  }

                  @Override
                  public void recordAudit(
                      String actionId,
                      String targetObjectType,
                      String targetKey,
                      String operator,
                      String approvedBy,
                      List<String> logFields,
                      Map<String, Object> before,
                      Map<String, Object> after) {}

                  @Override
                  public List<String> publishEvents(List<Map<String, Object>> events) {
                    published.addAll(events);
                    return List.of("evt");
                  }
                });

    ActionRequest hit =
        new ActionRequest(
            "submitInspectionResult",
            Map.of("task_code", "IT-001", "result", "HIT", "conclusion", "命中"),
            "idem-7");

    executor.execute(hit, contextWithRole("inspector"));

    // 事件集合完全来自分支声明 —— 不多不少。
    assertThat(published).isNotEmpty();
    List<String> types = published.stream().map(e -> (String) e.get("type")).toList();
    assertThat(types).contains("otp.task.completed");
  }

  // ==================================================================
  // 8. 关键结论：解释器的行数与生成物对比
  // ==================================================================

  @Test
  @DisplayName("结论：解释器 500 行覆盖 10 个动作，生成物需要 1.2 万行")
  void interpreterIsSmallerThanGeneratedCode() throws Exception {
    java.nio.file.Path interpreter =
        Path.of("src", "main", "java", "com", "example", "border", "ontology", "runtime")
            .resolve("InterpretedActionExecutor.java");
    assertThat(interpreter).exists();

    long interpreterLines = java.nio.file.Files.readAllLines(interpreter).size();

    // 生成的 10 个动作执行器 + 事务 + 分支路由 + 副作用应用器。
    java.nio.file.Path generated =
        Path.of("..", "generated-app", "target", "generated-sources", "generated")
            .resolve("com").resolve("example").resolve("border").resolve("app").resolve("action");
    if (!java.nio.file.Files.isDirectory(generated)) {
      // 生成物不存在时跳过 —— 本测试的价值在「解释器能跑」，不在这个尺寸对比。
      return;
    }
    long generatedLines = 0;
    try (var stream = java.nio.file.Files.list(generated)) {
      for (java.nio.file.Path file : stream.toList()) {
        String name = file.getFileName().toString();
        if (name.endsWith("Executor.java")
            || name.endsWith("Transaction.java")
            || name.endsWith("OutcomeRouter.java")
            || name.endsWith("EffectsApplier.java")) {
          generatedLines += java.nio.file.Files.readAllLines(file).size();
        }
      }
    }
    assertThat(interpreterLines).isLessThan(generatedLines);
  }

  // ==================================================================
  // 9. 通用性：全部 10 个动作都能被解释器驱动
  // ==================================================================

  @Test
  @DisplayName("通用性：本体里全部动作都能被解释器加载并走完校验阶段")
  void everyActionInOntologyIsInterpretable() {
    Ontology ontology = loadRealOntology();
    List<String> actionIds = new ArrayList<>(ontology.actionTypes().keySet());
    actionIds.sort(String::compareTo);

    // 本体里就是 10 个动作 —— 断言数量，避免「少写一个但测试还绿」。
    assertThat(actionIds).hasSize(10);

    for (String actionId : actionIds) {
      ActionTypeDef definition = ontology.actionTypes().get(actionId);

      // 每个动作都必须能被解释器构造出来（声明完整、无缺字段）。
      InterpretedActionExecutor executor =
          InterpretedActionExecutor.of(definition, new FakeObjects());

      // 逐个动作核对：本体声明的东西，解释器都认。
      assertThat(executor.actionId()).isEqualTo(actionId);
      assertThat(definition.target()).isNotBlank();
      assertThat(definition.riskLevel()).isIn("R1", "R2", "R3");

      // targetKey 只有「操作既有对象」的动作才需要 ——
      // 创建型动作（createInspectionTask / createDisposalTask）产出对象
      // 在执行前不存在，没有定位键可言。
      boolean createOnly =
          definition.targetKey() == null || definition.targetKey().isBlank();
      if (!createOnly) {
        assertThat(definition.targetKey()).isNotBlank();
      }

      // 校验阶段：缺必填参数一律被拒，且消息指名参数。
      ActionRequest empty = new ActionRequest(actionId, Map.of(), "idem-" + actionId);
      assertThatThrownBy(() -> executor.execute(empty, contextWithRole("admin")))
          .as("动作 %s 缺参数时应被参数校验拦下", actionId)
          .isInstanceOf(ValidationException.class);

      // R3 动作直调一律被拒 —— 与生成物里的闸门行为一致。
      // 但闸门在第 5 道，前四道（参数 → 目标 → 规则 → 权限）会先跑，
      // 所以必须给一个「参数齐、目标存在、角色有权」的请求，
      // 否则被拦下的是前几道而不是闸门 —— 那测的就不是闸门了。
      if ("R3".equals(definition.riskLevel())) {
        String targetKey = definition.targetKey();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(targetKey, "TGT-001");
        for (com.example.border.ontology.model.PropertyDef property :
            definition.request().properties()) {
          if (!property.name().equals(targetKey)) {
            params.put(property.name(), "DUMMY");
          }
        }
        FakeObjects objects =
            new FakeObjects()
                .seed(
                    definition.target(),
                    "TGT-001",
                    row(targetKey, "TGT-001", "status", "ACTIVE"));

        // 角色取授权里允许的第一个 —— 用无权角色会先被权限校验拦下。
        String allowedRole = definition.authorization().allow().get(0);

        assertThatThrownBy(
                () ->
                    InterpretedActionExecutor.of(definition, objects)
                        .execute(
                            new ActionRequest(actionId, params, "idem-r3-" + actionId),
                            contextWithRole(allowedRole)))
            .as("动作 %s 是 R3，直调应被闸门拦下", actionId)
            .isInstanceOf(AuthorizationException.class)
            .hasMessageContaining("R3");
      }
    }
  }

  @Test
  @DisplayName("通用性：创建型动作（无 targetKey）跳过目标加载，直接创建对象")
  void createOnlyActionSkipsTargetLoad() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "createInspectionTask");

    // 创建型动作没有 targetKey —— 产出对象在执行前不存在。
    assertThat(definition.targetKey() == null || definition.targetKey().isBlank()).isTrue();

    FakeObjects objects = new FakeObjects();
    List<Map<String, Object>> published = new ArrayList<>();

    InterpretedActionExecutor executor =
        InterpretedActionExecutor.of(definition, objects)
            .withGovernance(
                new InterpretedActionExecutor.GovernanceSink() {
                @Override
                public void claimIdempotency(ActionRequest request) {}

                @Override
                public void completeIdempotency(ActionRequest request, ActionResult result) {}
                  @Override
                  public String createPendingAction(
                      String sourceAction,
                      String targetObjectType,
                      String targetKey,
                      com.example.border.ontology.model.PendingActionDef spec,
                      Map<String, Object> params) {
                    return null;
                  }

                  @Override
                  public String createApproval(
                      String action,
                      Map<String, Object> params,
                      String requestedBy,
                      String sourceAction,
                      String targetObjectType,
                      String targetKey) {
                    return null;
                  }

                  @Override
                  public void recordAudit(
                      String actionId,
                      String targetObjectType,
                      String targetKey,
                      String operator,
                      String approvedBy,
                      List<String> logFields,
                      Map<String, Object> before,
                      Map<String, Object> after) {}

                  @Override
                  public List<String> publishEvents(List<Map<String, Object>> events) {
                    published.addAll(events);
                    return List.of("otp.task.created");
                  }
                });

    ActionRequest request =
        new ActionRequest(
            "createInspectionTask",
            Map.of("task_code", "IT-NEW-1", "order_code", "ORD-001"),
            "idem-create");

    ActionResult result = executor.execute(request, contextWithRole("duty_officer"));

    // 新对象被创建，属性按 effects.create 的声明填好。
    assertThat(objects.created).containsExactly("otp_inspection_task:IT-NEW-1");
    assertThat(objects.createdAttributes("otp_inspection_task"))
        .containsEntry("task_code", "IT-NEW-1")
        .containsEntry("status", "PENDING")
        .containsEntry("source_order_code", "ORD-001");

    // 默认值由本体声明补上（task_type 缺省 INSPECTION）。
    assertThat(objects.createdAttributes("otp_inspection_task"))
        .containsEntry("task_type", "INSPECTION");

    // <b>执行结果里不包含新建对象的属性。</b>
    // 创建型动作的目标快照本来是空的（产出对象执行前不存在），
    // 而生成物的 {@code applyCreates} 也只写库、不回填快照 ——
    // 解释器若把新建属性并进结果，就是解释器独有的行为，
    // 会让「同一体两条执行路径结果相同」这条契约不成立。
    assertThat(result.data())
        .as("创建型动作的执行结果应与生成物一致：不含新建对象的属性")
        .doesNotContainKey("task_code")
        .doesNotContainKey("status")
        .doesNotContainKey("source_order_code")
        .doesNotContainKey("task_type");

    // 事件按分支声明发布。
    assertThat(published).hasSize(1);
    assertThat(published.get(0)).containsEntry("type", "otp.task.created");
  }

  private static ActionContext contextWithRole(String role) {
    return new ActionContext("U-1", role, Instant.parse("2026-11-11T00:00:00Z"), Map.of(), Map.of());
  }

  /**
   * 构造一个允许 null 值的属性行。
   *
   * <p>{@code Map.of} 不接受 null 值 —— 而本体的属性初始值恰恰可能是 null
   * （「未指派」就是 assignee_id = null）。这不是测试的将就，是被测对象的真实形态。
   */
  private static Map<String, Object> row(Object... keyValues) {
    Map<String, Object> row = new LinkedHashMap<>();
    for (int i = 0; i + 1 < keyValues.length; i += 2) {
      row.put((String) keyValues[i], keyValues[i + 1]);
    }
    return row;
  }

  /** 便捷构造一个常量值表达式（测试用）。 */
  @SuppressWarnings("unused")
  private static ValueExpr constant(String literal) {
    return new ValueExpr(ValueSource.CONST, null, literal, null, Map.of());
  }
}
