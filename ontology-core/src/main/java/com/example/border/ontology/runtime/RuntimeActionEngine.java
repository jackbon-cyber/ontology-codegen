package com.example.border.ontology.runtime;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.action.AuthorizationException;
import com.example.border.ontology.action.IdempotencyException;
import com.example.border.ontology.action.ValidationException;
import com.example.border.ontology.action.expression.RuleEvaluator;
import com.example.border.ontology.action.value.ValueResolver;
import com.example.border.ontology.dryrun.DryRunExecutor;
import com.example.border.ontology.dryrun.DryRunReport;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.PendingActionDef;
import com.example.border.ontology.model.RequiredApprovalDef;
import com.example.border.ontology.model.ValueExpr;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运行时动作引擎 —— 把本体的动作声明解释成可执行的行为。
 *
 * <p><b>它是什么</b>：一个<b>不需要重新部署</b>就能执行本体声明的引擎。
 * 本体 YAML 在启动时（或热加载时）读进内存，动作声明作为<b>数据</b>被解释执行，
 * 而不是被编译成 Java 代码。
 *
 * <p><b>它替代了什么</b>：生成物里每个动作一份的执行器 + 事务段 + 副作用应用器 +
 * 分支路由器（合计约 9300 行、归一化后两两差异不到 7%）。
 *
 * <p><b>它不替代什么</b>：实体、DTO、仓储、Mapper、Controller、迁移脚本
 * —— 那些是<b>结构</b>，与本体的字段一一对应，编译期生成是对的。
 * 本引擎只接管<b>行为</b>。
 *
 * <p><b>契约顺序不变</b>：参数 → 目标 → 规则 → 权限 → R3 闸门 → 幂等 → 事务。
 * 错误码不变：INVALID_ARGUMENT / NOT_FOUND / PRECONDITION_FAILED /
 * PERMISSION_DENIED / RISK_REQUIRES_APPROVAL / IDEMPOTENCY_MISMATCH。
 */
public final class RuntimeActionEngine {

  /** 治理设施 —— 与生成物里的同名服务对接。 */
  public interface Governance {
    /** 幂等认领：同键同体返回首次结果，同键异体抛异常，首次执行返回 null。 */
    ActionResult checkIdempotency(ActionRequest request);

    /** 幂等认领 —— 与副作用同事务，必须发生在副作用之前。 */
    void claimIdempotency(ActionRequest request);

    /** 幂等结果回填。 */
    void completeIdempotency(ActionRequest request, ActionResult result);

    /** 写待办，返回待办 id。 */
    String createPendingAction(
        String sourceAction,
        String targetObjectType,
        String targetKey,
        PendingActionDef spec,
        Map<String, Object> params);

    /** 写审批单，返回审批单 id。 */
    String createApproval(
        String action,
        Map<String, Object> params,
        String requestedBy,
        String sourceAction,
        String targetObjectType,
        String targetKey);

    /** 写审计（含执行前值与执行后值）。 */
    void recordAudit(
        String actionId,
        String targetObjectType,
        String targetKey,
        String operator,
        String approvedBy,
        List<String> logFields,
        Map<String, Object> before,
        Map<String, Object> after);

    /** 发布事件（事务提交后才真正发布）。 */
    List<String> publishEvents(List<Map<String, Object>> events);
  }

  private final Map<String, ActionTypeDef> actions;
  private final InterpretedActionExecutor.ObjectAccessor objects;
  private final Governance governance;
  private final ValueResolver valueResolver;
  private final RuleEvaluator ruleEvaluator;
  private final InterpretedActionExecutor.TransactionRunner transactionRunner;
  private final Map<String, com.example.border.ontology.model.LinkTypeDef> linkTypes;
  private final Map<String, com.example.border.ontology.model.ObjectTypeDef> objectTypes;

  public RuntimeActionEngine(
      Map<String, ActionTypeDef> actions,
      InterpretedActionExecutor.ObjectAccessor objects,
      Governance governance,
      ValueResolver valueResolver,
      RuleEvaluator ruleEvaluator) {
    this(
        actions,
        objects,
        governance,
        valueResolver,
        ruleEvaluator,
        InterpretedActionExecutor.NO_TRANSACTION);
  }

  public RuntimeActionEngine(
      Map<String, ActionTypeDef> actions,
      InterpretedActionExecutor.ObjectAccessor objects,
      Governance governance,
      ValueResolver valueResolver,
      RuleEvaluator ruleEvaluator,
      InterpretedActionExecutor.TransactionRunner transactionRunner) {
    this(
        actions,
        objects,
        governance,
        valueResolver,
        ruleEvaluator,
        transactionRunner,
        Map.of(),
        Map.of());
  }

  public RuntimeActionEngine(
      Map<String, ActionTypeDef> actions,
      InterpretedActionExecutor.ObjectAccessor objects,
      Governance governance,
      ValueResolver valueResolver,
      RuleEvaluator ruleEvaluator,
      InterpretedActionExecutor.TransactionRunner transactionRunner,
      Map<String, com.example.border.ontology.model.LinkTypeDef> linkTypes,
      Map<String, com.example.border.ontology.model.ObjectTypeDef> objectTypes) {
    this.actions = Map.copyOf(actions);
    this.objects = objects;
    this.governance = governance;
    this.valueResolver = valueResolver;
    this.ruleEvaluator = ruleEvaluator;
    this.transactionRunner = transactionRunner;
    this.linkTypes = Map.copyOf(linkTypes);
    this.objectTypes = Map.copyOf(objectTypes);
  }

