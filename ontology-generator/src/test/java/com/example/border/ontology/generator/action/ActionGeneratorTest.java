package com.example.border.ontology.generator.action;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Task 8a：Action 执行入口与四道校验的契约测试。
 *
 * <p>本轮覆盖 openspec「Action 执行入口与校验顺序」的四道前置校验
 * （参数 → 目标 → 规则 → 权限）与「R3 动作的强制拒绝」，
 * 以及 ActionController 的入口契约。
 *
 * <p>副作用、分支路由、事件、审计、幂等与提案审批通道由 8b / 8c 覆盖 —— 本轮只断言
 * 「它们的位置在四道校验之后」，不断言其实现。
 */
class ActionGeneratorTest {

  private static Path ontologyDir;

  @TempDir Path outputRoot;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                ActionGeneratorTest.class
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

  private ActionTypeDef action(String id) throws IOException {
    ActionTypeDef def = context().ontology().actionTypes().get(id);
    assertThat(def).as("测试本体中应声明动作 " + id).isNotNull();
    return def;
  }

  private String executor(String id) throws IOException {
    GeneratorContext ctx = context();
    return ActionExecutorTemplate.render(ctx, ctx.ontology().actionTypes().get(id));
  }

  private String controller() throws IOException {
    return ActionControllerTemplate.render(context());
  }

  // ------------------------------------------------------------------
  // 断言 1：outcome 的两个分支都在生成的执行器里
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 1：submitInspectionResult 的执行器含 HIT 与 MISS 两个分支的分支代码")
  void executorContainsBothOutcomeBranches() throws IOException {
    String executor = executor("submitInspectionResult");

    assertThat(executor).contains("HIT");
    assertThat(executor).contains("MISS");
    // 两个分支各自的分支代码 —— 分支序号与条件都落在生成代码里。
    assertThat(executor).contains("分支 1");
    assertThat(executor).contains("分支 2");
    assertThat(executor).contains("equals");
    // 分支声明的事件类型出现在分支代码里。
    assertThat(executor).contains("otp.task.completed");
  }

  // ------------------------------------------------------------------
  // 断言 2：R3 检查在权限通过之后，且不可被审批权角色绕过
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 2：R3 动作在权限校验之后仍抛 RISK_REQUIRES_APPROVAL")
  void r3ActionIsRejectedAfterPermissionCheck() throws IOException {
    String executor = executor("closeControlOrder");

    assertThat(executor).contains("\"R3\"");
    assertThat(executor).contains("RISK_REQUIRES_APPROVAL");
    assertThat(executor).contains("AuthorizationException");

    // 顺序：权限校验在前，R3 闸门在后。
    int permission = executor.indexOf("checkAuthorization");
    int riskGate = executor.indexOf("checkRiskGate");
    assertThat(permission).as("执行器应含权限校验").isGreaterThanOrEqualTo(0);
    assertThat(riskGate).as("执行器应含 R3 闸门").isGreaterThan(permission);
  }

  @Test
  @DisplayName("断言 2 补充：R3 闸门无条件执行 —— 不因调用方持有审批权而放行")
  void r3GateCannotBeBypassedByApprovalRole() throws IOException {
    String executor = executor("closeControlOrder");

    String gate = gateBody(executor);
    assertThat(gate).as("R3 闸门体应存在").isNotBlank();
    // 闸门体里不得出现「审批权」相关的条件 —— 拒绝是无条件的。
    assertThat(gate).doesNotContain("approve");
    assertThat(gate).doesNotContain("审批权");
    assertThat(gate).doesNotContain("requireApproval");
    // 闸门体必须真的抛出拒绝。
    assertThat(gate).contains("riskRequiresApproval");
  }

  /** 取出 R3 闸门方法的方法体（从方法签名到下一个方法声明之前）。 */
  private String gateBody(String executor) {
    int start = executor.indexOf("private void checkRiskGate");
    if (start < 0) {
      return "";
    }
    int end = executor.indexOf("\n  private ", start + 1);
    if (end < 0) {
      end = executor.length();
    }
    return executor.substring(start, end);
  }

