package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.app.action.ActionExecutorRegistry;
import com.example.border.app.action.ApprovedActionExecutor;
import com.example.border.app.runtime.InterpretedActionRouter;
import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionExecutor;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.action.AuthorizationException;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试：生成执行器与运行时解释器必须行为一致。
 *
 * <p><b>这份测试为什么存在</b>：「渐进替换」让 {@code closeControlOrder}
 * 同时存在两条执行路径 —— 编译期生成的执行器，与运行时读 YAML 的解释器。
 * 两条路径<b>必须</b>给出相同的结果、相同的事件、相同的审计。
 *
 * <p><b>不一致的症状是什么</b>：「有时候能解控、有时候不能」。
 * 那种 bug 往往在演示现场才暴露，且现场看起来是「随机的」——
 * 因为走哪条路径取决于应用启动时覆盖有没有生效。
 * 所以它必须被测试钉死，而不是靠人记得去看。
 *
 * <p><b>对拍怎么做</b>：同一个动作、同一个入参、同一份前置数据，
 * 分别喂给两条路径，比较四类可观察事实：执行结果、落库结果、审计留痕、事件集合。
 *
 * <p><b>为什么比对「可观察事实」而不是内部状态</b>：内部实现必然不同
 * （一个用 setter，一个用反射），比内部没有意义。
 * 可观察事实才是契约 —— 调用方能依赖的东西。
 */
@SpringBootTest
class InterpretedParityContractTest extends IsolatedDatabaseTest {

  @org.springframework.test.context.DynamicPropertySource
  static void isolateDatabase(org.springframework.test.context.DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "interpreted_parity");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired ApplicationContext appContext;

  /** 取生成执行器 —— 按 bean 名从容器取，绕过注册表（注册表里已是解释器）。 */
  private ActionExecutor generatedExecutor(String actionId) {
    String beanName = actionId.substring(0, 1).toLowerCase() + actionId.substring(1) + "Executor";
    return appContext.getBean(beanName, ActionExecutor.class);
  }

  private ActionContext contextFor(String role) {
    return new ActionContext(role, role, Instant.now(), Map.of(), Map.of());
  }

  // ==================================================================
  // 1. 覆盖确实生效了
  // ==================================================================

