package com.example.border.ontology.runtime;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.action.AuthorizationException;
import com.example.border.ontology.action.IdempotencyException;
import com.example.border.ontology.action.NotFoundException;
import com.example.border.ontology.action.PreconditionException;
import com.example.border.ontology.action.ValidationException;
import com.example.border.ontology.action.expression.RuleEvaluator;
import com.example.border.ontology.action.value.ValueResolver;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.AuthorizationDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.PendingActionDef;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.RequiredApprovalDef;
import com.example.border.ontology.model.RuleDef;
import com.example.border.ontology.model.UpdateEffect;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 运行时动作解释器 —— 可行性验证用的最小实现。
 *
 * <p><b>它要证明的事</b>：一个动作的完整契约（参数校验 → 目标加载 → 规则校验 →
 * 权限校验 → R3 闸门 → 幂等 → 事务段）能否<b>完全由本体声明驱动</b>，
 * 而不为每个动作生成一份 Java 代码。
 *
 * <p><b>它复用了哪些现成件</b>（这是可行性成立的关键）：
 * <ul>
 *   <li>{@code OntologyLoader} —— 已有，把 yaml 读成 {@link ActionTypeDef} 等模型；
 *   <li>{@code ValueResolver} —— 已有，求值五种值表达式来源；
 *   <li>{@code RuleEvaluator} —— 已有，求值受限表达式；
 *   <li>{@code ActionExecutor} / {@code ActionRequest} / ... —— 已有，契约接口不变。
 * </ul>
 *
 * <p><b>它还缺什么</b>（这正是可行性的真正成本）：目标对象的加载与持久化。
 * 生成物里那是 {@code DisposalTaskRepository.findByTaskCode(...)} 这种
 * <b>按类型编译出来的</b>调用 —— 解释器要能在运行时按 {@code target} 找到对应的
 * 实体与仓储。这就是本类里 {@link ObjectAccessor} 的职责。
 *
 * <p><b>事务边界</b>：本类<b>不带</b> {@code @Transactional} —— 事务由调用方
 * （未来的运行时引擎）统一声明，回滚语义只有一处，与生成物保持一致。
 */
public final class InterpretedActionExecutor {

  private final ActionTypeDef definition;
  private final ObjectAccessor objects;
  private final ValueResolver valueResolver;
  private final RuleEvaluator ruleEvaluator;

  /**
   * 本体的对象类型与关系类型。
   *
   * <p><b>为什么需要</b>：关系副作用要知道「关联目标的对象类型」与
   * 「用哪个身份键定位它」—— 这两个信息在<b>本体的其他文件</b>里，
   * 不在动作声明里。解释器只看动作声明就找不到它们。
   *
   * <p>没有它们时，声明了 {@code links} 的动作会明确报错，
   * 而不是「悄悄不建立关联」—— 后者会让人以为关联已经建立。
   */
  private final Map<String, LinkTypeDef> linkTypes;
  private final Map<String, ObjectTypeDef> objectTypes;

  public InterpretedActionExecutor(
      ActionTypeDef definition,
      ObjectAccessor objects,
      ValueResolver valueResolver,
      RuleEvaluator ruleEvaluator) {
    this(definition, objects, valueResolver, ruleEvaluator, Map.of(), Map.of());
  }

  public InterpretedActionExecutor(
      ActionTypeDef definition,
      ObjectAccessor objects,
      ValueResolver valueResolver,
      RuleEvaluator ruleEvaluator,
      Map<String, LinkTypeDef> linkTypes,
      Map<String, ObjectTypeDef> objectTypes) {
    this.definition = definition;
    this.objects = objects;
    this.valueResolver = valueResolver;
    this.ruleEvaluator = ruleEvaluator;
    this.linkTypes = linkTypes;
    this.objectTypes = objectTypes;
  }

  /** 动作 id。 */
  public String actionId() {
    return definition.id();
  }

  /** 直调入口。 */
  public ActionResult execute(ActionRequest request, ActionContext context) {
    return executeInternal(request, context, null);
  }

