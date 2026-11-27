package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionExecutor;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 端到端闭环验收：布控 → 研判 → 任务 → 指派 → 结论(HIT) → 待办 → 审批 → 关闭。
 *
 * <p><b>为什么必须有一条端到端的链</b>：前面那些契约测试各自验证一段
 * （字段对不对、权限对不对、闸门拦不拦）。但业务闭环真正会坏的地方在<b>段与段的接缝</b>：
 * 结论提交产生的待办能不能被真的执行、审批能不能真的解锁关闭。
 * 每一段都单测通过，接起来走不通的事，历史上发生过很多次。
 *
 * <p>本测试只断言<b>可观察的事实</b>：数据库状态、待办表、审批单表、返回的事件。
 * 不依赖内部实现细节 —— 实现可以换，只要契约不变。
 */
@SpringBootTest
@AutoConfigureMockMvc
class ClosedLoopIntegrationTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "closed_loop");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired org.springframework.context.ApplicationContext appContext;
  @Autowired MockMvc mockMvc;
  @Autowired ObjectMapper objectMapper;

  @Test
  @DisplayName("完整闭环：布控 → 任务 → 指派 → 结论(HIT) → 待办 → 处置 → 审批 → 解除布控")
  void fullClosedLoop() throws Exception {
    String orderCode = "ORD-LOOP-001";
    String taskCode = "TASK-LOOP-001";
    String disposalCode = "DISP-LOOP-001";

    // ---- 第 1 步：布控指令已下达（外部系统写入）----
    insertControlOrder(orderCode);
    insertPerson("LOOP-P001", "演示用户甲");

    // ---- 第 2 步：研判 —— 创建查验任务 ----
    ActionResult created =
        execute(
            "createInspectionTask",
            Map.of("task_code", taskCode, "order_code", orderCode),
            "duty_officer",
            "idem-loop-create");
    assertThat(created.emittedEvents())
        .as("创建任务应产出 otp.task.created")
        .contains("otp.task.created");
    assertThat(taskStatus(taskCode)).isEqualTo("PENDING");
    assertThat(taskSourceOrder(taskCode)).isEqualTo(orderCode);

    // ---- 第 3 步：指派给核查员 ----
    ActionResult assigned =
        execute(
            "assignInspectionTask",
            Map.of("task_code", taskCode, "assignee_id", "LOOP-P001"),
            "duty_officer",
            "idem-loop-assign");
    assertThat(assigned.emittedEvents()).contains("otp.task.assigned");
    assertThat(taskStatus(taskCode)).isEqualTo("IN_PROGRESS");

    // ---- 第 4 步：提交查验结论（命中）----
    Map<String, Object> conclusion = new LinkedHashMap<>();
    conclusion.put("task_code", taskCode);
    conclusion.put("result", "HIT");
    conclusion.put("conclusion", "查验发现违禁品");
    conclusion.put("evidence_refs", "EV-001");

    ActionResult hit =
        execute("submitInspectionResult", conclusion, "inspector", "idem-loop-result-hit");

    // 任务落库状态符合 effects 声明
    assertThat(taskStatus(taskCode)).isEqualTo("DONE");
    assertThat(taskVerificationResult(taskCode)).isEqualTo("HIT");
    assertThat(taskConclusion(taskCode)).isEqualTo("查验发现违禁品");
    assertThat(taskVerifiedBy(taskCode)).isEqualTo("inspector");

    // 事件符合分支声明 —— HIT 分支产出两个事件
    assertThat(hit.emittedEvents())
        .as("HIT 分支应产出 otp.task.completed 与 disposal.task.created")
        .containsExactlyInAnyOrder("otp.task.completed", "disposal.task.created");

    // 待办已生成 —— createDisposalTask 落在 pending_action 表
    List<String> pendingActions =
        jdbc.queryForList(
            "SELECT action_id FROM pending_action WHERE source_action = ?", String.class,
            "submitInspectionResult");
    assertThat(pendingActions).as("应生成 createDisposalTask 待办").contains("createDisposalTask");

    // 审批单已生成 —— closeControlOrder 是 R3，必须人工确认
    List<String> approvals =
        jdbc.queryForList(
            "SELECT action_id FROM approval_request WHERE action_id = ?", String.class,
            "closeControlOrder");
    assertThat(approvals).as("应生成 closeControlOrder 审批单").isNotEmpty();

    // ---- 第 5 步：经<b>工作台</b>执行待办 —— 创建处置任务 ----
    // 走工作台接口（不是直调执行器）：闭环要验的是「人看到待办 → 点执行 → 事真的办了」，
    // 直调执行器会绕过待办状态流转（待办不会被置为 DONE），那条接缝就断了。
    String pendingId = pendingActionId("createDisposalTask", taskCode);
    assertThat(pendingId).as("应有一条 createDisposalTask 待办可供工作台执行").isNotNull();

    Map<String, Object> workbench = new LinkedHashMap<>();
    workbench.put("task_code", disposalCode);
    workbench.put("order_code", orderCode);
    workbench.put("conclusion", "查验发现违禁品");
    String executed =
        mockMvc
            .perform(
                post("/api/v1/pending-actions/{id}/execute", pendingId)
                    .header("X-Role", "commander")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(workbench)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("DONE"))
            .andExpect(jsonPath("$.emittedEvents").isArray())
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(executed).as("工作台执行应返回执行结果").contains("createDisposalTask");

    assertThat(disposalStatus(disposalCode)).isEqualTo("PENDING");
    assertThat(pendingActionStatus(pendingId)).as("工作台执行后待办应置为 DONE").isEqualTo("DONE");

    // ---- 第 6 步：处置任务走完三态 ----
    execute(
        "startDisposalTask",
        Map.of("task_code", disposalCode, "assignee_id", "P002"),
        "commander",
        "idem-loop-disposal-start");
    assertThat(disposalStatus(disposalCode)).isEqualTo("IN_PROGRESS");

    execute(
        "completeDisposalTask",
        Map.of("task_code", disposalCode, "feedback", "已查扣并移交"),
        "commander",
        "idem-loop-disposal-complete");
    assertThat(disposalStatus(disposalCode)).isEqualTo("REVIEW_PENDING");

    execute(
        "closeDisposalTask",
        Map.of("task_code", disposalCode),
        "commander",
        "idem-loop-disposal-close");
    assertThat(disposalStatus(disposalCode)).isEqualTo("DONE");

    // ---- 第 7 步：审批并解除布控（R3 通道）----
    // 审批单由 commander 批准
    jdbc.update(
        "UPDATE approval_request SET status = ?, approved_by = ?, decided_at = ? WHERE action_id = ?",
        "APPROVED",
        "commander",
        java.sql.Timestamp.from(Instant.now()),
        "closeControlOrder");

    // 解除布控走审批通过后的执行通道
    Map<String, Object> release = new LinkedHashMap<>();
    release.put("order_code", orderCode);
    release.put("reason", "处置完成，解除布控");

    ActionResult released =
        executeApproved(
            "closeControlOrder", release, "commander", "commander", "idem-loop-release");
    assertThat(released).as("审批后解除布控应成功").isNotNull();
    assertThat(orderStatus(orderCode)).as("布控应已解除").isEqualTo("RELEASED");

    // ---- 第 8 步：审计留痕 ----
    Integer auditCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM action_audit WHERE action_id = ?", Integer.class,
            "submitInspectionResult");
    assertThat(auditCount).as("提交结论应有审计留痕").isPositive();
  }

  @Test
  @DisplayName("未命中分支不产生处置待办，也不产生审批单")
  void missBranchProducesNoDownstreamWork() {
    String orderCode = "ORD-LOOP-MISS";
    String taskCode = "TASK-LOOP-MISS";

    insertControlOrder(orderCode);
    insertPerson("MISS-P001", "演示用户甲");
    execute(
        "createInspectionTask",
        Map.of("task_code", taskCode, "order_code", orderCode),
        "duty_officer",
        "idem-miss-create");
    execute(
        "assignInspectionTask",
        Map.of("task_code", taskCode, "assignee_id", "MISS-P001"),
        "duty_officer",
        "idem-miss-assign");

    Map<String, Object> conclusion = new LinkedHashMap<>();
    conclusion.put("task_code", taskCode);
    conclusion.put("result", "MISS");
    conclusion.put("conclusion", "未见异常");

    ActionResult miss =
        execute("submitInspectionResult", conclusion, "inspector", "idem-miss-result");

    assertThat(miss.emittedEvents())
        .as("MISS 分支只产出 otp.task.completed")
        .containsExactly("otp.task.completed");
    assertThat(taskStatus(taskCode)).isEqualTo("DONE");
    assertThat(taskVerificationResult(taskCode)).isEqualTo("MISS");

    Integer pendingCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM pending_action WHERE source_action = ? AND action_id = ?"
                + " AND target_key = ?",
            Integer.class,
            "submitInspectionResult",
            "createDisposalTask",
            taskCode);
    assertThat(pendingCount).as("未命中不应生成处置待办").isZero();

    Integer approvalCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM approval_request WHERE action_id = ? AND params_json LIKE ?",
            Integer.class,
            "closeControlOrder",
            "%" + orderCode + "%");
    assertThat(approvalCount).as("未命中不应生成审批单").isZero();
  }

  // ------------------------------------------------------------------
  // 执行辅助
  // ------------------------------------------------------------------

  /** 直调执行一个动作。 */
  private ActionResult execute(String actionId, Map<String, Object> params, String role, String idem) {
    ActionExecutor executor = executor(actionId);
    return executor.execute(
        new ActionRequest(actionId, params, idem),
        new ActionContext(role, role, Instant.now(), Map.of(), params));
  }

  /** 经审批通道执行一个动作。 */
  private ActionResult executeApproved(
      String actionId, Map<String, Object> params, String role, String approvedBy, String idem) {
    com.example.border.app.action.ApprovedActionExecutor executor =
        appContext.getBean(
            beanName(actionId), com.example.border.app.action.ApprovedActionExecutor.class);
    return executor.executeApproved(
        new ActionRequest(actionId, params, idem),
        new ActionContext(role, role, Instant.now(), Map.of(), params),
        approvedBy);
  }

  /** 取动作执行器。 */
  private ActionExecutor executor(String actionId) {
    return appContext.getBean(beanName(actionId), ActionExecutor.class);
  }

  /** 执行器的 bean 名。 */
  private String beanName(String actionId) {
    return actionId.substring(0, 1).toLowerCase() + actionId.substring(1) + "Executor";
  }

  // ------------------------------------------------------------------
  // 数据准备与查询
  // ------------------------------------------------------------------

  /** 插入一条布控指令。 */
  private void insertControlOrder(String orderCode) {
    jdbc.update(
        "INSERT INTO otp_control_order (id, order_code, vessel_id, control_type, status,"
            + " effective_from, tenant_id, source_system, source_record_id, valid_from,"
            + " object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ulid(orderCode),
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

  /** 确定性 ULID 主键。 */
  private String ulid(String key) {
    return "01ARZ3NDEKTSV4RRFFQ69G5" + String.format("%02X", Math.abs(key.hashCode()) % 256);
  }

  /**
   * 插入一条人员。
   *
   * <p>指派动作声明了 {@code ASSIGNED_TO} 关系 —— 建立关系时按被指派人的
   * <b>身份键</b> 查人，查不到就抛 NOT_FOUND。所以被指派人必须真实存在。
   */
  private void insertPerson(String personId, String name) {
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

  private String taskStatus(String taskCode) {
    return jdbc.queryForObject(
        "SELECT status FROM otp_inspection_task WHERE task_code = ?", String.class, taskCode);
  }

  private String taskSourceOrder(String taskCode) {
    return jdbc.queryForObject(
        "SELECT source_order_code FROM otp_inspection_task WHERE task_code = ?",
        String.class,
        taskCode);
  }

  private String taskVerificationResult(String taskCode) {
    return jdbc.queryForObject(
        "SELECT verification_result FROM otp_inspection_task WHERE task_code = ?",
        String.class,
        taskCode);
  }

  private String taskConclusion(String taskCode) {
    return jdbc.queryForObject(
        "SELECT conclusion FROM otp_inspection_task WHERE task_code = ?", String.class, taskCode);
  }

  private String taskVerifiedBy(String taskCode) {
    return jdbc.queryForObject(
        "SELECT verified_by FROM otp_inspection_task WHERE task_code = ?", String.class, taskCode);
  }

  private String disposalStatus(String taskCode) {
    return jdbc.queryForObject(
        "SELECT status FROM otp_disposal_task WHERE task_code = ?", String.class, taskCode);
  }

  /**
   * 取待办 id。
   *
   * @param actionId 待执行动作 id
   * @param targetKey 待办的目标定位键
   * @return 待办 id；没有则返回 {@code null}
   */
  private String pendingActionId(String actionId, String targetKey) {
    List<String> ids =
        jdbc.queryForList(
            "SELECT id FROM pending_action WHERE action_id = ? AND target_key = ?",
            String.class,
            actionId,
            targetKey);
    return ids.isEmpty() ? null : ids.get(0);
  }

  /** 取待办状态。 */
  private String pendingActionStatus(String pendingId) {
    return jdbc.queryForObject(
        "SELECT status FROM pending_action WHERE id = ?", String.class, pendingId);
  }

  private String orderStatus(String orderCode) {
    return jdbc.queryForObject(
        "SELECT status FROM otp_control_order WHERE order_code = ?", String.class, orderCode);
  }
}