  // ------------------------------------------------------------------
  // 断言 3：effects.update.set 的每个键都出现在 update 代码里
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 3：effects.update.set 的每个键都出现在生成的 update 代码里")
  void everyUpdateSetKeyAppearsInUpdateCode() throws IOException {
    String executor = executor("closeControlOrder");

    assertThat(executor).contains("UPDATE_SPEC");
    assertThat(executor).contains("\"status\"");
    assertThat(executor).contains("\"release_reason\"");
    // 值来源同样进代码：常量与请求参数各一条。
    assertThat(executor).contains("RELEASED");
    assertThat(executor).contains("\"reason\"");
  }

  // ------------------------------------------------------------------
  // 断言 4：生成源码不含字符串 TODO
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 4：生成的执行器与控制器不含字符串 TODO")
  void generatedSourcesContainNoTodoMarker() throws IOException {
    assertThat(executor("submitInspectionResult")).doesNotContain("TODO");
    assertThat(executor("closeControlOrder")).doesNotContain("TODO");
    assertThat(controller()).doesNotContain("TODO");
  }

  // ------------------------------------------------------------------
  // 断言 5：ActionController 的入口契约
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 5：ActionController 的路径为 /api/v1/actions/{actionId}，读取 X-Role 与 Idempotency-Key")
  void controllerExposesActionEntryPoint() throws IOException {
    String controller = controller();

    assertThat(controller).contains("/api/v1/actions/{actionId}");
    assertThat(controller).contains("X-Role");
    assertThat(controller).contains("Idempotency-Key");
    assertThat(controller).contains("@PostMapping");
    assertThat(controller).contains("@PathVariable");
  }

  // ------------------------------------------------------------------
  // 本轮补充：四道校验的顺序与位置
  // ------------------------------------------------------------------

  @Test
  @DisplayName("四道校验按 参数 → 目标 → 规则 → 权限 顺序出现，且全部在事务开始之前")
  void fourChecksRunInOrderBeforeTransaction() throws IOException {
    String executor = executor("submitInspectionResult");

    int parameter = executor.indexOf("validateRequest(request)");
    int target = executor.indexOf("loadTarget(request");
    int rules = executor.indexOf("validateRules(");
    int permission = executor.indexOf("checkAuthorization(");
    int riskGate = executor.indexOf("checkRiskGate(");
    int transactionCall = executor.indexOf("transaction.execute(");

    assertThat(parameter).as("应含参数校验").isGreaterThanOrEqualTo(0);
    assertThat(target).as("应含目标加载").isGreaterThan(parameter);
    assertThat(rules).as("应含规则校验").isGreaterThan(target);
    assertThat(permission).as("应含权限校验").isGreaterThan(rules);
    assertThat(riskGate).as("应含 R3 闸门").isGreaterThan(permission);
    assertThat(transactionCall).as("事务段调用应在四道校验之后").isGreaterThan(riskGate);

    // 事务边界不在执行入口里 —— 执行入口本身没有任何事务注解，
    // 因此校验失败时事务连开都没开，副作用与事件在物理上无从发生。
    assertThat(executor).doesNotContain("@Transactional");
    assertThat(executor).doesNotContain("Transactional");

    // 事务边界在事务段类上。
    String transaction = transaction("submitInspectionResult");
    assertThat(transaction).contains("@Transactional");
    assertThat(transaction).contains("public ActionResult execute(");
  }

  /** 事务段源码。 */
  private String transaction(String id) throws IOException {
    GeneratorContext ctx = context();
    return ActionExecutorTemplate.renderTransaction(ctx, ctx.ontology().actionTypes().get(id));
  }

  @Test
  @DisplayName("四道校验各自使用契约层的异常类型与错误码")
  void checksUseContractExceptions() throws IOException {
    String executor = executor("submitInspectionResult");

    assertThat(executor).contains("ValidationException");
    assertThat(executor).contains("NotFoundException");
    assertThat(executor).contains("PreconditionException");
    assertThat(executor).contains("AuthorizationException");
  }

  @Test
  @DisplayName("参数校验覆盖 request.properties 的每个参数并点名参数名")
  void parameterValidationNamesEveryParameter() throws IOException {
    String executor = executor("submitInspectionResult");

    assertThat(executor).contains("\"task_code\"");
    assertThat(executor).contains("\"result\"");
    assertThat(executor).contains("\"score\"");
    assertThat(executor).contains("\"attachments\"");
    // 必填缺失、类型不符、枚举越界、集合形态 —— 四类约束都有对应检查。
    assertThat(executor).contains("缺少必填参数");
    assertThat(executor).contains("类型非法");
    assertThat(executor).contains("取值非法");
    assertThat(executor).contains("集合");
  }