  /** 审批通过后的入口 —— 与直调复用同一套契约步骤。 */
  public ActionResult executeApproved(
      ActionRequest request, ActionContext context, String approvedBy) {
    return executeInternal(request, context, approvedBy);
  }

  private ActionResult executeInternal(
      ActionRequest request, ActionContext context, String approvedBy) {
    // 补齐本体声明的默认值参数 —— 调用方未传的参数按本体 default 补上。
    request =
        new ActionRequest(
            request.actionId(), withDefaults(request.params()), request.idempotencyKey());

    validateRequest(request);
    // 第 2 道：目标加载 —— 创建型动作不加载目标（产出对象尚不存在）。
    // 这是个**运行时**判断，不是编译期判断 —— 生成物里它是生成器按
    // 「targetKey 是否声明」在生成期固化下来的，解释器必须自己做同样的判断。
    Object target = null;
    Map<String, Object> snapshot = Map.of();
    if (isCreateOnlyAction()) {
      target = null;
      snapshot = Map.of();
    } else {
      target = objects.load(definition.target(), definition.targetKey(), request.params());
      snapshot = objects.snapshot(target);
    }
    validateRules(request, context, snapshot);
    checkAuthorization(context);
    if (approvedBy == null) {
      checkRiskGate();
    }
    ActionResult replay = checkIdempotency(request);
    if (replay != null) {
      return replay;
    }
    return executeTransaction(request, context, target, snapshot, approvedBy);
  }

  // ------------------------------------------------------------------
  // 第 1 道：参数校验
  // ------------------------------------------------------------------

  private void validateRequest(ActionRequest request) {
    if (!definition.hasRequest()) {
      return;
    }
    for (PropertyDef spec : definition.request().properties()) {
      Object value = request.params().get(spec.name());
      if (value == null) {
        if (spec.required()) {
          throw new ValidationException(
              "缺少必填参数: " + spec.name() + "（动作 " + definition.id() + "）", spec.name());
        }
        continue;
      }
      if (spec.collection()) {
        if (value instanceof java.util.Collection<?> collection) {
          for (Object item : collection) {
            if (!spec.enumValues().isEmpty()
                && !spec.enumValues().contains(String.valueOf(item))) {
              throw new ValidationException(
                  "参数 " + spec.name() + " 取值非法：" + item + "，允许取值为 "
                      + spec.enumValues(), spec.name());
            }
          }
        } else if (!typeMatches(spec.type(), value)) {
          throw new ValidationException(
              "参数 " + spec.name() + " 类型非法：期望 " + spec.type() + "，实际为 "
                  + value.getClass().getSimpleName(), spec.name());
        }
        continue;
      }
      if (!typeMatches(spec.type(), value)) {
        throw new ValidationException(
            "参数 " + spec.name() + " 类型非法：期望 " + spec.type() + "，实际为 "
                + value.getClass().getSimpleName(), spec.name());
      }
      if (!spec.enumValues().isEmpty() && !spec.enumValues().contains(String.valueOf(value))) {
        throw new ValidationException(
            "参数 " + spec.name() + " 取值非法：" + value + "，允许取值为 "
                + spec.enumValues(), spec.name());
      }
    }
  }

  private static boolean typeMatches(String type, Object value) {
    return switch (type) {
      case "string" -> value instanceof String;
      case "integer" -> value instanceof Number;
      case "boolean" -> value instanceof Boolean;
      case "datetime" -> value instanceof java.time.LocalDateTime;
      case "decimal" -> value instanceof java.math.BigDecimal || value instanceof Double;
      default -> true;
    };
  }

  private Map<String, Object> withDefaults(Map<String, Object> params) {
    if (!definition.hasRequest()) {
      return params;
    }
    Map<String, Object> result = new LinkedHashMap<>(params);
    for (PropertyDef spec : definition.request().properties()) {
      if (!result.containsKey(spec.name())) {
        result.put(spec.name(), spec.defaultValue());
      }
    }
    return result;
  }

