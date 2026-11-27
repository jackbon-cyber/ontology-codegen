package com.example.border.ontology.generator.action;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.migration.MigrationGenerator;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Task 8c：待办、审批、审计、幂等与提案—审批通道的契约测试。
 *
 * <p>覆盖 openspec「Action 审计留痕」「Action 幂等」「R3 动作的强制拒绝与提案审批」
 * 三条 Requirement，以及「待办与审批单相互独立」。
 *
 * <p>本轮的四条底线：
 *
 * <ol>
 *   <li>幂等记录写在<b>副作用之前</b>，且与副作用同事务 —— 副作用只发生一次；
 *   <li>审批通过后走<b>同一个执行入口</b>，复用全部契约步骤；
 *   <li>审批者<b>另行记录</b>，不覆盖执行者；
 *   <li>待办与审批单是<b>两张表</b>，互不影响。
 * </ol>
 */
class ActionGovernanceTest {

  private static Path ontologyDir;

  @TempDir Path outputRoot;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                ActionGovernanceTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("action-ontology").toAbsolutePath().normalize();
  }

  private GeneratorContext context() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    return new GeneratorContext(
        ontology,
        ontologyDir,
        outputRoot,
        ontology.version(),
        GeneratorContext.computeContentHash(ontologyDir));
  }

  private String executor(String id) throws IOException {
    GeneratorContext ctx = context();
    return ActionExecutorTemplate.render(ctx, ctx.ontology().actionTypes().get(id));
  }

  private String transaction(String id) throws IOException {
    GeneratorContext ctx = context();
    return ActionExecutorTemplate.renderTransaction(ctx, ctx.ontology().actionTypes().get(id));
  }

  // ------------------------------------------------------------------
  // 幂等
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 15：缺幂等键抛 ValidationException（INVALID_ARGUMENT），同键异体抛 IdempotencyException")
  void idempotencyFailureModesUseDistinctExceptions() throws IOException {
    String executor = executor("submitInspectionResult");
    String idempotencyService = IdempotencyTemplate.renderService();

    // 缺键 → 参数错误（400）。
    assertThat(executor).contains("Idempotency-Key");
    assertThat(executor).contains("缺少幂等键");
    assertThat(executor).contains("ValidationException");

    // 同键异体 → 幂等冲突（409）。
    assertThat(executor).contains("IdempotencyException");
    assertThat(executor).contains("IDEMPOTENCY_MISMATCH");
    assertThat(idempotencyService).contains("IDEMPOTENCY_MISMATCH");
  }
  @Test
  @DisplayName("断言 16：幂等记录写在副作用之前 —— 副作用只发生一次")
  void idempotencyClaimHappensBeforeEffects() throws IOException {
    String transaction = transaction("submitInspectionResult");

    int claim = transaction.indexOf("idempotencyService.claim(");
    int effects = transaction.indexOf("effectsApplier.apply(");
    int complete = transaction.indexOf("idempotencyService.complete(");
    int audit = transaction.indexOf("auditService.record(");

    assertThat(claim).as("幂等认领必须存在").isGreaterThanOrEqualTo(0);
    assertThat(effects).as("副作用应用必须存在").isGreaterThanOrEqualTo(0);
    assertThat(claim)
        .as("幂等记录必须在副作用之前写入 —— 否则副作用会发生两次")
        .isLessThan(effects);
    assertThat(complete).as("幂等结果回填必须存在").isGreaterThanOrEqualTo(0);
    assertThat(audit).as("审计留痕必须存在").isGreaterThanOrEqualTo(0);
    assertThat(complete).as("幂等结果回填在审计之后").isGreaterThan(audit);
  }

  @Test
  @DisplayName("断言 17：请求体哈希是确定且稳定的 —— 规范化 JSON 的 SHA-256")
  void requestHashIsCanonicalAndStable() throws IOException {
    String idempotencyService = IdempotencyTemplate.renderService();
    String codec = ActionJsonTemplate.render();

    // 哈希落在规范化 JSON 上，而不是 Map 的默认哈希 —— 默认哈希不稳定。
    assertThat(idempotencyService).contains("hashRequest");
    assertThat(idempotencyService).contains("ActionJsonCodec.sha256");
    assertThat(idempotencyService).contains("writeCanonical");

    // 规范化：Map 的键排序后再序列化。
    assertThat(codec).contains("writeCanonical");
    assertThat(codec).contains("Collections.sort");
    assertThat(codec).contains("SHA-256");
  }

  @Test
  @DisplayName("断言 18：同键同体返回首次的结果，不重复执行")
  void sameKeySameBodyReplaysFirstResult() throws IOException {
    String executor = executor("submitInspectionResult");

    assertThat(executor).contains("idempotencyService.find(");
    assertThat(executor).contains("idempotencyService.toResult(");
    // 命中首次结果时直接返回，不再走事务段（副作用不会重演）。
    assertThat(executor).contains("replay");
  }

  // ------------------------------------------------------------------
  // 提案—审批通道
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 19：提案与审批端点齐备")
  void proposalAndApprovalEndpointsExist() throws IOException {
    String controller = ApprovalTemplate.renderProposalController(context());

    assertThat(controller).contains("/api/v1/actions/{actionId}/proposals");
    assertThat(controller).contains("/api/v1/proposals/{proposalId}/approve");
    assertThat(controller).contains("/api/v1/proposals/{proposalId}/reject");
  }

  @Test
  @DisplayName("断言 20：审批时校验调用方角色的 permissions 含 approve:<actionId>")
  void approvalRequiresApprovePermission() throws IOException {
    String service = ApprovalTemplate.renderProposalService();

    assertThat(service).contains("approve:");
    assertThat(service).contains("PERMISSION_DENIED");
    assertThat(service).contains("AuthorizationException");

    // 权限取自本体的 roles.yaml —— 判定基于声明而非角色名猜测。
    String permissions = ApprovalTemplate.renderRolePermissions(context());
    assertThat(permissions).contains("approve:closeControlOrder");
  }

  @Test
  @DisplayName("断言 21：审批通过后复用同一个执行入口的全部契约步骤")
  void approvedExecutionReusesTheSameEntryPoint() throws IOException {
    String executor = executor("closeControlOrder");
    String service = ApprovalTemplate.renderProposalService();
    String controller = ApprovalTemplate.renderProposalController(context());

    // 执行入口只有一个内部实现；直调与审批通过都走它。
    assertThat(executor).contains("executeInternal(");
    assertThat(executor).contains("executeApproved(");
    // 契约步骤全在 executeInternal 里。
    String body = methodBody(executor, "private ActionResult executeInternal(");
    assertThat(body).contains("validateRequest(");
    assertThat(body).contains("loadTarget(");
    assertThat(body).contains("validateRules(");
    assertThat(body).contains("checkAuthorization(");
    // 幂等在进事务段之前；事务段承载副作用。
    assertThat(body).contains("checkIdempotency(request)");
    assertThat(body).contains("transaction.execute(");

    // 审批通过后调用的是同一个入口的审批变体 —— 不是另写一条执行路径。
    assertThat(controller).contains("executeApproved(");
    assertThat(service).doesNotContain("effectsApplier");
    assertThat(service).doesNotContain("outcomeRouter");
  }

  @Test
  @DisplayName("断言 22：审批拒绝不执行 —— 提案状态置 REJECTED")
  void rejectionDoesNotExecute() throws IOException {
    String controller = ApprovalTemplate.renderProposalController(context());

    String reject = methodBody(controller, "public ResponseEntity<Map<String, Object>> reject(");
    assertThat(reject).contains("REJECTED");
    assertThat(reject).doesNotContain("executeApproved(");
    assertThat(reject).doesNotContain("transaction");
  }

  // ------------------------------------------------------------------
  // 审批人审计独立性
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 23：执行者与批准者分别落位，互不覆盖")
  void executorAndApproverAreRecordedSeparately() throws IOException {
    String audit = AuditTemplate.renderService();
    String transaction = transaction("closeControlOrder");

    // 审计表同时有执行者与批准者两列。
    assertThat(audit).contains("operator");
    assertThat(audit).contains("approved_by");

    // 事务段把两者作为**不同的参数**传进去 —— 不是同一个值。
    assertThat(transaction).contains("auditService.record(");
    String record = callArguments(transaction, "auditService.record(");
    assertThat(record).contains("context.userId()");
    assertThat(record).contains("approvedBy");
    assertThat(record).as("执行者与批准者必须是两个不同的实参").doesNotContain("approvedBy, context.userId()");
  }

  // ------------------------------------------------------------------
  // 待办与审批单相互独立
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 24：待办与审批单落在两张表上，互不影响")
  void pendingActionsAndApprovalsLiveInSeparateTables() throws IOException {
    // 表与列层面判定 —— 源码注释里提到另一张表是正常的（正是在说明两者独立）。
    String pendingEntity = PendingActionTemplate.renderEntity();
    String approvalEntity = ApprovalTemplate.renderEntity();

    assertThat(pendingEntity).contains("@Table(name = \"pending_action\")");
    assertThat(pendingEntity).doesNotContain("@Table(name = \"approval_request\")");
    // 待办表没有审批单专属的列。
    assertThat(pendingEntity).doesNotContain("approved_by");
    assertThat(pendingEntity).doesNotContain("requested_by");

    assertThat(approvalEntity).contains("@Table(name = \"approval_request\")");
    assertThat(approvalEntity).doesNotContain("@Table(name = \"pending_action\")");
    // 审批单有发起人与批准人 —— 待办没有。
    assertThat(approvalEntity).contains("requested_by");
    assertThat(approvalEntity).contains("approved_by");
  }

  @Test
  @DisplayName("断言 25：命中分支后待办与审批单分别生成，数量各自正确")
  void pendingActionsAndApprovalsAreCountedSeparately() throws IOException {
    String transaction = transaction("submitInspectionResult");

    assertThat(transaction).contains("branch.pendingActions()");
    assertThat(transaction).contains("branch.requiredApprovals()");
    // 两个列表各自回填到执行结果，互不混用。
    assertThat(transaction).contains("pendingActionService");
    assertThat(transaction).contains("approvalService");
    // 两个服务各自被调用一次 —— 各自写各自那张表。
    assertThat(transaction).containsPattern("pendingActionService\\s*\\.create\\(");
    assertThat(transaction).containsPattern("approvalService\\s*\\.create\\(");
    assertThat(transaction).contains("pendingActions, approvals");
  }

  @Test
  @DisplayName("断言 26：治理四表的 DDL 里待办与审批单确实是两张表")
  void governanceSchemaKeepsTwoSeparateTables() {
    String ddl = ActionGovernanceSchema.DDL;

    assertThat(ddl).contains("CREATE TABLE IF NOT EXISTS pending_action");
    assertThat(ddl).contains("CREATE TABLE IF NOT EXISTS approval_request");
    assertThat(ddl).contains("CREATE TABLE IF NOT EXISTS action_audit");
    assertThat(ddl).contains("CREATE TABLE IF NOT EXISTS idempotency_record");
    // 待办表里不得出现审批单专属的列。
    assertThat(tableBody(ddl, "pending_action")).doesNotContain("approved_by");
    assertThat(tableBody(ddl, "approval_request")).contains("approved_by");
  }

  @Test
  @DisplayName("断言 26 补充：治理表的 DDL 落进迁移脚本 —— 否则生成物没有这些表")
  void governanceDdlReachesTheMigrationScript() throws IOException {
    String sql = new MigrationGenerator().render(context());

    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS pending_action");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS approval_request");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS action_proposal");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS action_audit");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS idempotency_record");
    // 幂等键列唯一 —— 同键异体的判定依赖它。
    assertThat(tableBody(sql, "idempotency_record")).contains("idempotency_key");
    assertThat(tableBody(sql, "idempotency_record")).contains("UNIQUE");
  }

  // ------------------------------------------------------------------
  // 无占位标记
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 27：本轮新增的生成源码不含字符串 TODO")
  void newGeneratedSourcesContainNoTodoMarker() throws IOException {
    assertThat(IdempotencyTemplate.renderService()).doesNotContain("TODO");
    assertThat(AuditTemplate.renderService()).doesNotContain("TODO");
    assertThat(PendingActionTemplate.renderService()).doesNotContain("TODO");
    assertThat(ActionJsonTemplate.render()).doesNotContain("TODO");
    assertThat(ApprovalTemplate.renderService()).doesNotContain("TODO");
    assertThat(ApprovalTemplate.renderProposalService()).doesNotContain("TODO");
    assertThat(ApprovalTemplate.renderProposalController(context())).doesNotContain("TODO");
    assertThat(ApprovalTemplate.renderRolePermissions(context())).doesNotContain("TODO");
    assertThat(transaction("submitInspectionResult")).doesNotContain("TODO");
    assertThat(executor("submitInspectionResult")).doesNotContain("TODO");
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 取某个方法的方法体（从方法签名到下一个同缩进的成员声明之前）。 */
  private String methodBody(String text, String signature) {
    int start = text.indexOf(signature);
    if (start < 0) {
      return "";
    }
    int end = text.indexOf("\n  public ", start + 1);
    int endPrivate = text.indexOf("\n  private ", start + 1);
    if (endPrivate >= 0 && (end < 0 || endPrivate < end)) {
      end = endPrivate;
    }
    if (end < 0) {
      end = text.length();
    }
    return text.substring(start, end);
  }

  /** 取一次方法调用的实参文本（从左括号到配对的右括号）。 */
  private String callArguments(String text, String call) {
    int start = text.indexOf(call);
    if (start < 0) {
      return "";
    }
    int open = text.indexOf('(', start);
    int depth = 0;
    for (int i = open; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '(') {
        depth++;
      } else if (c == ')') {
        depth--;
        if (depth == 0) {
          return text.substring(open + 1, i);
        }
      }
    }
    return "";
  }

  /** 取 DDL 里某张表的建表语句体。 */
  private String tableBody(String ddl, String table) {
    int start = ddl.indexOf("CREATE TABLE IF NOT EXISTS " + table);
    if (start < 0) {
      return "";
    }
    int end = ddl.indexOf(";", start);
    return ddl.substring(start, end);
  }
}
