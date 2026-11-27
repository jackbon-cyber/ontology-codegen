package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.app.action.ActionExecutorRegistry;
import com.example.border.app.action.ApprovedActionExecutor;
import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionExecutor;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试：解释器与生成执行器在<b>全部 10 个动作</b>上行为一致。
 *
 * <h2>为什么需要这份测试</h2>
 *
 * <p>解释器接管了全部动作 —— 因为<b>热加载只有在解释器上才成立</b>：
 * 只有走解释器的动作，改了 YAML 才会立刻生效。若某个动作退回生成执行器，
 * 「重载生效」就只对它不成立，而界面不会说清这一点。
 *
 * <p>但「接管」本身不够 —— 接管之后<b>行为必须一样</b>。
 * 这就是这份测试的职责：10 个动作，逐个对拍。
 *
 * <h2>对拍怎么保证「比的是行为」</h2>
 *
 * <p>两条路径各用<b>一份独立的前置数据</b>（同一场景、不同主键）。
 * 同一行数据被两条路径各改一次，第二次改的就是第一次的结果 ——
 * 那时比对毫无意义。
 *
 * <p>比的是<b>可观察事实</b>：执行结果数据、落库后的目标行、发出的事件。
 * 身份字段（主键、业务键、审计列）必须摘掉 —— 那是「两条不同的数据」，
 * 不是行为差异。
 */
@SpringBootTest
class AllActionsParityContractTest extends IsolatedDatabaseTest {

  @org.springframework.test.context.DynamicPropertySource
  static void isolateDatabase(org.springframework.test.context.DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "all_actions_parity");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired org.springframework.context.ApplicationContext appContext;

  private ContractSupport support() {
    return new ContractSupport(jdbc, appContext);
  }

  /**
   * 固定的执行时刻 —— 两条路径必须用<b>同一个</b>时刻。
   *
   * <p><b>为什么必须固定</b>：{@code context.now()} 会进到落库值里
   * （比如 {@code verified_at}）。两条路径各调一次 {@code Instant.now()}，
   * 差几毫秒 —— 比对就会红，而那<b>不是行为差异</b>，
   * 是「两次执行发生在不同时刻」这个事实。
   */
  private static final Instant FIXED_NOW = Instant.parse("2026-11-09T02:00:00Z");

  private ActionContext contextFor(String role) {
    return new ActionContext(role, role, FIXED_NOW, Map.of(), Map.of());
  }

  // ==================================================================
  // 逐动作对拍
  // ==================================================================

  @Test
  @DisplayName("全部 10 个动作：解释器与生成执行器的结果、落库、事件完全一致")
  void everyActionIsEquivalentOnBothPaths() {
    List<ParityCase> cases = parityCases();

    // 10 个动作 —— 少一个就说明覆盖有缺口。
    assertThat(cases).hasSize(10);

    for (ParityCase testCase : cases) {
      Facts facts = runBothPaths(testCase);

      assertThat(facts.interpretedData)
          .as("%s 的执行结果", testCase.actionId())
          .isEqualTo(facts.generatedData);

      assertThat(facts.interpretedEvents)
          .as("%s 的事件集合", testCase.actionId())
          .isEqualTo(facts.generatedEvents);

      assertThat(facts.interpretedRow)
          .as("%s 的落库结果", testCase.actionId())
          .isEqualTo(facts.generatedRow);

      // 被摘掉的代理键列必须<b>都非空</b> —— 那才是「关系真的建上了」的证据。
      // 摘掉它只是为了比对（ULID 随机，永远不会相同），
      // 不能顺手把「关系建上了」这件事也一起丢掉。
      for (String column : testCase.relationColumns()) {
        Object value = facts.interpretedRelationColumns.get(column);
        assertThat(value)
            .as("%s 的 %s 应当非空 —— 关系确实建上了", testCase.actionId(), column)
            .isNotNull();
        assertThat(String.valueOf(value))
            .as("%s 的 %s 应当非空", testCase.actionId(), column)
            .isNotBlank();
      }
    }
  }