  // ------------------------------------------------------------------
  // 第 3 道：规则校验
  // ------------------------------------------------------------------

  private void validateRules(
      ActionRequest request, ActionContext context, Map<String, Object> target) {
    List<RuleDef> rules = definition.validation();
    if (rules.isEmpty()) {
      return;
    }
    ActionContext ruleContext =
        new ActionContext(
            context.userId(), context.role(), context.now(), target, request.params());
    for (RuleDef rule : rules) {
      if (!ruleEvaluator.evaluate(rule.expr(), ruleContext)) {
        throw new PreconditionException(
            "业务规则未通过: "
                + rule.expr()
                + (rule.message() == null ? "" : "（" + rule.message() + "）"),
            rule.expr());
      }
    }
  }

  // ------------------------------------------------------------------
  // 第 4 道：权限校验 + R3 闸门
  // ------------------------------------------------------------------

  private void checkAuthorization(ActionContext context) {
    if (!definition.hasAuthorization()) {
      return;
    }
    AuthorizationDef authorization = definition.authorization();
    String role = context.role();
    if (role == null || role.isBlank()) {
      throw new AuthorizationException("调用方未提供角色标识，无权执行动作 " + definition.id());
    }
    if (authorization.deny().contains(role)) {
      throw new AuthorizationException(
          "角色 " + role + " 被显式拒绝执行动作 " + definition.id());
    }
    if (!authorization.allow().contains(role)) {
      throw new AuthorizationException("角色 " + role + " 无权执行动作 " + definition.id());
    }
  }

  private void checkRiskGate() {
    if (!"R3".equals(definition.riskLevel())) {
      return;
    }
    // 必须用 riskRequiresApproval 工厂 —— 它把错误码设成 RISK_REQUIRES_APPROVAL。
    // 直接 new AuthorizationException 会得到 PERMISSION_DENIED，
    // 两者在 HTTP 层都是 403，但错误码不同 —— 客户端据此区分
    // 「没权限」与「该走审批通道」，混了就等于告诉用户去申请错的东西。
    throw AuthorizationException.riskRequiresApproval(
        "动作 "
            + definition.id()
            + " 的风险等级为 R3，直调一律拒绝（错误码 RISK_REQUIRES_APPROVAL），"
            + "请通过提案与人工批准通道执行");
  }

  // ------------------------------------------------------------------
  // 第 5 道：幂等 —— 由调用方注入的检查点负责
  // ------------------------------------------------------------------

  /** 幂等检查钩子 —— 缺这个能力，解释器就缺一整块治理语义。 */
  public interface IdempotencyGate {
    /** 同键同体返回首次结果；同键异体抛异常；首次执行返回 null。 */
    ActionResult check(ActionRequest request);
  }

  private IdempotencyGate idempotencyGate = request -> null;

  public InterpretedActionExecutor withIdempotencyGate(IdempotencyGate gate) {
    this.idempotencyGate = gate;
    return this;
  }

  /**
   * 本动作是否要求幂等键。
   *
   * <p><b>判据必须与生成器完全一致</b>：声明了 effects 的动作（写操作）
   * 与 R3 动作都要求幂等键 —— 缺键返回 {@code INVALID_ARGUMENT}（400）。
   *
   * <p>生成器里的同名判断在 {@code ActionExecutorTemplate.requiresIdempotencyKey}，
   * 判据是 {@code hasEffects() || "R3".equals(riskLevel)}。
   * 两边不一致的后果是「同一个动作在两条路径下对缺键的处理不同」——
   * 直调被拒但审批通道放行，或反之。那是治理模型上的漏洞，不是实现细节。
   */
  public boolean requiresIdempotencyKey() {
    return definition.hasEffects() || "R3".equals(definition.riskLevel());
  }

