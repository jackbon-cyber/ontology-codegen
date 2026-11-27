package com.example.border.app.contract;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionExecutor;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.action.value.ValueResolver;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.ValueExpr;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试的共享支撑件 —— 数据准备、执行入口、期望值求值与快照比较。
 *
 * <p><b>为什么要有它</b>：分支、事件、副作用三类契约测试都要做同样的三件事：
 * 把目标对象摆到「动作可执行」的前置状态、执行动作、比较执行前后的可观察事实。
 * 这三件事各写一遍，三份测试就会在「前置状态怎么造」上出现细微差异 ——
 * 差异一旦存在，「某条契约在某份测试里通过」就不再等于「契约成立」。
 * 抽到这里，三份测试比的是同一套事实。
 *
 * <p><b>期望值不写死</b>：期望值由本体里的 {@code effects} 声明经
 * {@link ValueResolver} 求出，而不是在测试里硬编码一份「应该是 DONE」。
 * 硬编码的期望值只能证明「实现符合测试作者的预期」，
 * 从本体求出的期望值才能证明「实现符合本体」—— 这正是契约测试的意义。
 */
final class ContractSupport {

  /** 本体目录 —— 与生成插件同源，保证比的是本次真正用于生成的那份本体。 */
  static final Path ONTOLOGY_DIR = Path.of("..", "ontology").toAbsolutePath().normalize();

  /** 变更申请单的生成物路径（模块目录相对）。 */
  static final Path GENERATED_EVENT_DOC =
      Path.of("target", "generated-sources", "docs", "event-change-requests.md");

  /** 交付到仓库根 docs/ 的变更申请单路径。 */
  static final Path DELIVERED_EVENT_DOC = Path.of("..", "docs", "event-change-requests.md");

  /** 分支条件探针用的「一定不匹配」取值。 */
  static final String NO_MATCH = "§UNMATCHED§";

  /** 主键序号 —— 保证同一进程内主键不重复。 */
  private static final java.util.concurrent.atomic.AtomicInteger SEQUENCE =
      new java.util.concurrent.atomic.AtomicInteger();

  private final JdbcTemplate jdbc;
  private final ApplicationContext appContext;
  private final Ontology ontology;
  private final ValueResolver resolver = ValueResolver.of(Map.of());

  ContractSupport(JdbcTemplate jdbc, ApplicationContext appContext) {
    this.jdbc = jdbc;
    this.appContext = appContext;
    this.ontology = new OntologyLoader().load(ONTOLOGY_DIR);
  }

  // ------------------------------------------------------------------
  // 本体与求值
  // ------------------------------------------------------------------

  /** 本体快照。 */
  Ontology ontology() {
    return ontology;
  }

  /** 本体里声明的全部动作 id。 */
  List<String> declaredActionIds() {
    return List.copyOf(ontology.actionTypes().keySet());
  }

  /** 值求值器 —— 与生成物使用同一套语义。 */
  ValueResolver resolver() {
    return resolver;
  }

  /**
   * 按本体的值表达式求值 —— 与生成物同一套语义。
   *
   * <p>期望值从本体求，而不是在测试里写死 —— 这正是契约测试的意义。
   */
  Object resolve(ValueExpr expr, Map<String, Object> params) {
    return resolver.resolve(expr, context("admin", params, Instant.EPOCH), params);
  }

  /**
   * 关系的外键落在哪张表上。
   *
   * <p>规则与生成器 {@code RelationPlan} 一致：
   *
   * <ul>
   *   <li>未被 inverse 配对的 {@code many_to_one} —— 外键落在<b>源表</b>；
   *   <li>与 {@code one_to_many} 配对的 {@code many_to_one} —— 外键落在
   *       {@code one_to_many} 一侧（那才是持有方）；
   *   <li>{@code many_to_many} —— 落在中间表，两端都不占外键列。
   * </ul>
   */
  String linkFkOwner(com.example.border.ontology.model.LinkTypeDef linkType) {
    if ("many_to_many".equals(linkType.cardinality())) {
      // 中间表 —— 两端都不占外键列。
      return "";
    }
    if ("many_to_one".equals(linkType.cardinality())
        && linkType.inverse() != null
        && !linkType.inverse().isBlank()) {
      com.example.border.ontology.model.LinkTypeDef inverse =
          ontology.linkTypes().get(linkType.inverse());
      if (inverse != null && "one_to_many".equals(inverse.cardinality())) {
        // 配对关系由 one_to_many 一侧持有外键。
        return inverse.source();
      }
    }
    return linkType.source();
  }