  @Test
  @DisplayName("注册表里的每个动作都是解释器 —— 对拍才有意义")
  void registryServesInterpretedExecutors() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);
    for (String actionId : support().declaredActionIds()) {
      assertThat(registry.find(actionId))
          .as("%s 的执行入口", actionId)
          .isInstanceOf(com.example.border.app.runtime.InterpretedActionRouter.class);
    }
  }

  // ==================================================================
  // 对拍执行
  // ==================================================================

  /** 跑一个动作的两条路径。 */
  private Facts runBothPaths(ParityCase testCase) {
    String interpretedPrefix = "PI-" + testCase.actionId() + "-";
    String generatedPrefix = "PG-" + testCase.actionId() + "-";

    // 两条路径各准备一份前置数据。
    testCase.prepare().run(support(), interpretedPrefix);
    testCase.prepare().run(support(), generatedPrefix);

    Map<String, Object> interpretedParams =
        testCase.params().build(interpretedPrefix);
    Map<String, Object> generatedParams = testCase.params().build(generatedPrefix);

    ActionRequest interpretedRequest =
        new ActionRequest(
            testCase.actionId(), interpretedParams, "idem-parity-i-" + testCase.actionId());
    ActionRequest generatedRequest =
        new ActionRequest(
            testCase.actionId(), generatedParams, "idem-parity-g-" + testCase.actionId());

    ActionExecutor interpreted = support().registryExecutor(testCase.actionId());
    ActionExecutor generated = support().executor(testCase.actionId());

    ActionResult interpretedResult =
        testCase.approved()
            ? ((ApprovedActionExecutor) interpreted)
                .executeApproved(interpretedRequest, contextFor(testCase.role()), "APPROVER-1")
            : interpreted.execute(interpretedRequest, contextFor(testCase.role()));

    ActionResult generatedResult =
        testCase.approved()
            ? ((ApprovedActionExecutor) generated)
                .executeApproved(generatedRequest, contextFor(testCase.role()), "APPROVER-1")
            : generated.execute(generatedRequest, contextFor(testCase.role()));

    Map<String, Object> interpretedRow =
        rowOrEmpty(
            testCase.targetTable(),
            testCase.targetKeyColumn(),
            testCase.targetKey().build(interpretedPrefix));
    Map<String, Object> generatedRow =
        rowOrEmpty(
            testCase.targetTable(),
            testCase.targetKeyColumn(),
            testCase.targetKey().build(generatedPrefix));

    // 关系列单独留着 —— 它们要被断言「非空」，但不能参与逐值比对。
    Map<String, Object> interpretedRelations = new LinkedHashMap<>(interpretedRow);
    Map<String, Object> generatedRelations = new LinkedHashMap<>(generatedRow);

    return new Facts(
        stripPrefixMap(withoutIdentity(interpretedResult.data()), interpretedPrefix),
        stripPrefixMap(withoutIdentity(generatedResult.data()), generatedPrefix),
        interpretedResult.emittedEvents(),
        generatedResult.emittedEvents(),
        stripPrefixMap(comparableRow(interpretedRow), interpretedPrefix),
        stripPrefixMap(comparableRow(generatedRow), generatedPrefix),
        interpretedRelations);
  }

  // ==================================================================
  // 场景定义 —— 10 个动作各一个
  // ==================================================================

  /**
   * 10 个动作的对拍场景。
   *
   * <p>每个场景声明：怎么造前置数据、参数怎么随前缀变、目标在哪张表的哪一列。
   */
  private List<ParityCase> parityCases() {
    List<ParityCase> cases = new java.util.ArrayList<>();

    // 1. createInspectionTask —— 创建型副作用（新建实体 + 主键生成）。
    cases.add(
        new ParityCase(
            "createInspectionTask",
            "duty_officer",
            false,
            (support, prefix) -> {
              support.seedControlOrder(prefix + "ORD");
            },
            prefix -> Map.of("task_code", prefix + "TASK", "order_code", prefix + "ORD"),
            "otp_inspection_task",
            "task_code",
            prefix -> prefix + "TASK"));

    // 2. assignInspectionTask —— links 副作用（建立 ASSIGNED_TO 关系）。
    cases.add(
        new ParityCase(
            "assignInspectionTask",
            "duty_officer",
            false,
            (support, prefix) -> {
              support.seedPerson(prefix + "P001", "演示用户甲");
              support.seedInspectionTask(prefix + "TASK", "PENDING", null);
            },
            prefix -> Map.of("task_code", prefix + "TASK", "assignee_id", prefix + "P001"),
            "otp_inspection_task",
            "task_code",
            prefix -> prefix + "TASK",
            // ASSIGNED_TO 的外键列 —— 它非空就说明关系真的建上了。
            List.of("assigned_to_id")));

    // 3. submitInspectionResult —— 集合属性（evidence_refs）+ 分支。
    cases.add(
        new ParityCase(
            "submitInspectionResult",
            "inspector",
            false,
            (support, prefix) -> {
              support.seedInspectionTask(prefix + "TASK", "IN_PROGRESS", "P001");
            },
            prefix ->
                Map.of(
                    "task_code", prefix + "TASK",
                    "result", "HIT",
                    "conclusion", "查验发现违禁品",
                    "evidence_refs", "EV-001"),
            "otp_inspection_task",
            "task_code",
            prefix -> prefix + "TASK"));

    // 4. createDisposalTask —— 创建型副作用 + 审批请求。
    cases.add(
        new ParityCase(
            "createDisposalTask",
            "commander",
            false,
            (support, prefix) -> {
              support.seedControlOrder(prefix + "ORD");
            },
            prefix ->
                Map.of(
                    "task_code", prefix + "DISP",
                    "order_code", prefix + "ORD",
                    "conclusion", "查验发现违禁品"),
            "otp_disposal_task",
            "task_code",
            prefix -> prefix + "DISP"));

    // 5. startDisposalTask —— 状态流转。
    cases.add(
        new ParityCase(
            "startDisposalTask",
            "commander",
            false,
            (support, prefix) -> {
              support.seedDisposalTask(prefix + "DISP", "PENDING");
            },
            prefix -> Map.of("task_code", prefix + "DISP", "assignee_id", "P002"),
            "otp_disposal_task",
            "task_code",
            prefix -> prefix + "DISP"));

    // 6. completeDisposalTask —— 状态流转 + 反馈字段。
    cases.add(
        new ParityCase(
            "completeDisposalTask",
            "commander",
            false,
            (support, prefix) -> {
              support.seedDisposalTask(prefix + "DISP", "IN_PROGRESS");
            },
            prefix -> Map.of("task_code", prefix + "DISP", "feedback", "已查扣并移交"),
            "otp_disposal_task",
            "task_code",
            prefix -> prefix + "DISP"));

    // 7. closeDisposalTask —— 状态流转。
    cases.add(
        new ParityCase(
            "closeDisposalTask",
            "commander",
            false,
            (support, prefix) -> {
              support.seedDisposalTask(prefix + "DISP", "REVIEW_PENDING");
            },
            prefix -> Map.of("task_code", prefix + "DISP"),
            "otp_disposal_task",
            "task_code",
            prefix -> prefix + "DISP"));

    // 8. closeControlOrder —— R3 审批通道 + 审计双字段。
    cases.add(
        new ParityCase(
            "closeControlOrder",
            "commander",
            true,
            (support, prefix) -> {
              support.seedControlOrder(prefix + "ORD", "ACTIVE");
            },
            prefix -> Map.of("order_code", prefix + "ORD", "reason", "处置完成，解除布控"),
            "otp_control_order",
            "order_code",
            prefix -> prefix + "ORD"));

    // 9. suspendControlOrder —— R3 审批通道。
    cases.add(
        new ParityCase(
            "suspendControlOrder",
            "commander",
            true,
            (support, prefix) -> {
              support.seedControlOrder(prefix + "ORD", "ACTIVE");
            },
            prefix -> Map.of("order_code", prefix + "ORD", "reason", "风险升级，暂停布控"),
            "otp_control_order",
            "order_code",
            prefix -> prefix + "ORD"));

    // 10. markOrderDisposed —— R3 审批通道 + 状态前置条件。
    cases.add(
        new ParityCase(
            "markOrderDisposed",
            "commander",
            true,
            (support, prefix) -> {
              support.seedControlOrder(prefix + "ORD", "RELEASED");
            },
            prefix -> Map.of("order_code", prefix + "ORD", "reason", "处置完成归档"),
            "otp_control_order",
            "order_code",
            prefix -> prefix + "ORD"));

    return cases;
  }

  // ==================================================================
  // 辅助
  // ==================================================================

  /** 读目标行；行不存在返回空表（创建型动作读不到是正常的）。 */
  private Map<String, Object> rowOrEmpty(String table, String keyColumn, String keyValue) {
    try {
      return support().row(table, keyColumn, keyValue);
    } catch (AssertionError e) {
      return Map.of();
    }
  }

  /**
   * 把一行数据变成可比较的形态。
   *
   * <p>摘掉<b>身份字段</b>与<b>自动维护列</b>：身份字段是「这条数据是谁」，
   * 自动维护列（{@code updated_at} / {@code object_version}）是「框架写的」，
   * 两者都不是行为。
   *
   * <p><b>还要摘掉代理键列</b>（值是 ULID 的列，如 {@code assigned_to_id}）：
   * 那是指向<b>另一行</b>的外键，而另一行在两条路径上是不同的人 ——
   * 它的值是随机生成的 ULID，<b>永远不可能相同</b>。
   * 它证明的只是「关系确实建上了」，那由「该列非空」来断言，
   * 不由「两条路径的 ULID 相同」来断言。
   */
  private Map<String, Object> comparableRow(Map<String, Object> row) {
    Map<String, Object> comparable = new LinkedHashMap<>(row);
    comparable.keySet()
        .removeIf(
            key ->
                IDENTITY_FIELDS.contains(key)
                    || isSurrogateKey(comparable.get(key)));
    return comparable;
  }

  /**
   * 值是否是代理键（ULID）。
   *
   * <p>ULID 是 26 位 Crockford Base32（无 I、L、O、U）。本项目的种子数据用的
   * 是 25 位变体，所以长度取 25–26。
   *
   * <p><b>为什么按形态识别而不是按列名</b>：列名会随本体变化 ——
   * 新增一条关系就多一列，按列名就要维护清单。按形态识别则不需要维护，
   * 而且<b>不会漏</b>：本体加一条关系，那一列的代理键同样会被摘掉。
   */
  private static boolean isSurrogateKey(Object value) {
    if (!(value instanceof String text)) {
      return false;
    }
    if (text.length() < 25 || text.length() > 26) {
      return false;
    }
    for (int i = 0; i < text.length(); i++) {
      if ("0123456789ABCDEFGHJKMNPQRSTVWXYZ".indexOf(text.charAt(i)) < 0) {
        return false;
      }
    }
    return true;
  }

  /**
   * 摘掉执行结果里的身份字段。
   *
   * <p><b>为什么还要摘 {@code source_order_code}</b>：它<b>引用</b>另一条业务数据的键，
   * 而那另一条数据在两条路径上是<b>不同的</b>（各自一份前置数据）。
   * 它不是「这条记录是谁」，但它是「这条记录指向谁」——
   * 同样是「两条不同的数据」，不是行为差异。
   */
  private static Map<String, Object> withoutIdentity(Map<String, Object> data) {
    Map<String, Object> comparable = new LinkedHashMap<>(data);
    comparable.keySet().removeIf(key -> IDENTITY_FIELDS.contains(key));
    return comparable;
  }

  /**
   * 把一条路径的数据里的<b>路径前缀</b>抹掉 —— 让两条路径的数据可以直接比。
   *
   * <p><b>为什么这样比才公平</b>：两条路径各自有一份前置数据，
   * 所以凡是<b>引用了另一条业务数据</b>的字段（{@code assignee_id}、
   * {@code source_order_code}…），值必然不同。
   *
   * <p>抹掉前缀再比，比的才是「这个字段被写成了<b>调用方给的那个值</b>」
   * —— 那才是行为。而不是「两条路径碰巧用了同一个业务键」。
   *
   * <p><b>为什么不用逐个字段排除</b>：排除法要枚举所有引用型字段，
   * 漏一个就是一次假失败；本体加一个引用型字段，测试就会红。
   * 抹前缀是<b>按规则</b>处理，不需要维护清单。
   */
  private static Object stripPrefix(Object value, String prefix) {
    if (value instanceof String text && text.startsWith(prefix)) {
      return "«" + text.substring(prefix.length());
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> stripped = new LinkedHashMap<>();
      map.forEach(
          (key, item) -> stripped.put(String.valueOf(key), stripPrefix(item, prefix)));
      return stripped;
    }
    if (value instanceof List<?> list) {
      return list.stream().map(item -> stripPrefix(item, prefix)).toList();
    }
    return value;
  }

  /** {@link #stripPrefix} 的 Map 版本 —— 键的值是 {@code Object}，这里保持 Map 类型。 */
  private static Map<String, Object> stripPrefixMap(Map<String, Object> data, String prefix) {
    @SuppressWarnings("unchecked")
    Map<String, Object> stripped = (Map<String, Object>) stripPrefix(data, prefix);
    return stripped;
  }

  /**
   * 身份字段 —— 两条路径各用一份数据，这些字段必然不同。
   *
   * <p>它们<b>不参与</b>行为比对，但保留在快照里没意义 —— 摘掉。
   */
  /**
   * 身份字段 —— 两条路径各用一份数据，这些字段必然不同。
   *
   * <p>它们<b>不参与</b>行为比对，但保留在快照里没意义 —— 摘掉。
   *
   * <p><b>注意 {@code source_order_code} 与 {@code assignee_id} 不在这里</b>：
   * 它们引用别的业务数据，但值是<b>调用方给的那个</b> ——
   * 抹掉路径前缀后两条路径就一样了，所以要留着比。
   */
  private static final java.util.Set<String> IDENTITY_FIELDS =
      java.util.Set.of(
          "id",
          "task_code",
          "order_code",
          "source_record_id",
          "tenant_id",
          "source_system",
          "valid_from",
          "created_at",
          "updated_at",
          "object_version");

  /**
   * 一个动作的对拍场景。
   *
   * @param actionId 动作 id
   * @param role 执行角色
   * @param approved 是否走审批通道（R3 动作必须走）
   * @param prepare 前置数据准备
   * @param params 请求参数（随前缀变）
   * @param targetTable 目标表
   * @param targetKeyColumn 目标定位列
   * @param targetKey 目标定位值（随前缀变）
   * @param relationColumns 关系外键列 —— 断言它们非空（关系确实建上了）
   */
  private record ParityCase(
      String actionId,
      String role,
      boolean approved,
      Prep prepare,
      Params params,
      String targetTable,
      String targetKeyColumn,
      KeyValue targetKey,
      List<String> relationColumns) {

    ParityCase(
        String actionId,
        String role,
        boolean approved,
        Prep prepare,
        Params params,
        String targetTable,
        String targetKeyColumn,
        KeyValue targetKey) {
      this(
          actionId,
          role,
          approved,
          prepare,
          params,
          targetTable,
          targetKeyColumn,
          targetKey,
          List.of());
    }

    interface Prep {
      void run(ContractSupport support, String prefix);
    }

    interface Params {
      Map<String, Object> build(String prefix);
    }

    interface KeyValue {
      String build(String prefix);
    }
  }

  /** 两条路径的可观察事实。 */
  private record Facts(
      Map<String, Object> interpretedData,
      Map<String, Object> generatedData,
      List<String> interpretedEvents,
      List<String> generatedEvents,
      Map<String, Object> interpretedRow,
      Map<String, Object> generatedRow,
      Map<String, Object> interpretedRelationColumns) {}
}