  private ActionResult checkIdempotency(ActionRequest request) {
    String key = request.idempotencyKey();
    if (key == null || key.isBlank()) {
      if (requiresIdempotencyKey()) {
        throw new ValidationException(
            "写操作缺少幂等键（请求头 Idempotency-Key），动作 " + definition.id(),
            "Idempotency-Key");
      }
      return null;
    }
    return idempotencyGate.check(request);
  }

  // ------------------------------------------------------------------
  // 事务段
  // ------------------------------------------------------------------

  /** 事务段的协作方 —— 治理写入、审计与事件发布的接口。 */
  public interface GovernanceSink {
    /**
     * 幂等认领 —— 必须在副作用<b>之前</b>，且与副作用同事务。
     *
     * <p>认领记录与副作用要么一起提交、要么一起回滚：
     * 这样「副作用只发生一次」才成立 —— 若认领写在副作用之后，
     * 失败重试就会让副作用发生两次、第二次被拒绝。
     */
    void claimIdempotency(ActionRequest request);

    /** 幂等结果回填 —— 同键同体的重放据此返回首次的结果。 */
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

    /** 写审计。 */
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

  private GovernanceSink governance =
      new GovernanceSink() {
        @Override
        public void claimIdempotency(ActionRequest request) {}

        @Override
        public void completeIdempotency(ActionRequest request, ActionResult result) {}

        @Override
        public String createPendingAction(
            String sourceAction,
            String targetObjectType,
            String targetKey,
            PendingActionDef spec,
            Map<String, Object> params) {
          return null;
        }

        @Override
        public String createApproval(
            String action,
            Map<String, Object> params,
            String requestedBy,
            String sourceAction,
            String targetObjectType,
            String targetKey) {
          return null;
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
            Map<String, Object> after) {}

        @Override
        public List<String> publishEvents(List<Map<String, Object>> events) {
          return List.of();
        }
      };

  public InterpretedActionExecutor withGovernance(GovernanceSink sink) {
    this.governance = sink;
    return this;
  }

  /**
   * 事务边界 —— 把「幂等认领 → 副作用 → 分支 → 待办/审批 → 审计 → 事件回填」
   * 这整段圈进一个事务。
   *
   * <p><b>为什么要有这个抽象</b>：生成物里事务边界在
   * {@code <Action>Transaction.execute()} 的 {@code @Transactional} 注解上 ——
   * 那是 Spring 的代理机制在起作用。解释器是普通对象，没有代理，
   * 所以事务边界必须由调用方以「怎么执行」的形式注入。
   *
   * <p><b>契约层不该依赖 Spring</b>：{@code ontology-core} 只依赖 SnakeYAML。
   * 所以这里定义接口，由应用层用 {@code TransactionTemplate} 实现。
   */
  public interface TransactionRunner {
    /** 在一个事务里执行并返回结果。 */
    <T> T inTransaction(java.util.function.Supplier<T> action);
  }

  /** 默认实现 —— 不开事务（单测与纯逻辑校验用）。 */
  public static final TransactionRunner NO_TRANSACTION = new TransactionRunner() {
    @Override
    public <T> T inTransaction(java.util.function.Supplier<T> action) {
      return action.get();
    }
  };

  private TransactionRunner transactionRunner = NO_TRANSACTION;

  public InterpretedActionExecutor withTransactionRunner(TransactionRunner runner) {
    this.transactionRunner = runner;
    return this;
  }

  private ActionResult executeTransaction(
      ActionRequest request,
      ActionContext context,
      Object target,
      Map<String, Object> snapshot,
      String approvedBy) {
    // 事务边界 —— 幂等认领、副作用、分支、待办与审批单、审计、事件回填
    // 要么一起提交、要么一起回滚。
    return transactionRunner.inTransaction(
        () -> runTransaction(request, context, target, snapshot, approvedBy));
  }