  /** 动作声明；不存在时抛断言错误（说明本体与测试脱节了）。 */
  ActionTypeDef action(String actionId) {
    ActionTypeDef def = ontology.actionTypes().get(actionId);
    if (def == null) {
      throw new AssertionError("本体中没有动作 " + actionId);
    }
    return def;
  }

  /**
   * 把调用参数补齐成本体声明的完整形态 —— 缺省参数填默认值，未传参数显式置 {@code null}。
   *
   * <p>规则与生成执行器的 {@code withDefaults} 完全一致：
   * 不一致时，测试算出的期望值会与执行器实际写入的值不同，
   * 差异会被误判成「副作用没按声明生效」。
   */
  Map<String, Object> withDefaults(ActionTypeDef def, Map<String, Object> params) {
    Map<String, Object> result = new LinkedHashMap<>(params);
    if (!def.hasRequest()) {
      return result;
    }
    for (PropertyDef property : def.request().properties()) {
      if (!result.containsKey(property.name())) {
        result.put(property.name(), property.defaultValue());
      }
    }
    return result;
  }

  // ------------------------------------------------------------------
  // 执行
  // ------------------------------------------------------------------

  /** 直调执行一个动作。 */
  ActionResult execute(String actionId, Map<String, Object> params, String role, String idem) {
    return execute(actionId, params, role, idem, Instant.now());
  }

  /** 直调执行一个动作，并指定执行时刻。 */
  ActionResult execute(
      String actionId, Map<String, Object> params, String role, String idem, Instant now) {
    return executor(actionId)
        .execute(new ActionRequest(actionId, params, idem), context(role, params, now));
  }

  /** 经审批通道执行一个动作（R3 动作的合法执行方式）。 */
  ActionResult executeApproved(
      String actionId, Map<String, Object> params, String role, String approvedBy, String idem) {
    return executeApproved(actionId, params, role, approvedBy, idem, Instant.now());
  }

  /** 经审批通道执行一个动作，并指定执行时刻。 */
  ActionResult executeApproved(
      String actionId,
      Map<String, Object> params,
      String role,
      String approvedBy,
      String idem,
      Instant now) {
    return appContext
        .getBean(beanName(actionId), com.example.border.app.action.ApprovedActionExecutor.class)
        .executeApproved(
            new ActionRequest(actionId, params, idem), context(role, params, now), approvedBy);
  }

  /** 按场景执行（区分直调与审批通道）。 */
  ActionResult execute(Scenario scenario) {
    return execute(scenario, Instant.now());
  }

  /** 按场景执行，并指定执行时刻。 */
  ActionResult execute(Scenario scenario, Instant now) {
    if (scenario.approved()) {
      return executeApproved(
          scenario.actionId(),
          scenario.params(),
          scenario.role(),
          scenario.role(),
          scenario.idempotencyKey(),
          now);
    }
    return execute(
        scenario.actionId(), scenario.params(), scenario.role(), scenario.idempotencyKey(), now);
  }

  /** 取动作执行器（生成物 —— 按 bean 名取，绕过注册表）。 */
  ActionExecutor executor(String actionId) {
    return appContext.getBean(beanName(actionId), ActionExecutor.class);
  }

  /**
   * 取动作执行器（注册表里的那个 —— 热加载后可能是解释器）。
   *
   * <p><b>与 {@link #executor} 的区别</b>：后者按 bean 名取，
   * 拿到的一定是<b>生成执行器</b>；这个从注册表取，
   * 拿到的是<b>当前真正生效</b>的那个。
   *
   * <p>两个都要 —— 对拍要的就是「同一个动作，两条路径」。
   */
  ActionExecutor registryExecutor(String actionId) {
    return appContext
        .getBean(com.example.border.app.action.ActionExecutorRegistry.class)
        .find(actionId);
  }