  @Test
  @DisplayName("目标加载按 targetKey 定位，未找到时抛 NOT_FOUND")
  void targetLoadingUsesTargetKey() throws IOException {
    String executor = executor("submitInspectionResult");

    assertThat(executor).contains("task_code");
    assertThat(executor).contains("NotFoundException");
    assertThat(executor).contains("目标对象不存在");
  }

  @Test
  @DisplayName("规则校验逐条求值，未通过的规则被点名")
  void ruleValidationNamesFailingRule() throws IOException {
    String executor = executor("submitInspectionResult");

    assertThat(executor).contains("PreconditionException");
    assertThat(executor).contains("target.status != 'DONE'");
  }

  @Test
  @DisplayName("权限校验按 authorization.allow 判定角色")
  void permissionCheckUsesAllowedRoles() throws IOException {
    String executor = executor("submitInspectionResult");

    assertThat(executor).contains("inspector");
    assertThat(executor).contains("无权执行");
  }

  // ------------------------------------------------------------------
  // Task 8b：副作用应用、分支路由与事件发布
  // ------------------------------------------------------------------

  @Test
  @DisplayName("断言 6：事务段按「副作用 → 分支路由 → 事件收集」的固定顺序执行")
  void transactionRunsEffectsThenBranchThenEvents() throws IOException {
    String transaction = transaction("submitInspectionResult");

    int effects = transaction.indexOf("effectsApplier.apply(");
    int branch = transaction.indexOf("outcomeRouter.route(");
    int events = transaction.indexOf("eventPublisher.publishAfterCommit(");

    assertThat(effects).as("应含副作用应用").isGreaterThanOrEqualTo(0);
    assertThat(branch).as("分支求值必须发生在副作用之后").isGreaterThan(effects);
    assertThat(events).as("事件发布必须发生在分支选定之后").isGreaterThan(branch);
  }

  @Test
  @DisplayName("断言 7：分支未命中抛 BranchUnmatchedException（BRANCH_UNMATCHED），且不被吞掉")
  void unmatchedBranchRaisesBranchUnmatched() throws IOException {
    String router = router("submitInspectionResult");

    assertThat(router).contains("BranchUnmatchedException");
    assertThat(router).contains("BRANCH_UNMATCHED");
    // 异常必须直接抛出，不得被捕获后转成别的异常 —— 转了就丢掉了「分支未命中」这个事实。
    assertThat(router).doesNotContain("catch (BranchUnmatchedException");
  }

  @Test
  @DisplayName("断言 8：事件在事务提交后发布 —— 注册在 afterCommit 回调上")
  void eventsArePublishedAfterCommit() throws IOException {
    String publisher = publisher();

    assertThat(publisher).contains("TransactionSynchronizationManager");
    assertThat(publisher).contains("registerSynchronization");
    assertThat(publisher).contains("afterCommit");
  }

  @Test
  @DisplayName("断言 9：update 只调用声明过的 setter —— 未声明的属性不被整体覆盖")
  void effectsApplyOnlyDeclaredUpdateKeys() throws IOException {
    String applier = applier("submitInspectionResult");

    assertThat(applier).contains("setStatus(");
    // 未在 effects.update.set 中声明的属性不得被写入。
    assertThat(applier).doesNotContain("setTaskCode(");
  }

  @Test
  @DisplayName("断言 10：create 按 set 构造新实体并保存；links 按声明的关系建立关联")
  void effectsCreateAndLinkAreApplied() throws IOException {
    String applier = applier("submitInspectionResult");

    assertThat(applier).contains("new ControlOrderEntity()");
    assertThat(applier).contains("save(");
    assertThat(applier).contains("ISSUED_ORDER");
    assertThat(applier).contains("ORDER_TASK");
  }

  @Test
  @DisplayName("断言 11：事件集合与所选分支的声明完全一致 —— 事务段不硬编码事件类型")
  void eventSetComesFromSelectedBranch() throws IOException {
    String transaction = transaction("submitInspectionResult");
    String router = router("submitInspectionResult");

    // 事务段按分支声明的事件发布，不自己列出事件类型。
    assertThat(transaction).contains("branch.events()");
    assertThat(transaction).doesNotContain("otp.");
    // 路由器的分支声明里，两个分支各自恰好声明一个事件。
    assertThat(countOf(router, "otp.task.completed")).as("两个分支各声明一个事件").isEqualTo(2);
  }

