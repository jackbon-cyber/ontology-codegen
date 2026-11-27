package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 契约测试：治理查询接口与工作台待办执行闭环。
 *
 * <h2>为什么这两件事要放在一起验</h2>
 *
 * <p>治理四表此前<b>只写不读</b> —— 数据落库了，但没有任何业务入口能把它查出来。
 * 工作台因此看不见「有多少待办在等人处理」。这不是「少一个功能」，
 * 而是<b>人机协同的闭环断在半路</b>：系统告诉人「有事要做」，
 * 人却找不到这件事在哪。
 *
 * <p>更关键的是：待办一旦能被<b>执行</b>，执行路径就必须仍然是动作自身的契约路径。
 * 若工作台另写一条执行捷径，R3 闸门、权限校验、参数校验、幂等、审计会全部被绕开 ——
 * 那等于给治理体系开了一个后门。所以本测试断言的核心是：
 * <b>工作台执行 = 动作自身的执行入口</b>，包括被 R3 闸门拦下这一条。
 *
 * <h2>幂等为什么必须由待办 id 派生</h2>
 *
 * <p>工作台是<b>人点的</b> —— 双击、页面刷新、网络重试都会重复提交。
 * 幂等键若由前端生成，每次点击都是新键，重复提交就会真的执行两次。
 * 由待办 id 派生则保证「同一条待办只执行一次」，重试重放首次结果。
 */
