package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.app.action.ActionApprovalPermissions;
import com.example.border.app.action.ActionProposalEntity;
import com.example.border.app.action.ActionProposalService;
import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionExecutor;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.action.AuthorizationException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试 6：R3 动作直调被拒，提案 + 审批后成功。
 *
 * <p><b>为什么这条是整套治理的地基</b>：R3（不可逆）动作的价值全在「必须人工确认」这一条上。
 * 若直调能过，这道闸门就是装饰；若审批后仍失败，人工确认就是负担。
 * 两个方向都要验，且必须验的是<b>同一个动作</b> —— 只验一个方向，另一种失效方式会漏过去。
 *
 * <p><b>为什么逐个 R3 动作都要走一遍全通道</b>：审批权判定读的是
 * {@code roles.yaml} 投影出的 {@code ActionApprovalPermissions}，
 * 而这份投影与 {@code authorization.allow} 是<b>两份独立声明</b> ——
 * 漏写一个 {@code approve:<actionId>} 不会让任何地方报错，
 * 只会在那个动作上让「提案能提、永远没人能批」悄悄发生。
 * 逐个动作跑全通道，是唯一能把它<b>炸出来</b>的办法。
 */
@SpringBootTest
class R3GateContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "r3_gate");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired ActionProposalService proposalService;
  @Autowired org.springframework.context.ApplicationContext appContext;

  // ==================================================================
  // 直调被拒
  // ==================================================================

  @Test
  @DisplayName("R3 动作直调一律被拒 —— 错误码是 RISK_REQUIRES_APPROVAL")
  void r3DirectCallIsRejected() {
    // 目标必须存在 —— 否则第 2 道校验（目标加载）会先抛 NOT_FOUND，
    // 走不到第 5 道的 R3 闸门。校验顺序是设计规定的：参数 → 目标 → 规则 → 权限 → R3。
    insertControlOrder("ORD-R3-DIRECT");

    ActionExecutor executor = directExecutorFor("closeControlOrder");
    ActionRequest request =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "ORD-R3-DIRECT", "reason", "直调测试"),
            "idem-r3-direct-1");

    ActionContext context = contextFor("commander", Map.of());

    assertThatThrownBy(() -> executor.execute(request, context))
        .isInstanceOf(AuthorizationException.class)
        .satisfies(
            e -> {
              AuthorizationException auth = (AuthorizationException) e;
              assertThat(auth.errorCode())
                  .as("R3 直调的错误码应是 RISK_REQUIRES_APPROVAL")
                  .isEqualTo(AuthorizationException.RISK_ERROR_CODE);
            });
  }

  @Test
  @DisplayName("R3 动作即便角色持有执行权，直调仍被拒 —— 闸门不看角色")
  void r3GateIgnoresRole() {
    insertControlOrder("ORD-R3-ROLE");

    ActionExecutor executor = directExecutorFor("markOrderDisposed");
    ActionRequest request =
        new ActionRequest(
            "markOrderDisposed",
            Map.of("order_code", "ORD-R3-ROLE", "reason", "角色测试"),
            "idem-r3-role-1");

    // admin 权限是 "*"，比 commander 更宽 —— 仍必须被拒。
    ActionContext context = contextFor("admin", Map.of());

    assertThatThrownBy(() -> executor.execute(request, context))
        .isInstanceOf(AuthorizationException.class);
  }

  // ==================================================================
  // 全通道：三个 R3 动作逐个走完 提案 → 审批 → 执行
  // ==================================================================

  /**
   * 三个 R3 动作逐个走完提案—审批通道。
   *
   * <p><b>审批权取自真实投影</b>（{@code ActionApprovalPermissions.of(role)}），
   * 而不是像旧测试那样手工传一份 {@code List.of("approve:...")} ——
   * 手工传等于把「角色到底有没有审批权」这件事<b>从测试里抹掉</b>，
   * 于是 {@code roles.yaml} 漏写 {@code approve:suspendControlOrder} 这类缺陷
   * 永远测不出来（旧测试正是这样漏过去的）。
   */
  @ParameterizedTest(name = "{0} 走提案—审批通道后执行成功")
  @CsvSource({
    "closeControlOrder, RELEASED",
    "suspendControlOrder, SUSPENDED",
    "markOrderDisposed, DISPOSED"
  })
  @DisplayName("每个 R3 动作经提案 + 审批后执行成功 —— 审批权取自本体角色投影")
  void r3SucceedsAfterApproval(String actionId, String expectedStatus) {
    String orderCode = "ORD-R3-APPROVED-" + actionId;
    insertControlOrder(orderCode);

    Map<String, Object> params = new LinkedHashMap<>();
    params.put("order_code", orderCode);
    params.put("reason", "审批通道测试");

    // 1) 提案 —— 只登记，不执行。
    ActionProposalEntity proposal = proposalService.propose(actionId, params, "inspector");
    assertThat(proposal.getStatus()).isEqualTo(ActionProposalService.STATUS_PENDING);
    assertThat(proposal.getActionId()).isEqualTo(actionId);

    // 提案阶段不产生任何状态变更 —— 布控仍在 ACTIVE。
    assertThat(statusOf(orderCode)).isEqualTo("ACTIVE");

    // 2) 审批 —— 无审批权的角色先被拒。
    assertThatThrownBy(
            () ->
                proposalService.checkApprovePermission(
                    "inspector", actionId, ActionApprovalPermissions.of("inspector")))
        .as("inspector 不持有 %s 的审批权，应被拒", actionId)
        .isInstanceOf(AuthorizationException.class);

    // 3) 有审批权的角色批准 —— 权限取自本体投影，不手工构造。
    proposalService.checkApprovePermission(
        "commander", actionId, ActionApprovalPermissions.of("commander"));
    proposalService.decide(proposal.getId(), "commander", true);

    com.example.border.app.action.ApprovedActionExecutor executor = executorFor(actionId);
    ActionRequest request =
        new ActionRequest(actionId, params, "idem-r3-approved-" + actionId);
    ActionResult result = executor.executeApproved(request, contextFor("commander", Map.of()), "commander");

    assertThat(result).as("%s 审批后应执行成功", actionId).isNotNull();
    assertThat(statusOf(orderCode))
        .as("%s 审批后布控状态应变为 %s", actionId, expectedStatus)
        .isEqualTo(expectedStatus);
  }

  /**
   * 每个 R3 动作都必须<b>有角色持有其审批权</b> —— 否则审批通道在结构上不可达。
   *
   * <p>这条直接对着 {@code roles.yaml} 的投影断言：
   * 少一个 {@code approve:<actionId>}，动作就永远卡在提案阶段。
   */
  @ParameterizedTest(name = "{0} 至少有一个角色持有审批权")
  @CsvSource({"closeControlOrder", "suspendControlOrder", "markOrderDisposed"})
  @DisplayName("每个 R3 动作都至少有一个角色持有审批权 —— 审批通道可达")
  void everyR3ActionHasAnApprover(String actionId) {
    List<String> approvers =
        List.of("admin", "duty_officer", "inspector", "commander").stream()
            .filter(role -> ActionApprovalPermissions.canApprove(role, actionId))
            .toList();

    assertThat(approvers)
        .as("动作 %s 没有任何角色持有 approve:%s —— 提案能提但永远没人能批", actionId, actionId)
        .isNotEmpty();
  }

  @Test
  @DisplayName("提案被拒时不执行任何副作用")
  void rejectedProposalHasNoSideEffect() {
    insertControlOrder("ORD-R3-REJECTED");

    Map<String, Object> params = new LinkedHashMap<>();
    params.put("order_code", "ORD-R3-REJECTED");
    params.put("reason", "拒绝测试");

    ActionProposalEntity proposal = proposalService.propose("closeControlOrder", params, "inspector");
    proposalService.decide(proposal.getId(), "commander", false);

    assertThat(proposalService.require(proposal.getId()).getStatus())
        .isEqualTo(ActionProposalService.STATUS_REJECTED);
    assertThat(statusOf("ORD-R3-REJECTED"))
        .as("提案被拒后布控状态不变")
        .isEqualTo("ACTIVE");
  }

  /** 取动作对应的执行器 bean —— 返回具体实现类，两个契约接口它都实现。 */
  private com.example.border.app.action.ApprovedActionExecutor executorFor(String actionId) {
    String beanName = actionId.substring(0, 1).toLowerCase() + actionId.substring(1) + "Executor";
    return appContext.getBean(beanName, com.example.border.app.action.ApprovedActionExecutor.class);
  }

  /** 取动作对应的执行入口（直调用）。 */
  private ActionExecutor directExecutorFor(String actionId) {
    String beanName = actionId.substring(0, 1).toLowerCase() + actionId.substring(1) + "Executor";
    return appContext.getBean(beanName, ActionExecutor.class);
  }

  /** 构造执行上下文。 */
  private ActionContext contextFor(String role, Map<String, Object> target) {
    return new ActionContext(role, role, Instant.now(), target, Map.of());
  }

  /** 插入一条布控指令。 */
  private void insertControlOrder(String orderCode) {
    // 主键是 26 位 ULID —— 用订单号的确定性摘要补齐，长度与字符集都与真实 ULID 一致。
    String id = "01ARZ3NDEKTSV4RRFFQ69G5F" + String.format("%02d", Math.abs(orderCode.hashCode()) % 100);
    jdbc.update(
        "INSERT INTO otp_control_order (id, order_code, vessel_id, control_type, status,"
            + " effective_from, tenant_id, source_system, source_record_id, valid_from,"
            + " object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        id,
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

  /** 查布控状态。 */
  private String statusOf(String orderCode) {
    return jdbc.queryForObject(
        "SELECT status FROM otp_control_order WHERE order_code = ?", String.class, orderCode);
  }
}