  private ActionResult runTransaction(
      ActionRequest request,
      ActionContext context,
      Object target,
      Map<String, Object> snapshot,
      String approvedBy) {
    // 步骤 0：幂等认领 —— 必须在副作用之前，且与副作用同事务。
    governance.claimIdempotency(request);

    // 步骤 1：副作用 —— update / create / links 同事务完成。
    Map<String, Object> updated = applyEffects(request, context, target, snapshot);
    ActionContext updatedContext =
        new ActionContext(
            context.userId(), context.role(), context.now(), updated, request.params());

    // 步骤 2：分支路由。
    OutcomeBranch branch = routeBranch(request, updatedContext);

    // 步骤 3：待办写入。
    List<String> pendingActions = new ArrayList<>();
    for (PendingActionDef spec : branch.pendingActions()) {
      pendingActions.add(
          governance.createPendingAction(
              definition.id(),
              definition.target(),
              targetKeyValue(snapshot),
              spec,
              resolveParams(spec.params(), request, updatedContext)));
    }

    // 步骤 4：审批单写入。
    List<String> approvals = new ArrayList<>();
    for (RequiredApprovalDef spec : branch.requiredApproval()) {
      approvals.add(
          governance.createApproval(
              spec.action(),
              resolveParams(spec.params(), request, updatedContext),
              context.userId(),
              definition.id(),
              definition.target(),
              targetKeyValue(snapshot)));
    }

    // 步骤 5：审计留痕。
    Map<String, Object> auditBefore = auditValues(snapshot, request.params());
    Map<String, Object> auditAfter = auditValues(updated, request.params());
    governance.recordAudit(
        definition.id(),
        definition.target(),
        targetKeyValue(snapshot),
        context.userId(),
        approvedBy,
        definition.auditLogFields(),
        auditBefore,
        auditAfter);

    // 步骤 6：事件发布。
    List<Map<String, Object>> events = resolveEvents(branch, request, updatedContext);
    List<String> emitted = governance.publishEvents(events);

    ActionResult result = new ActionResult(updated, emitted, pendingActions, approvals);

    // 步骤 7：幂等结果回填 —— 同键同体的重放据此返回首次的结果。
    governance.completeIdempotency(request, result);

    return result;
  }

  /**
   * 是否是「创建型」动作 —— 只创建对象、不操作既有对象。
   *
   * <p>判据与生成器一致：动作<b>没有声明</b> {@code targetKey}，
   * 且 {@code effects.create} 非空 —— 这类动作的产出对象在执行前并不存在，
   * 所以第 2 道「目标加载」跳过。
   *
   * <p><b>为什么这个判断很要紧</b>：它在生成物里是<b>编译期固化</b>的
   * （生成器看 yaml 时决定的），在解释器里必须<b>运行时判断</b>。
   * 两边判断依据必须完全一致，否则同一个动作在两条路径下行为会分叉 ——
   * 那是最难查的一类 bug。
   */
  private boolean isCreateOnlyAction() {
    if (definition.targetKey() != null && !definition.targetKey().isBlank()) {
      return false;
    }
    return definition.hasEffects()
        && definition.effects().create() != null
        && !definition.effects().create().isEmpty();
  }