@SpringBootTest
@AutoConfigureMockMvc
class GovernanceWorkbenchContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "governance_workbench");
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private JdbcTemplate jdbc;

  // ------------------------------------------------------------------
  // 落点一：治理四表查得到
  // ------------------------------------------------------------------

  @Test
  @DisplayName("四个治理表的列表接口都能查到数据 —— 数据落了库就要能被查到")
  void governanceTablesAreQueryable() throws Exception {
    // 先产生一条待办、一条审批单、一条提案、一条审计。
    seedGovernanceRecords();

    mockMvc
        .perform(get("/api/v1/pending-actions"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1))
        .andExpect(jsonPath("$.content[0].actionId").value("createDisposalTask"))
        .andExpect(jsonPath("$.content[0].status").value("PENDING"));

    mockMvc
        .perform(get("/api/v1/approval-requests"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1))
        .andExpect(jsonPath("$.content[0].actionId").value("closeControlOrder"))
        .andExpect(jsonPath("$.content[0].status").value("PENDING"));

    mockMvc
        .perform(get("/api/v1/action-proposals"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1))
        .andExpect(jsonPath("$.content[0].actionId").value("closeControlOrder"));

    mockMvc
        .perform(get("/api/v1/action-audits"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1))
        .andExpect(jsonPath("$.content[0].actionId").value("submitInspectionResult"))
        .andExpect(jsonPath("$.content[0].operator").value("inspector"));
  }

  @Test
  @DisplayName("列表接口支持按维度筛选 —— 不筛选等于筛掉全部")
  void governanceListsSupportFiltering() throws Exception {
    seedGovernanceRecords();

    mockMvc
        .perform(get("/api/v1/pending-actions").param("actionId", "createDisposalTask"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1));

    mockMvc
        .perform(get("/api/v1/pending-actions").param("actionId", "closeControlOrder"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(0));

    mockMvc
        .perform(get("/api/v1/pending-actions").param("status", "DONE"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(0));

    mockMvc
        .perform(get("/api/v1/action-audits").param("targetKey", "ORD-GOV-001"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1));

    mockMvc
        .perform(get("/api/v1/action-audits").param("targetKey", "ORD-NOT-EXIST"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(0));
  }

  @Test
  @DisplayName("待办列表把登记的参数一并返回 —— 工作台要能看到「要做的事是什么」")
  void pendingActionListCarriesParams() throws Exception {
    seedGovernanceRecords();

    mockMvc
        .perform(get("/api/v1/pending-actions"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].params.order_code").value("ORD-GOV-001"))
        .andExpect(jsonPath("$.content[0].sourceAction").value("submitInspectionResult"));
  }

  // ------------------------------------------------------------------
  // 落点二：工作台执行待办
  // ------------------------------------------------------------------

  @Test
  @DisplayName("执行待办会真的执行目标动作 —— 待办不是一张只读的卡片")
  void executingPendingActionRunsTheTargetAction() throws Exception {
    seedGovernanceRecords();
    String pendingId = pendingActionId();

    mockMvc
        .perform(
            post("/api/v1/pending-actions/{id}/execute", pendingId)
                .header("X-Role", "commander")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.pendingActionId").value(pendingId))
        .andExpect(jsonPath("$.actionId").value("createDisposalTask"))
        .andExpect(jsonPath("$.status").value("DONE"));

    // 目标动作真的执行了 —— 处置任务已落库。
    Integer disposalCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM otp_disposal_task WHERE task_code = ?",
            Integer.class,
            "DISP-GOV-001");
    assertThat(disposalCount).as("执行待办应真的创建处置任务").isEqualTo(1);

    // 待办置为 DONE —— 人做过了，状态要如实反映。
    String status =
        jdbc.queryForObject(
            "SELECT status FROM pending_action WHERE id = ?", String.class, pendingId);
    assertThat(status).as("执行成功后待办应置为 DONE").isEqualTo("DONE");
  }

  @Test
  @DisplayName("重复执行同一条待办不会重复产生副作用 —— 幂等键由待办 id 派生")
  void repeatedExecutionDoesNotDuplicateSideEffects() throws Exception {
    seedGovernanceRecords();
    String pendingId = pendingActionId();

    mockMvc
        .perform(
            post("/api/v1/pending-actions/{id}/execute", pendingId)
                .header("X-Role", "commander")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isOk());

    // 第二次执行：待办已是 DONE，返回 422 而不是再执行一遍。
    mockMvc
        .perform(
            post("/api/v1/pending-actions/{id}/execute", pendingId)
                .header("X-Role", "commander")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.errorCode").value("PRECONDITION_FAILED"));

    Integer disposalCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM otp_disposal_task WHERE task_code = ?",
            Integer.class,
            "DISP-GOV-001");
    assertThat(disposalCount).as("重复执行不得产生第二份副作用").isEqualTo(1);
  }

  @Test
  @DisplayName("执行待办走动作自身的权限校验 —— 无权角色被拒")
  void executionEnforcesActionAuthorization() throws Exception {
    seedGovernanceRecords();
    String pendingId = pendingActionId();

    // createDisposalTask 只允许 commander 与 inspector —— duty_officer 无权。
    mockMvc
        .perform(
            post("/api/v1/pending-actions/{id}/execute", pendingId)
                .header("X-Role", "duty_officer")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));

    Integer disposalCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM otp_disposal_task WHERE task_code = ?",
            Integer.class,
            "DISP-GOV-001");
    assertThat(disposalCount).as("被拒的执行不得留下副作用").isZero();
  }

  @Test
  @DisplayName("待办指向 R3 动作时执行被闸门拦下 —— 工作台不是审批的旁路")
  void r3ActionPendingIsBlockedByRiskGate() throws Exception {
    // 手工登记一条指向 R3 动作（closeControlOrder）的待办 ——
    // 本体里目前没有这样的分支，但工作台不能因此对 R3 网开一面。
    // 目标对象必须真实存在：契约步骤是「参数 → 目标 → 规则 → 权限 → R3 闸门」，
    // 目标加载在闸门之前 —— 目标不存在会先得到 404，看不出闸门有没有生效。
    insertControlOrder("ORD-GOV-R3");

    String id = "01ARZ3NDEKTSV4RRFFQ69G5R3PENDING001";
    jdbc.update(
        "INSERT INTO pending_action (id, source_action, target_object_type, target_key,"
            + " action_id, params_json, status, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        id,
        "submitInspectionResult",
        "otp_control_order",
        "ORD-GOV-R3",
        "closeControlOrder",
        "{\"order_code\":\"ORD-GOV-R3\",\"reason\":\"闸门测试\"}",
        "PENDING",
        java.sql.Timestamp.from(java.time.Instant.now()));

    mockMvc
        .perform(
            post("/api/v1/pending-actions/{id}/execute", id)
                .header("X-Role", "commander")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("RISK_REQUIRES_APPROVAL"));

    String status = jdbc.queryForObject("SELECT status FROM pending_action WHERE id = ?", String.class, id);
    assertThat(status).as("被闸门拦下的执行不应把待办置为 DONE").isEqualTo("PENDING");
  }

  @Test
  @DisplayName("执行不存在的待办返回 404 —— 不静默成功")
  void executingUnknownPendingActionReturnsNotFound() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/pending-actions/{id}/execute", "not-exist")
                .header("X-Role", "commander")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
  }

  // ------------------------------------------------------------------
  // 数据准备
  // ------------------------------------------------------------------

  /**
   * 造出四张治理表各一条记录。
   *
   * <p>直接写库而不是走 Action —— 本测试验的是<b>查询与执行接口</b>，
   * 不是「Action 会不会产出这些记录」（那是另两条契约测试的事）。
   * 用直接写库把输入固定下来，断言才不会依赖别的动作的行为。
   *
   * <p>先清表再插：本测试类的多个用例共用一个库（类级隔离），
   * 不清表则第二次插入撞主键 —— 失败会指向「种子重复」，
   * 而真正要验的断言根本没跑到。
   *
   * <p><b>幂等记录也必须清</b>：工作台的幂等键由待办 id 派生，
   * 而待办 id 在各用例里是同一个 —— 不清幂等表，第二个用例就会
   * 「重放」第一个用例的结果，副作用不再发生。
   * 那正是幂等该有的行为，但会让「执行确实生效了」的断言误判。
   */
  private void seedGovernanceRecords() {
    jdbc.update("DELETE FROM pending_action");
    jdbc.update("DELETE FROM approval_request");
    jdbc.update("DELETE FROM action_proposal");
    jdbc.update("DELETE FROM action_audit");
    jdbc.update("DELETE FROM idempotency_record");
    jdbc.update("DELETE FROM otp_disposal_task");

    jdbc.update(
        "INSERT INTO pending_action (id, source_action, target_object_type, target_key,"
            + " action_id, params_json, status, created_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        "01ARZ3NDEKTSV4RRFFQ69G5PENDING001",
        "submitInspectionResult",
        "otp_inspection_task",
        "TASK-GOV-001",
        "createDisposalTask",
        "{\"task_code\":\"DISP-GOV-001\",\"order_code\":\"ORD-GOV-001\","
            + "\"conclusion\":\"查验发现违禁品\"}",
        "PENDING",
        java.sql.Timestamp.from(java.time.Instant.now()));

    jdbc.update(
        "INSERT INTO approval_request (id, action_id, params_json, requested_by, approved_by,"
            + " status, requested_at, decided_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        "01ARZ3NDEKTSV4RRFFQ69G5APPROVAL1",
        "closeControlOrder",
        "{\"order_code\":\"ORD-GOV-001\",\"reason\":\"处置完成\"}",
        "inspector",
        null,
        "PENDING",
        java.sql.Timestamp.from(java.time.Instant.now()),
        null);

    jdbc.update(
        "INSERT INTO action_proposal (id, action_id, params_json, requested_by, approved_by,"
            + " status, requested_at, decided_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        "01ARZ3NDEKTSV4RRFFQ69G5PROPOSAL1",
        "closeControlOrder",
        "{\"order_code\":\"ORD-GOV-001\",\"reason\":\"处置完成\"}",
        "inspector",
        null,
        "PENDING",
        java.sql.Timestamp.from(java.time.Instant.now()),
        null);

    jdbc.update(
        "INSERT INTO action_audit (id, action_id, target_object_type, target_key, operator,"
            + " approved_by, executed_at, log_fields_json, before_json, after_json)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        "01ARZ3NDEKTSV4RRFFQ69G5AUDIT001",
        "submitInspectionResult",
        "otp_inspection_task",
        "ORD-GOV-001",
        "inspector",
        null,
        java.sql.Timestamp.from(java.time.Instant.now()),
        "{\"task_code\":{\"before\":null,\"after\":\"TASK-GOV-001\"}}",
        "{}",
        "{}");
  }

  /** 取待办 id。 */
  private String pendingActionId() {
    return jdbc.queryForObject(
        "SELECT id FROM pending_action WHERE action_id = ?", String.class, "createDisposalTask");
  }

  /**
   * 插入一条布控指令。
   *
   * <p>R3 动作（解除布控）要加载目标对象才能过「目标加载」这道校验 ——
   * 目标不存在会先得到 404，看不出 R3 闸门有没有生效。
   */
  private void insertControlOrder(String orderCode) {
    jdbc.update(
        "INSERT INTO otp_control_order (id, order_code, vessel_id, control_type, status,"
            + " effective_from, tenant_id, source_system, source_record_id, valid_from,"
            + " object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        "01ARZ3NDEKTSV4RRFFQ69G5" + String.format("%02X", Math.abs(orderCode.hashCode()) % 256),
        orderCode,
        "413567890",
        "FUZAN",
        "ACTIVE",
        "2026-01-01T00:00:00",
        "default",
        "RISK",
        orderCode,
        "2026-01-01T00:00:00",
        1,
        "2026-01-01T00:00:00",
        "2026-01-01T00:00:00");
  }
}