  /** 注册表里的审批通道入口。 */
  com.example.border.app.action.ApprovedActionExecutor registryApprovedExecutor(
      String actionId) {
    return appContext
        .getBean(com.example.border.app.action.ActionExecutorRegistry.class)
        .findApproved(actionId);
  }

  /** 取动作的分支路由器。 */
  Object router(String actionId) {
    try {
      Class<?> type = Class.forName(routerClassName(actionId));
      return appContext.getBean(type);
    } catch (ClassNotFoundException e) {
      throw new AssertionError("找不到动作 " + actionId + " 的分支路由器", e);
    }
  }
  /** 执行器的 bean 名。 */
  String beanName(String actionId) {
    return actionId.substring(0, 1).toLowerCase() + actionId.substring(1) + "Executor";
  }

  /** 分支路由器的类名。 */
  String routerClassName(String actionId) {
    return "com.example.border.app.action." + capitalize(camel(actionId)) + "OutcomeRouter";
  }

  /** 构造执行上下文。 */
  ActionContext context(String role, Map<String, Object> params, Instant now) {
    return new ActionContext(role, role, now, Map.of(), params);
  }

  // ------------------------------------------------------------------
  // 数据准备
  // ------------------------------------------------------------------

  /** 插入一条布控指令。 */
  void seedControlOrder(String orderCode) {
    seedControlOrder(orderCode, "ACTIVE");
  }

  /** 插入一条指定状态的布控指令。 */
  void seedControlOrder(String orderCode, String status) {
    jdbc.update(
        "INSERT INTO otp_control_order (id, order_code, vessel_id, control_type, status,"
            + " effective_from, tenant_id, source_system, source_record_id, valid_from,"
            + " object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ulid(orderCode),
        orderCode,
        "413567890",
        "FUZAN",
        status,
        "2026-01-01T00:00:00",
        "default",
        "RISK",
        orderCode,
        "2026-01-01T00:00:00",
        1,
        "2026-01-01T00:00:00",
        "2026-01-01T00:00:00");
  }

  /** 插入一条查验任务（不挂来源指令）。 */
  void seedInspectionTask(String taskCode, String status, String assigneeId) {
    seedInspectionTask(taskCode, status, assigneeId, null);
  }

  /** 插入一条查验任务。 */
  void seedInspectionTask(
      String taskCode, String status, String assigneeId, String sourceOrderCode) {
    jdbc.update(
        "INSERT INTO otp_inspection_task (id, task_code, task_type, status, assignee_id,"
            + " source_order_code, tenant_id, source_system, source_record_id, valid_from,"
            + " object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ulid(taskCode),
        taskCode,
        "INSPECTION",
        status,
        assigneeId,
        sourceOrderCode,
        "default",
        "BORDER",
        taskCode,
        "2026-01-01T00:00:00",
        1,
        "2026-01-01T00:00:00",
        "2026-01-01T00:00:00");
  }

  /** 插入一条处置任务。 */
  void seedDisposalTask(String taskCode, String status) {
    jdbc.update(
        "INSERT INTO otp_disposal_task (id, task_code, task_type, status, tenant_id,"
            + " source_system, source_record_id, valid_from, object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ulid(taskCode),
        taskCode,
        "DISPOSAL",
        status,
        "default",
        "BORDER",
        taskCode,
        "2026-01-01T00:00:00",
        1,
        "2026-01-01T00:00:00",
        "2026-01-01T00:00:00");
  }

  /**
   * 插入一条人员。
   *
   * <p><b>为什么需要它</b>：{@code effects.links} 建立关系时按目标对象的<b>身份键</b>
   * 查被关联对象 —— 查不到就抛 NOT_FOUND。所以声明了 {@code ASSIGNED_TO} 链接的
   * 动作，测试数据里必须<b>真的有那个人</b>，否则关系建立会失败。
   */
  void seedPerson(String personId, String name) {
    jdbc.update(
        "INSERT INTO otp_person (id, person_id, name, person_type, tenant_id,"
            + " source_system, source_record_id, valid_from, object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ulid(personId),
        personId,
        name,
        "INSPECTOR",
        "default",
        "IAM",
        personId,
        "2026-01-01T00:00:00",
        1,
        "2026-01-01T00:00:00",
        "2026-01-01T00:00:00");
  }