  private Map<String, Object> applyEffects(
      ActionRequest request,
      ActionContext context,
      Object target,
      Map<String, Object> snapshot) {
    Map<String, Object> updated = new LinkedHashMap<>(snapshot);
    if (!definition.hasEffects()) {
      return updated;
    }
    ActionContext scope =
        new ActionContext(
            context.userId(), context.role(), context.now(), snapshot, request.params());

    UpdateEffect update = definition.effects().update();
    if (update != null && target != null) {
      for (Map.Entry<String, ValueExpr> entry : update.set().entrySet()) {
        Object raw = valueResolver.resolve(entry.getValue(), scope, request.params());
        Object value = objects.convert(update.object(), entry.getKey(), raw);
        objects.setProperty(target, entry.getKey(), value);
        updated.put(entry.getKey(), value);
      }
    }
    // 创建型副作用：按声明构造新对象。
    if (definition.effects().create() != null) {
      for (com.example.border.ontology.model.CreateEffect create :
          definition.effects().create()) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        for (Map.Entry<String, ValueExpr> entry : create.set().entrySet()) {
          Object raw = valueResolver.resolve(entry.getValue(), scope, request.params());
          attributes.put(
              entry.getKey(), objects.convert(create.object(), entry.getKey(), raw));
        }
        Object created = objects.create(create.object(), attributes);
        // 先建关系再建对象 —— 关系要指到已保存的对象上。
        applyLinks(created, request, scope, create.links());
        // <b>新建对象的属性不并入目标快照</b> —— 与生成物一致。
        // 生成物的 {@code applyCreates} 只写库，不回填快照；
        // 而 create 型动作的目标快照本来就是空的（产出对象执行前不存在）。
        // 若这里并进去，执行结果里会多出一堆字段 —— 那是解释器独有的行为，
        // 会让「同一体两条路径结果相同」这条契约不成立。
        objects.save(created);
      }
    }
    // 目标对象上的关系副作用。
    if (target != null) {
      applyLinks(target, request, scope, definition.effects().links());
      objects.save(target);
    }
    return updated;
  }

  /**
   * 应用关系副作用。
   *
   * <p><b>顺序与生成物一致</b>：先按关系基数找到关联目标，再建立关联。
   * 关联目标不存在时抛 {@link NotFoundException} —— 与生成物同样的错误语义。
   */
  private void applyLinks(
      Object source,
      ActionRequest request,
      ActionContext scope,
      List<com.example.border.ontology.model.LinkEffect> links) {
    if (links == null || links.isEmpty()) {
      return;
    }
    for (com.example.border.ontology.model.LinkEffect link : links) {
      Object rawTarget = valueResolver.resolve(link.target(), scope, request.params());
      String targetKeyValue = String.valueOf(rawTarget);
      LinkTypeDef linkType = linkTypes == null ? null : linkTypes.get(link.link());
      if (linkType == null) {
        throw new ValidationException("关系类型不存在: " + link.link(), link.link());
      }
      objects.link(
          source,
          link.link(),
          linkType.target(),
          targetKeyValue,
          linkType.cardinality(),
          identityKeyOf(linkType));
    }
  }

  /**
   * 关系目标用于定位的属性名。
   *
   * <p>取目标对象类型的<b>第一个身份键</b> —— 与生成物
   * {@code EffectsApplierTemplate.identityKeyOf} 的口径一致。
   * 本体的关系声明里没有单独的身份键字段，定位键来自目标对象类型。
   */
  private String identityKeyOf(LinkTypeDef linkType) {
    if (objectTypes == null || objectTypes.isEmpty()) {
      throw new ValidationException(
          "关系 " + linkType.id() + " 的目标对象类型未绑定，无法定位关联对象", linkType.id());
    }
    ObjectTypeDef targetType = objectTypes.get(linkType.target());
    if (targetType == null) {
      throw new ValidationException(
          "关系 " + linkType.id() + " 的目标对象类型不存在: " + linkType.target(), linkType.id());
    }
    if (targetType.identityKeys().isEmpty()) {
      // 与生成物一致：没有身份键就退回主键。
      return "id";
    }
    return targetType.identityKeys().get(0);
  }

  private OutcomeBranch routeBranch(ActionRequest request, ActionContext context) {
    if (!definition.hasOutcome()) {
      return new OutcomeBranch(null, List.of(), List.of(), List.of());
    }
    Object value = resolveOutcomeField(request, context);
    for (OutcomeBranch branch : definition.outcome().outcomes()) {
      if (matches(branch.when(), value)) {
        return branch;
      }
    }
    throw new ValidationException(
        "动作 "
            + definition.id()
            + " 的分支未命中：判据 "
            + definition.outcome().field()
            + " 的取值 "
            + value
            + " 不匹配任何已声明分支（错误码 BRANCH_UNMATCHED）");
  }