  /**
   * 从本体目录加载引擎。
   *
   * @param ontologyDir 本体根目录
   * @param objects 对象访问层
   * @param governance 治理设施
   * @return 引擎
   */
  public static RuntimeActionEngine load(
      Path ontologyDir,
      InterpretedActionExecutor.ObjectAccessor objects,
      Governance governance,
      ValueResolver valueResolver,
      RuleEvaluator ruleEvaluator) {
    var ontology = new OntologyLoader().load(ontologyDir);
    return new RuntimeActionEngine(
        ontology.actionTypes(), objects, governance, valueResolver, ruleEvaluator);
  }

  /** 引擎认识的动作 id。 */
  public List<String> actionIds() {
    return List.copyOf(actions.keySet());
  }

  /** 某个动作是否存在。 */
  public boolean contains(String actionId) {
    return actions.containsKey(actionId);
  }

  /** 执行一个动作（直调）。 */
  public ActionResult execute(ActionRequest request, ActionContext context) {
    return executor(request.actionId()).execute(request, context);
  }

  /**
   * 试运行一个动作 —— 预演后果，不改任何状态。
   *
   * <p><b>与 {@code execute} 的区别</b>：执行会改数据、写审计、发事件；
   * 试运行只在内存里算出「会怎样」，一个副作用都不落。
   *
   * <p><b>为什么要走同一个解释器</b>：预演与执行必须得出同一个结论。
   * 若预演走一套独立的求值逻辑，两者一旦分叉，
   * 「预演说能做、执行却失败」就成了常态 —— 那比没有预演更糟，
   * 因为它会让智能体学会不信任预演。
   *
   * @param request 动作请求
   * @param context 执行上下文
   * @return 试运行报告
   */
  public DryRunReport dryRun(ActionRequest request, ActionContext context) {
    ActionTypeDef definition = actions.get(request.actionId());
    if (definition == null) {
      throw new ValidationException("动作不存在: " + request.actionId(), request.actionId());
    }
    return new DryRunExecutor(
            definition, objects, valueResolver, ruleEvaluator, linkTypes, objectTypes)
        .dryRun(request, context);
  }

  /** 执行一个已批准的动作。 */
  public ActionResult executeApproved(
      ActionRequest request, ActionContext context, String approvedBy) {
    return executor(request.actionId()).executeApproved(request, context, approvedBy);
  }

  private InterpretedActionExecutor executor(String actionId) {
    ActionTypeDef definition = actions.get(actionId);
    if (definition == null) {
      throw new ValidationException("动作不存在: " + actionId, actionId);
    }
    return new InterpretedActionExecutor(
            definition, objects, valueResolver, ruleEvaluator, linkTypes, objectTypes)
        .withIdempotencyGate(governance::checkIdempotency)
        .withTransactionRunner(transactionRunner)
        .withGovernance(governanceSink());
  }

  private InterpretedActionExecutor.GovernanceSink governanceSink() {
    return new InterpretedActionExecutor.GovernanceSink() {
      @Override
      public void claimIdempotency(ActionRequest request) {
        governance.claimIdempotency(request);
      }

      @Override
      public void completeIdempotency(ActionRequest request, ActionResult result) {
        governance.completeIdempotency(request, result);
      }

      @Override
      public String createPendingAction(
          String sourceAction,
          String targetObjectType,
          String targetKey,
          PendingActionDef spec,
          Map<String, Object> params) {
        return governance.createPendingAction(
            sourceAction, targetObjectType, targetKey, spec, params);
      }

      @Override
      public String createApproval(
          String action,
          Map<String, Object> params,
          String requestedBy,
          String sourceAction,
          String targetObjectType,
          String targetKey) {
        return governance.createApproval(
            action, params, requestedBy, sourceAction, targetObjectType, targetKey);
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
        governance.recordAudit(
            actionId, targetObjectType, targetKey, operator, approvedBy, logFields, before, after);
      }

      @Override
      public List<String> publishEvents(List<Map<String, Object>> events) {
        return governance.publishEvents(events);
      }
    };
  }

  /** 事件类型常量 —— 与生成物里的 {@code ActionEventPublisher.TYPE} 一致。 */
  public static final String EVENT_TYPE = "type";

  /** 事件载荷常量。 */
  public static final String EVENT_PAYLOAD = "payload";

  /** 便捷构造：事件的 Map 形态。 */
  public static Map<String, Object> event(EventDef spec, Map<String, Object> payload) {
    Map<String, Object> event = new LinkedHashMap<>();
    event.put(EVENT_TYPE, spec.type());
    event.put(EVENT_PAYLOAD, payload);
    return event;
  }

  /** 便捷构造：分支未命中异常。 */
  public static ValidationException branchUnmatched(String actionId, String field, Object value) {
    return new ValidationException(
        "动作 "
            + actionId
            + " 的分支未命中：判据 "
            + field
            + " 的取值 "
            + value
            + " 不匹配任何已声明分支（错误码 BRANCH_UNMATCHED）",
        field);
  }

  /** 便捷构造：R3 闸门拒绝。 */
  public static AuthorizationException riskRequiresApproval(String actionId) {
    return AuthorizationException.riskRequiresApproval(
        "动作 "
            + actionId
            + " 的风险等级为 R3，直调一律拒绝（错误码 RISK_REQUIRES_APPROVAL），"
            + "请通过提案与人工批准通道执行");
  }

  /** 便捷构造：幂等冲突。 */
  public static IdempotencyException idempotencyMismatch(String key) {
    return new IdempotencyException(
        "幂等键 " + key + " 已用于不同的请求体（错误码 IDEMPOTENCY_MISMATCH）", key);
  }
}