  /**
   * 确定性 ULID 主键（26 位，字符集与真实 ULID 一致）。
   *
   * <p>末位用<b>自增序号</b>而不是纯摘要 —— 纯摘要在同一测试里对多个业务键
   * 极易碰撞（插入直接撞主键约束），而序号保证同一进程内永不重复。
   */
  String ulid(String key) {
    int serial = SEQUENCE.incrementAndGet();
    return "01ARZ3NDEKTSV4RRFFQ"
        + String.format("%03X", Math.abs(key.hashCode()) % 4096)
        + String.format("%03X", serial % 4096);
  }

  // ------------------------------------------------------------------
  // 快照与比较
  // ------------------------------------------------------------------

  /** 读一行数据（列名 → 值）。列名统一小写 —— H2 返回的键是大写，不统一就没法用本体里的属性名去取。 */
  Map<String, Object> row(String table, String keyColumn, String keyValue) {
    List<Map<String, Object>> rows =
        jdbc.queryForList("SELECT * FROM " + table + " WHERE " + keyColumn + " = ?", keyValue);
    if (rows.isEmpty()) {
      throw new AssertionError("查不到数据: " + table + "." + keyColumn + "=" + keyValue);
    }
    Map<String, Object> row = new LinkedHashMap<>();
    rows.get(0).forEach((key, value) -> row.put(key.toLowerCase(java.util.Locale.ROOT), value));
    return row;
  }

  /** 读集合属性的元素表。 */
  List<String> collection(String table, String ownerId, String column) {
    return jdbc.queryForList(
        "SELECT " + column + " FROM " + table + " WHERE owner_id = ?", String.class, ownerId);
  }