  private Object resolveOutcomeField(ActionRequest request, ActionContext context) {
    String field = definition.outcome().field();
    if (field.startsWith("request.")) {
      return drill(request.params(), field.substring("request.".length()));
    }
    if (field.startsWith("target.")) {
      return drill(context.target(), field.substring("target.".length()));
    }
    if (field.startsWith("context.")) {
      String key = field.substring("context.".length());
      return switch (key) {
        case "userId" -> context.userId();
        case "role" -> context.role();
        case "now" -> context.now();
        default ->
            throw new ValidationException(
                "无法解析上下文路径: " + key + "，允许的字段为 userId / role / now", key);
      };
    }
    throw new ValidationException(
        "分支判据路径非法: " + field + "，允许的前缀为 request. / target. / context.", field);
  }

  private Object drill(Map<String, Object> scope, String path) {
    Object current = scope;
    for (String segment : path.split("\\.")) {
      if (!(current instanceof Map<?, ?> map)) {
        return null;
      }
      current = map.get(segment);
    }
    return current;
  }

  private boolean matches(ConditionDef when, Object value) {
    if (when == null) {
      return true;
    }
    return switch (when.operator()) {
      case "equals" -> sameValue(value, when.value());
      case "notEquals" -> !sameValue(value, when.value());
      case "in" -> containsValue(when.value(), value);
      case "exists" ->
          Boolean.TRUE.equals(when.value()) ? value != null : value == null;
      default ->
          throw new ValidationException(
              "分支条件操作符非法: "
                  + when.operator()
                  + "，允许值为 equals / notEquals / in / exists",
              when.operator());
    };
  }

  private boolean sameValue(Object left, Object right) {
    if (left == null || right == null) {
      return left == null && right == null;
    }
    if (left instanceof Number a && right instanceof Number b) {
      return a.doubleValue() == b.doubleValue();
    }
    return Objects.equals(String.valueOf(left), String.valueOf(right));
  }

  private boolean containsValue(Object candidates, Object value) {
    if (candidates instanceof List<?> items) {
      for (Object item : items) {
        if (sameValue(item, value)) {
          return true;
        }
      }
      return false;
    }
    return sameValue(candidates, value);
  }

  private List<Map<String, Object>> resolveEvents(
      OutcomeBranch branch, ActionRequest request, ActionContext context) {
    List<Map<String, Object>> events = new ArrayList<>();
    for (EventDef spec : branch.events()) {
      Map<String, Object> payload = new LinkedHashMap<>();
      for (Map.Entry<String, ValueExpr> entry : spec.payload().entrySet()) {
        payload.put(
            entry.getKey(),
            valueResolver.resolve(entry.getValue(), context, request.params()));
      }
      Map<String, Object> event = new LinkedHashMap<>();
      event.put("type", spec.type());
      event.put("payload", payload);
      events.add(event);
    }
    return events;
  }

  private Map<String, Object> resolveParams(
      Map<String, ValueExpr> params, ActionRequest request, ActionContext context) {
    Map<String, Object> resolved = new LinkedHashMap<>();
    for (Map.Entry<String, ValueExpr> entry : params.entrySet()) {
      resolved.put(
          entry.getKey(),
          valueResolver.resolve(entry.getValue(), context, request.params()));
    }
    return resolved;
  }

  private Map<String, Object> auditValues(
      Map<String, Object> snapshot, Map<String, Object> requestParams) {
    Map<String, Object> values = new LinkedHashMap<>();
    for (String field : definition.auditLogFields()) {
      if (snapshot.containsKey(field)) {
        values.put(field, snapshot.get(field));
      } else {
        values.put(field, requestParams.get(field));
      }
    }
    return values;
  }

  private String targetKeyValue(Map<String, Object> snapshot) {
    // 创建型动作没有 targetKey —— 目标定位键无从谈起，取 null。
    // 少了这个判断，snapshot.get(null) 会抛 NPE：
    // Map.of() 生成的不可变 Map 对 null 键直接拒绝。
    String targetKey = definition.targetKey();
    if (targetKey == null || targetKey.isBlank()) {
      return null;
    }
    Object value = snapshot.get(targetKey);
    return value == null ? null : String.valueOf(value);
  }