  @Test
  @DisplayName("closeControlOrder 已切换到运行时解释器")
  void closeControlOrderIsInterpreted() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);
    assertThat(registry.find("closeControlOrder")).isInstanceOf(InterpretedActionRouter.class);
    // 生成执行器仍然存在 —— 两条路径并排，才能对拍。
    assertThat(generatedExecutor("closeControlOrder"))
        .isNotInstanceOf(InterpretedActionRouter.class);
  }

  // ==================================================================
  // 2. R3 直调被拒 —— 两条路径
  // ==================================================================

  @Test
  @DisplayName("对拍：R3 直调在两条路径上都被拒，错误码相同")
  void r3DirectCallRejectedOnBothPaths() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);
    ActionExecutor interpreted = registry.find("closeControlOrder");
    ActionExecutor generated = generatedExecutor("closeControlOrder");

    seedControlOrder("PARITY-R3-DIRECT", "ACTIVE");

    ActionRequest request =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "PARITY-R3-DIRECT", "reason", "对拍测试"),
            "idem-parity-r3-1");

    assertThatThrownBy(() -> interpreted.execute(request, contextFor("commander")))
        .isInstanceOf(AuthorizationException.class)
        .satisfies(
            e ->
                assertThat(((AuthorizationException) e).errorCode())
                    .isEqualTo("RISK_REQUIRES_APPROVAL"));

    assertThatThrownBy(() -> generated.execute(request, contextFor("commander")))
        .isInstanceOf(AuthorizationException.class)
        .satisfies(
            e ->
                assertThat(((AuthorizationException) e).errorCode())
                    .isEqualTo("RISK_REQUIRES_APPROVAL"));
  }

  // ==================================================================
  // 3. 审批后执行 —— 落库与审计一致
  // ==================================================================

  @Test
  @DisplayName("对拍：审批后执行，两条路径的落库值与审计留痕完全一致")
  void approvedExecutionParityOnBothPaths() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);
    ActionExecutor interpreted = registry.find("closeControlOrder");
    ActionExecutor generated = generatedExecutor("closeControlOrder");

    seedControlOrder("PARITY-OK-INT", "ACTIVE");
    seedControlOrder("PARITY-OK-GEN", "ACTIVE");

    ActionRequest interpretedRequest =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "PARITY-OK-INT", "reason", "解除布控"),
            "idem-parity-ok-1");
    ActionRequest generatedRequest =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "PARITY-OK-GEN", "reason", "解除布控"),
            "idem-parity-ok-2");

    ActionResult interpretedResult =
        ((ApprovedActionExecutor) interpreted)
            .executeApproved(interpretedRequest, contextFor("commander"), "APPROVER-1");
    ActionResult generatedResult =
        ((ApprovedActionExecutor) generated)
            .executeApproved(generatedRequest, contextFor("commander"), "APPROVER-1");

    // 执行结果一致。
    // 比较前先摘掉身份字段 —— 两条路径各动一条布控指令，
    // 指令号与来源记录号必然不同，那是「两条不同的数据」而不是「行为不一致」。
    assertThat(withoutIdentity(interpretedResult.data()))
        .isEqualTo(withoutIdentity(generatedResult.data()));

    // 落库结果一致。
    assertThat(statusOf("PARITY-OK-INT"))
        .isEqualTo(statusOf("PARITY-OK-GEN"))
        .isEqualTo("RELEASED");
    assertThat(reasonOf("PARITY-OK-INT"))
        .isEqualTo(reasonOf("PARITY-OK-GEN"))
        .isEqualTo("解除布控");

    // 审计留痕一致。
    AuditRow interpretedAudit = latestAudit("PARITY-OK-INT");
    AuditRow generatedAudit = latestAudit("PARITY-OK-GEN");
    assertThat(interpretedAudit.actionId).isEqualTo(generatedAudit.actionId);
    assertThat(interpretedAudit.operator).isEqualTo(generatedAudit.operator);
    assertThat(interpretedAudit.approvedBy).isEqualTo(generatedAudit.approvedBy);
    assertThat(interpretedAudit.targetObjectType)
        .isEqualTo(generatedAudit.targetObjectType)
        .isEqualTo("otp_control_order");
    // 各自的 target_key 指向自己那条布控指令 —— 两条路径定位的是同一种东西。
    assertThat(interpretedAudit.targetKey).isEqualTo("PARITY-OK-INT");
    assertThat(generatedAudit.targetKey).isEqualTo("PARITY-OK-GEN");
    // 执行者与批准者分列两字段 —— 批准者绝不覆盖执行者。
    assertThat(interpretedAudit.approvedBy).isEqualTo("APPROVER-1");
    assertThat(interpretedAudit.operator).isEqualTo("commander");

    // 事件集合一致。
    assertThat(interpretedResult.emittedEvents())
        .isEqualTo(generatedResult.emittedEvents())
        .containsExactly("otp.workflow.changed");
  }

  // ==================================================================
  // 4. 参数校验 —— 两条路径
  // ==================================================================

  @Test
  @DisplayName("对拍：缺必填参数在两条路径上都被拒，消息都点名参数")
  void missingParameterRejectedOnBothPaths() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);
    ActionExecutor interpreted = registry.find("closeControlOrder");
    ActionExecutor generated = generatedExecutor("closeControlOrder");

    ActionRequest request =
        new ActionRequest(
            "closeControlOrder", Map.of("order_code", "PARITY-PARAM"), "idem-parity-p-1");

    assertThatThrownBy(() -> interpreted.execute(request, contextFor("commander")))
        .hasMessageContaining("reason");
    assertThatThrownBy(() -> generated.execute(request, contextFor("commander")))
        .hasMessageContaining("reason");
  }

  // ==================================================================
  // 5. 目标不存在 —— 两条路径
  // ==================================================================

  @Test
  @DisplayName("对拍：目标不存在在两条路径上都报 NOT_FOUND")
  void missingTargetRejectedOnBothPaths() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);
    ActionExecutor interpreted = registry.find("closeControlOrder");
    ActionExecutor generated = generatedExecutor("closeControlOrder");

    ActionRequest request =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "PARITY-NOT-EXIST", "reason", "对拍测试"),
            "idem-parity-n-1");

    assertThatThrownBy(() -> interpreted.execute(request, contextFor("commander")))
        .hasMessageContaining("目标对象不存在");
    assertThatThrownBy(() -> generated.execute(request, contextFor("commander")))
        .hasMessageContaining("目标对象不存在");
  }

  // ==================================================================
  // 6. 幂等 —— 两条路径
  // ==================================================================

  @Test
  @DisplayName("对拍：同键同体在两条路径上都重放首次结果，不重复落库")
  void idempotentReplayParityOnBothPaths() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);
    ActionExecutor interpreted = registry.find("closeControlOrder");
    ActionExecutor generated = generatedExecutor("closeControlOrder");

    seedControlOrder("PARITY-IDEM-INT", "ACTIVE");
    seedControlOrder("PARITY-IDEM-GEN", "ACTIVE");

    ActionRequest interpretedRequest =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "PARITY-IDEM-INT", "reason", "幂等对拍"),
            "idem-parity-idem-1");
    ActionRequest generatedRequest =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "PARITY-IDEM-GEN", "reason", "幂等对拍"),
            "idem-parity-idem-2");

    ActionResult firstInterpreted =
        ((ApprovedActionExecutor) interpreted)
            .executeApproved(interpretedRequest, contextFor("commander"), "APPROVER-1");
    ActionResult firstGenerated =
        ((ApprovedActionExecutor) generated)
            .executeApproved(generatedRequest, contextFor("commander"), "APPROVER-1");

    ActionResult replayInterpreted =
        ((ApprovedActionExecutor) interpreted)
            .executeApproved(interpretedRequest, contextFor("commander"), "APPROVER-1");
    ActionResult replayGenerated =
        ((ApprovedActionExecutor) generated)
            .executeApproved(generatedRequest, contextFor("commander"), "APPROVER-1");

    // 重放的结果在<b>两条路径之间</b>一致。
    // 注意：不能拿重放结果与首次结果直接比 —— 重放走的是「从幂等记录 JSON 回读」，
    // 而 JSON 里 datetime 是字符串、整数是 Long。
    // 那是幂等存储的既有行为，<b>两条路径同样如此</b>，不是解释器引入的偏差。
    assertThat(withoutIdentity(replayInterpreted.data()))
        .isEqualTo(withoutIdentity(replayGenerated.data()));

    // 重放确实没有再执行一遍 —— 状态还是 RELEASED（而不是又跑一次副作用）。
    assertThat(statusOf("PARITY-IDEM-INT")).isEqualTo("RELEASED");
    assertThat(statusOf("PARITY-IDEM-GEN")).isEqualTo("RELEASED");

    // 审计只记一条 —— 重放没有产生第二次副作用。
    assertThat(auditCount("PARITY-IDEM-INT")).isEqualTo(auditCount("PARITY-IDEM-GEN")).isEqualTo(1);
  }

  // ==================================================================
  // 辅助
  // ==================================================================

  private record AuditRow(
      String actionId,
      String targetObjectType,
      String targetKey,
      String operator,
      String approvedBy) {}

  /**
   * 摘掉「这条记录是谁」的身份字段。
   *
   * <p><b>为什么必须摘</b>：两条路径各动一条<b>不同</b>的布控指令，
   * 所以 order_code / source_record_id 必然不同 —— 那是两条不同的数据，
   * 不是行为差异。要比的是<b>行为产生的结果</b>：状态、解控原因、其余属性。
   *
   * <p><b>另一个坑</b>：datetime 字段在两条路径上的<b>类型</b>不同 ——
   * 生成路径返回 {@code LocalDateTime}，解释路径的首次执行也返回
   * {@code LocalDateTime}，但经过幂等 JSON 落库回读后变成 {@code String}。
   * 那是幂等存储的既有行为，两条路径<b>同样</b>如此，不是解释器引入的偏差。
   */
  private static Map<String, Object> withoutIdentity(Map<String, Object> data) {
    Map<String, Object> comparable = new java.util.LinkedHashMap<>(data);
    comparable.remove("order_code");
    comparable.remove("source_record_id");
    return comparable;
  }

  private AuditRow latestAudit(String targetKey) {
    return jdbc.queryForObject(
        "SELECT action_id, target_object_type, target_key, operator, approved_by"
            + " FROM action_audit WHERE target_key = ? ORDER BY executed_at DESC LIMIT 1",
        (rs, rowNum) ->
            new AuditRow(
                rs.getString("action_id"),
                rs.getString("target_object_type"),
                rs.getString("target_key"),
                rs.getString("operator"),
                rs.getString("approved_by")),
        targetKey);
  }

  private int auditCount(String targetKey) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM action_audit WHERE target_key = ?", Integer.class, targetKey);
  }

  private String statusOf(String orderCode) {
    return jdbc.queryForObject(
        "SELECT status FROM otp_control_order WHERE order_code = ?", String.class, orderCode);
  }

  private String reasonOf(String orderCode) {
    return jdbc.queryForObject(
        "SELECT release_reason FROM otp_control_order WHERE order_code = ?",
        String.class,
        orderCode);
  }

  private void seedControlOrder(String orderCode, String status) {
    jdbc.update(
        "INSERT INTO otp_control_order (id, order_code, vessel_id, control_type, status,"
            + " effective_from, tenant_id, source_system, source_record_id, valid_from,"
            + " object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        "01ARZ3NDEKTSV4RRFF" + Math.abs(orderCode.hashCode() % 100000),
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
}