  /**
   * 归一化取值，使「本体求出的期望值」与「数据库读回的值」可比。
   *
   * <p>归一化只做<b>表示层</b>的统一（时间类型、精度），不做语义宽松化 ——
   * 语义宽松化会把「值不相等」也判成相等，契约测试就此失去意义。
   */
  static Object normalize(Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof Timestamp timestamp) {
      return timestamp.toLocalDateTime().withNano(0);
    }
    if (value instanceof LocalDateTime dateTime) {
      return dateTime.withNano(0);
    }
    if (value instanceof Instant instant) {
      return LocalDateTime.ofInstant(instant, ZoneOffset.UTC).withNano(0);
    }
    return value;
  }

  // ------------------------------------------------------------------
  // 分支条件语义（独立于生成物实现）
  // ------------------------------------------------------------------

  /**
   * 分支条件是否命中 —— 与生成路由器的语义一致，但<b>独立实现</b>。
   *
   * <p>独立实现是刻意的：若测试直接调用生成物自己的判定方法，
   * 测的就是「实现与实现一致」—— 实现改错了，测试也会跟着错。
   */
  boolean matches(String operator, Object branchValue, Object actual) {
    if (operator == null) {
      return true;
    }
    return switch (operator) {
      case "equals" -> sameValue(actual, branchValue);
      case "notEquals" -> !sameValue(actual, branchValue);
      case "in" ->
          branchValue instanceof List<?> items
              ? items.stream().anyMatch(item -> sameValue(actual, item))
              : sameValue(actual, branchValue);
      case "exists" ->
          Boolean.TRUE.equals(branchValue) ? actual != null : actual == null;
      default -> throw new AssertionError("未知的分支操作符: " + operator);
    };
  }

  /** 数值按数值比，其余按文本比 —— 与生成路由器的判定一致。 */
  boolean sameValue(Object left, Object right) {
    if (left == null || right == null) {
      return left == null && right == null;
    }
    if (left instanceof Number a && right instanceof Number b) {
      return a.doubleValue() == b.doubleValue();
    }
    return Objects.equals(String.valueOf(left), String.valueOf(right));
  }

  /**
   * 为某条分支找一个「命中它、且不命中前面所有分支」的取值。
   *
   * @return 探针取值；找不到则返回 {@code null}（说明该分支不可达）
   */
  Object probeValue(ConditionDef when, List<ConditionDef> earlier) {
    List<Object> candidates = new ArrayList<>();
    String operator = when.operator();
    if ("equals".equals(operator)) {
      candidates.add(when.value());
    } else if ("notEquals".equals(operator)) {
      candidates.add(NO_MATCH);
      candidates.add(null);
    } else if ("in".equals(operator)) {
      if (when.value() instanceof List<?> items && !items.isEmpty()) {
        candidates.add(items.get(0));
      }
    } else if ("exists".equals(operator)) {
      candidates.add(Boolean.TRUE.equals(when.value()) ? NO_MATCH : null);
    }
    for (Object candidate : candidates) {
      if (!matches(operator, when.value(), candidate)) {
        continue;
      }
      boolean conflicts = false;
      for (ConditionDef prior : earlier) {
        if (matches(prior.operator(), prior.value(), candidate)) {
          conflicts = true;
          break;
        }
      }
      if (!conflicts) {
        return candidate;
      }
    }
    return null;
  }

  // ------------------------------------------------------------------
  // 场景定义
  // ------------------------------------------------------------------

  /** 前置准备动作。 */
  interface Setup {
    void run(ContractSupport support);
  }

  /**
   * 一个动作的执行场景。
   *
   * @param actionId 动作 id
   * @param role 执行角色
   * @param approved 是否走审批通道（R3 动作必须走）
   * @param params 执行参数
   * @param targetTable 目标对象所在表
   * @param targetKeyColumn 目标对象的定位列
   * @param targetKeyValue 目标对象的定位值
   * @param expectedBranch 期望命中的分支序号（从 0 开始）
   * @param setups 前置准备
   */
  record Scenario(
      String actionId,
      String role,
      boolean approved,
      Map<String, Object> params,
      String targetTable,
      String targetKeyColumn,
      String targetKeyValue,
      int expectedBranch,
      List<Setup> setups) {

    /** 幂等键 —— 场景内唯一。 */
    String idempotencyKey() {
      return "idem-" + actionId + "-" + targetKeyValue;
    }
  }

  /**
   * 构造覆盖全部 10 个动作的场景集。
   *
   * <p>前缀用于让不同测试类使用互不冲突的数据 ——
   * 三个测试类共享同一个 Spring 上下文与同一个内存库。
   */
  List<Scenario> scenarios(String prefix) {
    List<Scenario> scenarios = new ArrayList<>();

    scenarios.add(
        new Scenario(
            "createInspectionTask",
            "duty_officer",
            false,
            Map.of("task_code", prefix + "-TASK-1", "order_code", prefix + "-ORD-1"),
            "otp_inspection_task",
            "task_code",
            prefix + "-TASK-1",
            0,
            List.of(support -> support.seedControlOrder(prefix + "-ORD-1"))));

    scenarios.add(
        new Scenario(
            "assignInspectionTask",
            "duty_officer",
            false,
            Map.of("task_code", prefix + "-TASK-2", "assignee_id", prefix + "-P001"),
            "otp_inspection_task",
            "task_code",
            prefix + "-TASK-2",
            0,
            List.of(
                support -> support.seedControlOrder(prefix + "-ORD-2"),
                // 指派动作声明了 ASSIGNED_TO 关系 —— 被指派人必须真实存在，否则关系建立失败。
                // 人员 id 带场景前缀：person_id 上有唯一索引，同一个人不能被两个场景各插一次。
                support -> support.seedPerson(prefix + "-P001", "演示用户甲"),
                support -> support.seedInspectionTask(prefix + "-TASK-2", "PENDING", null))));

    scenarios.add(
        new Scenario(
            "submitInspectionResult",
            "inspector",
            false,
            Map.of(
                "task_code", prefix + "-TASK-3",
                "result", "HIT",
                "conclusion", "查验发现违禁品",
                "evidence_refs", "EV-001"),
            "otp_inspection_task",
            "task_code",
            prefix + "-TASK-3",
            0,
            List.of(
                support -> support.seedControlOrder(prefix + "-ORD-3"),
                support ->
                    support.seedInspectionTask(
                        prefix + "-TASK-3", "IN_PROGRESS", "P001", prefix + "-ORD-3"))));

    scenarios.add(
        new Scenario(
            "submitInspectionResult",
            "inspector",
            false,
            Map.of(
                "task_code", prefix + "-TASK-4",
                "result", "MISS",
                "conclusion", "未见异常"),
            "otp_inspection_task",
            "task_code",
            prefix + "-TASK-4",
            1,
            List.of(
                support -> support.seedControlOrder(prefix + "-ORD-4"),
                support ->
                    support.seedInspectionTask(
                        prefix + "-TASK-4", "IN_PROGRESS", "P001", prefix + "-ORD-4"))));

    scenarios.add(
        new Scenario(
            "createDisposalTask",
            "commander",
            false,
            Map.of(
                "task_code", prefix + "-DISP-1",
                "order_code", prefix + "-ORD-5",
                "conclusion", "查验发现违禁品"),
            "otp_disposal_task",
            "task_code",
            prefix + "-DISP-1",
            0,
            List.of(support -> support.seedControlOrder(prefix + "-ORD-5"))));

    scenarios.add(
        new Scenario(
            "startDisposalTask",
            "commander",
            false,
            Map.of("task_code", prefix + "-DISP-2", "assignee_id", "P002"),
            "otp_disposal_task",
            "task_code",
            prefix + "-DISP-2",
            0,
            List.of(
                support -> support.seedControlOrder(prefix + "-ORD-6"),
                support -> support.seedDisposalTask(prefix + "-DISP-2", "PENDING"))));

    scenarios.add(
        new Scenario(
            "completeDisposalTask",
            "commander",
            false,
            Map.of("task_code", prefix + "-DISP-3", "feedback", "已查扣并移交"),
            "otp_disposal_task",
            "task_code",
            prefix + "-DISP-3",
            0,
            List.of(
                support -> support.seedControlOrder(prefix + "-ORD-7"),
                support -> support.seedDisposalTask(prefix + "-DISP-3", "IN_PROGRESS"))));

    scenarios.add(
        new Scenario(
            "closeDisposalTask",
            "commander",
            false,
            Map.of("task_code", prefix + "-DISP-4"),
            "otp_disposal_task",
            "task_code",
            prefix + "-DISP-4",
            0,
            List.of(
                support -> support.seedControlOrder(prefix + "-ORD-8"),
                support -> support.seedDisposalTask(prefix + "-DISP-4", "REVIEW_PENDING"))));

    scenarios.add(
        new Scenario(
            "closeControlOrder",
            "commander",
            true,
            Map.of("order_code", prefix + "-ORD-9", "reason", "处置完成，解除布控"),
            "otp_control_order",
            "order_code",
            prefix + "-ORD-9",
            0,
            List.of(support -> support.seedControlOrder(prefix + "-ORD-9", "ACTIVE"))));

    scenarios.add(
        new Scenario(
            "suspendControlOrder",
            "commander",
            true,
            Map.of("order_code", prefix + "-ORD-10", "reason", "风险升级，暂停布控"),
            "otp_control_order",
            "order_code",
            prefix + "-ORD-10",
            0,
            List.of(support -> support.seedControlOrder(prefix + "-ORD-10", "ACTIVE"))));

    scenarios.add(
        new Scenario(
            "markOrderDisposed",
            "commander",
            true,
            Map.of("order_code", prefix + "-ORD-11", "reason", "处置完成归档"),
            "otp_control_order",
            "order_code",
            prefix + "-ORD-11",
            0,
            List.of(support -> support.seedControlOrder(prefix + "-ORD-11", "RELEASED"))));

    return scenarios;
  }

  // ------------------------------------------------------------------
  // 命名工具
  // ------------------------------------------------------------------

  /** 驼峰化（与生成器的规则一致）。 */
  static String camel(String name) {
    String[] parts = name.split("[_\\- ]+");
    StringBuilder out = new StringBuilder();
    boolean first = true;
    for (String part : parts) {
      if (part.isEmpty()) {
        continue;
      }
      if (part.equals(part.toUpperCase(java.util.Locale.ROOT))) {
        part = part.toLowerCase(java.util.Locale.ROOT);
      }
      out.append(first ? part : capitalize(part));
      first = false;
    }
    return out.toString();
  }

  /** 首字母大写。 */
  static String capitalize(String value) {
    if (value == null || value.isEmpty()) {
      return value;
    }
    return Character.toUpperCase(value.charAt(0)) + value.substring(1);
  }
}