  @Test
  @DisplayName("断言 12：函数实参的 Object → int 转换由生成侧适配")
  void functionInvokerAdaptsObjectToInt() throws IOException {
    String invokers = functionInvokers();

    assertThat(invokers).contains("windowMinutes");
    assertThat(invocations(invokers)).as("应含数值型实参的转换").contains("intValue()");
  }

  @Test
  @DisplayName("断言 12 补充：阶段 1 缺失的函数入参在生成代码里被显式声明其后果")
  void missingFunctionInputsDeclareTheirConsequence() throws IOException {
    String invokers = functionInvokers();

    // HitControlRuleFunction 需要轨迹采样点与规则表达式，本体尚未提供这两类来源。
    // 生成代码必须显式说明「恒返回 INDETERMINATE」—— 否则读者会误判它能真正判定。
    assertThat(invokers).contains("INDETERMINATE");
    assertThat(invokers).contains("TrackSample");
    assertThat(invokers).contains("RuleExpression");
    // 且必须写明「不等于未命中」—— 这是该函数的语义底线（不得静默降级）。
    assertThat(invokers).contains("不等于未命中");
  }
  @Test
  @DisplayName("断言 13：8c 的三段写入位于分支之后、事件之前")
  void governanceWritesSitBetweenBranchAndEvents() throws IOException {
    String transaction = transaction("submitInspectionResult");

    int branch = transaction.indexOf("outcomeRouter.route(");
    int events = transaction.indexOf("eventPublisher.publishAfterCommit(");
    int pending = indexOfPattern(transaction, "pendingActionService\\s*\\.create\\(");
    int approval = indexOfPattern(transaction, "approvalService\\s*\\.create\\(");
    int audit = transaction.indexOf("auditService.record(");

    assertThat(pending).as("应写出待办写入").isGreaterThan(branch);
    assertThat(approval).as("应写出审批单写入").isGreaterThan(pending);
    assertThat(audit).as("应写出审计留痕").isGreaterThan(approval);
    assertThat(events).as("事件发布必须在三段写入之后").isGreaterThan(audit);
  }

  /** 取第一个匹配该正则的位置；不匹配时返回 -1。 */
  private int indexOfPattern(String text, String regex) {
    java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(regex).matcher(text);
    return matcher.find() ? matcher.start() : -1;
  }

  @Test
  @DisplayName("断言 14：本轮新增的生成源码同样不含字符串 TODO")
  void newGeneratedSourcesContainNoTodoMarker() throws IOException {
    assertThat(applier("submitInspectionResult")).doesNotContain("TODO");
    assertThat(router("submitInspectionResult")).doesNotContain("TODO");
    assertThat(publisher()).doesNotContain("TODO");
    assertThat(transaction("submitInspectionResult")).doesNotContain("TODO");
  }

  /** 统计某段文本里子串出现的次数。 */
  private int countOf(String text, String needle) {
    int count = 0;
    int index = text.indexOf(needle);
    while (index >= 0) {
      count++;
      index = text.indexOf(needle, index + needle.length());
    }
    return count;
  }

  /** 副作用应用器源码。 */
  private String applier(String id) throws IOException {
    GeneratorContext ctx = context();
    return EffectsApplierTemplate.render(ctx, ctx.ontology().actionTypes().get(id));
  }

  /** 分支路由器源码。 */
  private String router(String id) throws IOException {
    GeneratorContext ctx = context();
    return OutcomeRouterTemplate.render(ctx, ctx.ontology().actionTypes().get(id));
  }

  /** 事件发布器源码。 */
  private String publisher() {
    return EventPublisherTemplate.render();
  }

  /** 函数实参适配层源码。 */
  private String functionInvokers() throws IOException {
    return EffectsApplierTemplate.renderFunctionInvokers(context().ontology());
  }

  /**
   * 取方法体（用于只检查某一方法的内部）。
   *
   * <p>从方法签名起，到下一个同缩进的成员声明之前为止 —— 避免把整个类的其它内容
   * 混进来，使「只检查这个方法」成为真正的局部断言。
   */
  private String invocations(String text) {
    int start = text.indexOf("private static final Map<String, FunctionInvoker>");
    if (start < 0) {
      return "";
    }
    int end = text.indexOf("\n  private ", start + 1);
    if (end < 0) {
      end = text.length();
    }
    return text.substring(start, end);
  }
}
