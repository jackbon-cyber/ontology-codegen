package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 契约测试：审计留痕的<b>内容</b>（不只是「有记录」）。
 *
 * <p><b>为什么单独存在</b>：闭环测试只断言「审计表里能查到记录」——
 * 那只证明写进去了，不证明<b>写对了</b>。而审计是整套治理的取证基础：
 * 出了事要能回答「谁做的」「谁批的」「改了什么」。这三件事任何一件记错，
 * 审计就等于没有。
 *
 * <p>本测试直接读库断言字段值，不依赖任何查询接口 ——
 * 审计本就<b>不该</b>有业务查询入口（可改即可信）。
 */
@SpringBootTest
class AuditTrailContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "audit_trail");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired org.springframework.context.ApplicationContext appContext;
  @Autowired com.example.border.app.action.ActionProposalService proposalService;

  @Test
  @DisplayName("审计记录含执行者、目标、前后值 —— 出事后能回答「谁做的、改了什么」")
  void auditRecordsWhoAndWhat() {
    insertControlOrder("ORD-AUDIT-001");
    insertDisposalTask("DISP-AUDIT-001");

    Map<String, Object> params = new LinkedHashMap<>();
    params.put("task_code", "DISP-AUDIT-001");
    params.put("feedback", "已查扣并移交");

    execute("completeDisposalTask", params, "commander", "idem-audit-1");

    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "SELECT action_id, target_object_type, target_key, operator, approved_by,"
                + " log_fields_json, before_json, after_json"
                + " FROM action_audit WHERE target_key = ?",
            "DISP-AUDIT-001");

    assertThat(rows).as("completeDisposalTask 应留审计").hasSize(1);
    Map<String, Object> row = rows.get(0);

    assertThat(row.get("ACTION_ID")).isEqualTo("completeDisposalTask");
    assertThat(row.get("TARGET_OBJECT_TYPE")).isEqualTo("otp_disposal_task");
    assertThat(row.get("TARGET_KEY")).isEqualTo("DISP-AUDIT-001");
    assertThat(row.get("OPERATOR")).as("执行者应被记录").isEqualTo("commander");

    // 前后值：logFields 声明的是 [task_code, feedback]，
    // feedback 执行前为 null、执行后为请求里的值。
    String logFields = String.valueOf(row.get("LOG_FIELDS_JSON"));
    assertThat(logFields)
        .as("审计应按 logFields 声明记录字段的前后值对照")
        .contains("task_code")
        .contains("feedback");
    assertThat(logFields).as("feedback 的执行前值应为 null").contains("\"before\":null");
    assertThat(logFields).as("feedback 的执行后值应落库").contains("已查扣并移交");
    assertThat(String.valueOf(row.get("AFTER_JSON"))).contains("已查扣并移交");
    assertThat(String.valueOf(row.get("BEFORE_JSON"))).contains("null");
  }

  @Test
  @DisplayName("审批通道的执行者与批准者分列两个字段 —— 二者不同时可区分")
  void executorAndApproverAreSeparateFields() {
    insertControlOrder("ORD-AUDIT-002");

    Map<String, Object> params = new LinkedHashMap<>();
    params.put("order_code", "ORD-AUDIT-002");
    params.put("reason", "审批审计测试");

    // 提案人 = inspector，审批人 = commander。
    // 审批通过后由 commander 通道执行 —— operator 与 approved_by 都应是 commander，
    // 而如果实现把 approved_by 覆盖了 operator，就分不出「谁批的」。
    com.example.border.app.action.ActionProposalEntity proposal =
        proposalService.propose("closeControlOrder", params, "inspector");
    proposalService.decide(proposal.getId(), "commander", true);

    Map<String, Object> after = new LinkedHashMap<>(params);
    after.put("order_code", "ORD-AUDIT-002");
    executeApproved("closeControlOrder", after, "commander", "commander", "idem-audit-2");

    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "SELECT operator, approved_by FROM action_audit WHERE target_key = ?",
            "ORD-AUDIT-002");

    assertThat(rows).as("审批通道执行应留审计").hasSize(1);
    Map<String, Object> row = rows.get(0);
    assertThat(row.get("OPERATOR")).as("执行者应被记录").isEqualTo("commander");
    assertThat(row.get("APPROVED_BY")).as("批准者应独立落位").isEqualTo("commander");
  }

  @Test
  @DisplayName("直调执行无批准者 —— approved_by 为空，不伪造批准记录")
  void directExecutionHasNoApprover() {
    insertDisposalTask("DISP-AUDIT-003");

    Map<String, Object> params = new LinkedHashMap<>();
    params.put("task_code", "DISP-AUDIT-003");
    params.put("feedback", "直调审计测试");

    execute("completeDisposalTask", params, "commander", "idem-audit-3");

    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "SELECT operator, approved_by FROM action_audit WHERE target_key = ?",
            "DISP-AUDIT-003");

    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).get("OPERATOR")).isEqualTo("commander");
    assertThat(rows.get(0).get("APPROVED_BY"))
        .as("非审批通道触发的执行不应有批准者")
        .isNull();
  }

  // ------------------------------------------------------------------
  // 执行辅助
  // ------------------------------------------------------------------

  private void execute(
      String actionId, Map<String, Object> params, String role, String idempotencyKey) {
    com.example.border.ontology.action.ActionExecutor executor =
        appContext.getBean(beanName(actionId), com.example.border.ontology.action.ActionExecutor.class);
    executor.execute(
        new com.example.border.ontology.action.ActionRequest(actionId, params, idempotencyKey),
        new com.example.border.ontology.action.ActionContext(
            role, role, Instant.now(), Map.of(), params));
  }

  private void executeApproved(
      String actionId, Map<String, Object> params, String role, String approvedBy, String idempotencyKey) {
    com.example.border.app.action.ApprovedActionExecutor executor =
        appContext.getBean(
            beanName(actionId), com.example.border.app.action.ApprovedActionExecutor.class);
    executor.executeApproved(
        new com.example.border.ontology.action.ActionRequest(actionId, params, idempotencyKey),
        new com.example.border.ontology.action.ActionContext(
            role, role, Instant.now(), Map.of(), params),
        approvedBy);
  }

  private String beanName(String actionId) {
    return actionId.substring(0, 1).toLowerCase() + actionId.substring(1) + "Executor";
  }

  /** 插入一条布控指令。 */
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

  /**
   * 插入一条办理中的处置任务。
   *
   * <p>状态 IN_PROGRESS —— 只有办理中的任务才能提交处置结果（生命周期前置状态）。
   */
  private void insertDisposalTask(String taskCode) {
    jdbc.update(
        "INSERT INTO otp_disposal_task (id, task_code, task_type, status, assignee_id,"
            + " source_order_code, conclusion, tenant_id, source_system, source_record_id,"
            + " valid_from, object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        "01ARZ3NDEKTSV4RRFFQ69G5" + String.format("%02X", Math.abs(taskCode.hashCode()) % 256),
        taskCode,
        "DISPOSAL",
        "IN_PROGRESS",
        "P002",
        "ORD-2026-001",
        "查验发现违禁品",
        "default",
        "BORDER",
        taskCode,
        "2026-01-01T00:00:00",
        1,
        "2026-01-01T00:00:00",
        "2026-01-01T00:00:00");
  }
}