  // ------------------------------------------------------------------
  // 目标对象访问 —— 解释器缺这块就跑不起来
  // ------------------------------------------------------------------

  /**
   * 目标对象的运行时访问契约。
   *
   * <p>这是可行性验证暴露出的<b>真正缺口</b>：生成物里目标加载与属性读写
   * 是<b>按类型编译出来的</b>（{@code DisposalTaskRepository.findByTaskCode}、
   * {@code entity.setStatus}）。解释器要在运行时按 {@code target} 找到对应实现。
   *
   * <p>Palantir 的做法是数据存在通用对象存储里，属性读写是通用的；
   * 本项目的数据在 JPA 专用表里，所以这一层需要一个「按对象类型分派」的注册表。
   */
  public interface ObjectAccessor {
    /** 按目标类型与定位键加载目标对象；不存在时抛 {@link NotFoundException}。 */
    Object load(String objectType, String targetKey, Map<String, Object> params);

    /** 取目标对象的当前属性快照。 */
    Map<String, Object> snapshot(Object target);

    /** 写目标对象的属性（值已按声明类型转换）。 */
    void setProperty(Object target, String property, Object value);

    /** 把求值结果转换为目标属性的声明类型。 */
    Object convert(String objectType, String property, Object raw);

    /** 保存目标对象。 */
    void save(Object target);

    /**
     * 构造一个待创建的新对象。
     *
     * <p>创建型动作（无 {@code targetKey}，只声明 {@code effects.create}）走这里 ——
     * 产出对象在执行前不存在，所以不能 {@code load}，只能 {@code create}。
     */
    Object create(String objectType, Map<String, Object> attributes);

    /**
     * 建立一条关系关联。
     *
     * <p><b>为什么关系要走单独的口子</b>：关系不是普通属性 ——
     * 单关联是「源对象的某个字段指向目标对象」，多对多是「写中间表」。
     * 两种形态的持久化方式完全不同，塞进 {@code setProperty} 会把
     * 「设一个外键」和「写一张关联表」混成一件事。
     *
     * @param source 已存在的源对象
     * @param linkTypeId 关系类型 id
     * @param targetObjectType 关联目标的对象类型
     * @param targetKeyValue 关联目标的定位键值
     * @param cardinality 关系基数（{@code one_to_one} / {@code one_to_many} / {@code many_to_many}）
     * @param identityKey 关联目标用于定位的属性名
     */
    void link(
        Object source,
        String linkTypeId,
        String targetObjectType,
        String targetKeyValue,
        String cardinality,
        String identityKey);
  }

  /** 占位实现 —— 供不涉及对象读写的场景使用。 */
  public static ObjectAccessor noObjects() {
    return new ObjectAccessor() {
      @Override
      public Object load(
          String objectType, String targetKey, Map<String, Object> params) {
        throw new NotFoundException("未接入对象访问层: " + objectType);
      }

      @Override
      public Map<String, Object> snapshot(Object target) {
        return Map.of();
      }

      @Override
      public void setProperty(Object target, String property, Object value) {}

      @Override
      public Object convert(String objectType, String property, Object raw) {
        return raw;
      }

      @Override
      public void save(Object target) {}

      @Override
      public Object create(String objectType, Map<String, Object> attributes) {
        return new LinkedHashMap<>(attributes);
      }

      @Override
      public void link(
          Object source,
          String linkTypeId,
          String targetObjectType,
          String targetKeyValue,
          String cardinality,
          String identityKey) {}
    };
  }

  /** 便捷构造 —— 用默认的值求值器与规则求值器。 */
  public static InterpretedActionExecutor of(ActionTypeDef definition, ObjectAccessor objects) {
    return new InterpretedActionExecutor(
        definition, objects, ValueResolver.of(Map.of()), RuleEvaluator.create());
  }
}
