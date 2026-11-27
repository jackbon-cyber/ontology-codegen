package com.example.border.ontology.dryrun;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.NotFoundException;
import com.example.border.ontology.action.ValidationException;
import com.example.border.ontology.action.expression.RuleEvaluator;
import com.example.border.ontology.action.value.ValueResolver;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.AuthorizationDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.CreateEffect;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.LinkEffect;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.PendingActionDef;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.RequiredApprovalDef;
import com.example.border.ontology.model.RuleDef;
import com.example.border.ontology.model.UpdateEffect;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.runtime.InterpretedActionExecutor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 试运行器 —— 「如果现在执行这个动作，会发生什么」的预演器。
 *
 * <h2>它与执行的区别</h2>
 *
 * <p>执行会改数据、写审计、发事件。预演<b>一件都不做</b>：
 * 副作用只在内存里算一遍值，不落到对象上；治理设施一个都不调。
 *
 * <p><b>为什么这是必须的，而不是「nice to have」</b>：
 * 智能体在「提议」与「执行」之间必须有一步「给我看后果」。
 * 对不可逆动作（R3）尤其如此 —— 人在审批时需要看到
 * 「这条指令的状态会从 ACTIVE 变成 SUSPENDED，会写入审计，会发布 x 事件」，
 * 否则审批就是盲批。
 *
 * <h2>为什么复用执行器的求值件</h2>
 *
 * <p>预演与执行<b>必须得出同一个结论</b>。若预演走一套自己的求值逻辑，
 * 两者一旦分叉，「预演说能做、执行却失败」就成为常态 ——
 * 那比没有预演更糟：它会让智能体学会不信任预演。
 *
 * <p>所以本类<b>复用</b> {@link ValueResolver}、{@link RuleEvaluator}
 * 与 {@link InterpretedActionExecutor.ObjectAccessor#snapshot}，
 * 只把「写」换成「算」。判据来源与执行器逐条对应：
 *
 * <table border="1">
 *   <caption>预演与执行的对应关系</caption>
 *   <tr><th>关卡</th><th>执行器</th><th>预演器</th></tr>
 *   <tr><td>参数校验</td><td>{@code validateRequest}</td><td>同样规则，但收集而非抛出</td></tr>
 *   <tr><td>目标加载</td><td>{@code objects.load}</td><td>同样加载，但失败不抛</td></tr>
 *   <tr><td>规则校验</td><td>{@code validateRules}</td><td>逐条求值，收集失败项</td></tr>
 *   <tr><td>权限校验</td><td>{@code checkAuthorization}</td><td>同样判据</td></tr>
 *   <tr><td>R3 闸门</td><td>{@code checkRiskGate}</td><td>标记「需审批」而非拒绝</td></tr>
 *   <tr><td>副作用</td><td>{@code applyEffects}（写）</td><td>算值不改对象</td></tr>
 *   <tr><td>分支路由</td><td>{@code routeBranch}</td><td>同样路由，同样产出</td></tr>
 * </table>
 *
 * <h2>为什么失败不抛异常</h2>
 *
 * <p>预演的<b>目的就是回答「为什么不行」</b>。抛异常只给得出一个错误码，
 * 给不出「差什么」。所以这里把所有失败收敛成 {@link DryRunFinding} 列表，
 * 由调用方决定怎么呈现。
 */
public final class DryRunExecutor {

  private final ActionTypeDef definition;
  private final InterpretedActionExecutor.ObjectAccessor objects;
  private final ValueResolver valueResolver;
  private final RuleEvaluator ruleEvaluator;
  private final Map<String, LinkTypeDef> linkTypes;
  private final Map<String, ObjectTypeDef> objectTypes;

  public DryRunExecutor(
      ActionTypeDef definition,
      InterpretedActionExecutor.ObjectAccessor objects,
      ValueResolver valueResolver,
      RuleEvaluator ruleEvaluator,
      Map<String, LinkTypeDef> linkTypes,
      Map<String, ObjectTypeDef> objectTypes) {
    this.definition = definition;
    this.objects = objects;
    this.valueResolver = valueResolver;
    this.ruleEvaluator = ruleEvaluator;
    this.linkTypes = linkTypes == null ? Map.of() : linkTypes;
    this.objectTypes = objectTypes == null ? Map.of() : objectTypes;
  }

  /**
   * 预演一个动作。
   *
   * @param request 动作请求（入参 + 幂等键）
   * @param context 执行上下文（调用者身份、角色、时间）
   * @return 试运行报告
   */
  public DryRunReport dryRun(ActionRequest request, ActionContext context) {
    List<DryRunFinding> findings = new ArrayList<>();

    // 补齐本体声明的默认值参数 —— 与执行器同口径。
    Map<String, Object> params = withDefaults(request.params());

    // 关卡 1：参数校验。
    findings.addAll(checkParameters(params));

    // 关卡 2：目标加载 —— 加载失败不中断预演，后续关卡标记为「未评估」。
    Object target = null;
    Map<String, Object> snapshot = Map.of();
    boolean targetLoaded = false;
    if (isCreateOnlyAction()) {
      findings.add(
          DryRunFinding.passed(
              DryRunFinding.STAGE_TARGET, "创建型动作无既有目标，无需加载"));
      targetLoaded = true;
    } else {
      try {
        target = objects.load(definition.target(), definition.targetKey(), params);
        snapshot = objects.snapshot(target);
        targetLoaded = true;
        findings.add(
            DryRunFinding.passed(
                DryRunFinding.STAGE_TARGET,
                "目标对象已加载: " + definition.target() + "[" + definition.targetKey() + "]"));
      } catch (NotFoundException e) {
        findings.add(
            DryRunFinding.failed(
                DryRunFinding.STAGE_TARGET, "NOT_FOUND", e.getMessage()));
      } catch (ValidationException e) {
        findings.add(
            DryRunFinding.failed(
                DryRunFinding.STAGE_TARGET, "INVALID_ARGUMENT", e.getMessage()));
      }
    }

    // 关卡 3：业务规则 —— 逐条求值，能过几条算几条。
    if (targetLoaded) {
      findings.addAll(checkRules(params, context, snapshot));
    }

    // 关卡 4：角色授权。
    findings.add(checkAuthorization(context));

    // 关卡 5：R3 风险闸门 —— 这里<b>不</b>视为「不能执行」，
    // 而是标记「需要走审批通道」。理由：预演要回答的是
    // 「我现在直接执行会被拦吗」以及「要执行得走哪条路」。
    findings.add(checkRiskGate());

    // 关卡 6：幂等键。
    findings.add(checkIdempotencyKey(request));

    // 副作用预演 —— 即使前面有失败也要算：智能体常问
    // 「我知道现在过不了，但这次提交会把状态改成什么」。
    Map<String, Object> updated = new LinkedHashMap<>(snapshot);
    List<DryRunReport.PropertyUpdatePreview> propertyUpdates = new ArrayList<>();
    List<DryRunReport.ObjectCreationPreview> objectCreations = new ArrayList<>();
    List<DryRunReport.LinkCreationPreview> linkCreations = new ArrayList<>();

    if (targetLoaded) {
      try {
        previewEffects(
            params, context, snapshot, updated, propertyUpdates, objectCreations, linkCreations);
        findings.add(
            DryRunFinding.passed(
                DryRunFinding.STAGE_EFFECT,
                "副作用已预演：属性更新 "
                    + propertyUpdates.size()
                    + " 项，新建对象 "
                    + objectCreations.size()
                    + " 个，建立关系 "
                    + linkCreations.size()
                    + " 条"));
      } catch (ValidationException e) {
        findings.add(
            DryRunFinding.failed(
                DryRunFinding.STAGE_EFFECT, "INVALID_ARGUMENT", e.getMessage()));
      }
    }

    // 分支预演。
    DryRunReport.BranchPreview branch = previewBranch(params, context, updated);
    if (branch != null) {
      if (branch.matched()) {
        findings.add(
            DryRunFinding.passed(
                DryRunFinding.STAGE_BRANCH,
                "分支命中: 判据 "
                    + branch.field()
                    + "="
                    + branch.value()
                    + "，待办 "
                    + branch.pendingActions().size()
                    + " 项，审批 "
                    + branch.requiredApprovals().size()
                    + " 项，事件 "
                    + branch.events().size()
                    + " 条"));
      } else {
        findings.add(
            DryRunFinding.failed(
                DryRunFinding.STAGE_BRANCH,
                "BRANCH_UNMATCHED",
                "分支未命中: 判据 "
                    + branch.field()
                    + " 的取值 "
                    + branch.value()
                    + " 不匹配任何已声明分支"));
      }
    }

    boolean executable =
        findings.stream().allMatch(DryRunFinding::passed)
            && !requiresApproval(findings);

    return new DryRunReport(
        definition.id(),
        executable,
        findings,
        params,
        snapshot,
        propertyUpdates,
        objectCreations,
        linkCreations,
        branch);
  }

  // ------------------------------------------------------------------
  // 关卡
  // ------------------------------------------------------------------

  /** 关卡 1：参数校验 —— 与执行器 {@code validateRequest} 同判据。 */
  private List<DryRunFinding> checkParameters(Map<String, Object> params) {
    List<DryRunFinding> findings = new ArrayList<>();
    if (!definition.hasRequest()) {
      findings.add(DryRunFinding.passed(DryRunFinding.STAGE_PARAMETER, "该动作未声明入参"));
      return findings;
    }
    List<String> problems = new ArrayList<>();
    for (PropertyDef spec : definition.request().properties()) {
      Object value = params.get(spec.name());
      if (value == null) {
        if (spec.required()) {
          problems.add("缺少必填参数: " + spec.name());
        }
        continue;
      }
      if (spec.collection()) {
        if (value instanceof java.util.Collection<?> collection) {
          for (Object item : collection) {
            if (!spec.enumValues().isEmpty()
                && !spec.enumValues().contains(String.valueOf(item))) {
              problems.add(
                  "参数 " + spec.name() + " 取值非法：" + item + "，允许取值为 " + spec.enumValues());
            }
          }
        } else if (!typeMatches(spec.type(), value)) {
          problems.add(
              "参数 " + spec.name() + " 类型非法：期望 " + spec.type() + "，实际为 "
                  + value.getClass().getSimpleName());
        }
        continue;
      }
      if (!typeMatches(spec.type(), value)) {
        problems.add(
            "参数 " + spec.name() + " 类型非法：期望 " + spec.type() + "，实际为 "
                + value.getClass().getSimpleName());
      } else if (!spec.enumValues().isEmpty()
          && !spec.enumValues().contains(String.valueOf(value))) {
        problems.add(
            "参数 " + spec.name() + " 取值非法：" + value + "，允许取值为 " + spec.enumValues());
      }
    }
    if (problems.isEmpty()) {
      findings.add(
          DryRunFinding.passed(
              DryRunFinding.STAGE_PARAMETER, "参数校验通过（" + params.size() + " 项）"));
    } else {
      findings.add(
          DryRunFinding.failed(
              DryRunFinding.STAGE_PARAMETER, "INVALID_ARGUMENT", String.join("；", problems)));
    }
    return findings;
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

  /** 关卡 3：业务规则 —— 与执行器 {@code validateRules} 同判据，但逐条收集。 */
  private List<DryRunFinding> checkRules(
      Map<String, Object> params, ActionContext context, Map<String, Object> snapshot) {
    List<DryRunFinding> findings = new ArrayList<>();
    List<RuleDef> rules = definition.validation();
    if (rules.isEmpty()) {
      findings.add(DryRunFinding.passed(DryRunFinding.STAGE_RULE, "该动作未声明业务规则"));
      return findings;
    }
    ActionContext ruleContext =
        new ActionContext(context.userId(), context.role(), context.now(), snapshot, params);
    int passed = 0;
    for (RuleDef rule : rules) {
      try {
        if (ruleEvaluator.evaluate(rule.expr(), ruleContext)) {
          passed++;
        } else {
          findings.add(
              DryRunFinding.failed(
                  DryRunFinding.STAGE_RULE,
                  "PRECONDITION_FAILED",
                  "业务规则未通过: "
                      + rule.expr()
                      + (rule.message() == null ? "" : "（" + rule.message() + "）")));
        }
      } catch (RuntimeException e) {
        findings.add(
            DryRunFinding.failed(
                DryRunFinding.STAGE_RULE,
                "PRECONDITION_FAILED",
                "业务规则求值异常: " + rule.expr() + " → " + e.getMessage()));
      }
    }
    if (passed == rules.size()) {
      findings.add(
          DryRunFinding.passed(DryRunFinding.STAGE_RULE, "业务规则全部通过（" + passed + " 条）"));
    }
    return findings;
  }

  /** 关卡 4：角色授权 —— 与执行器 {@code checkAuthorization} 同判据。 */
  private DryRunFinding checkAuthorization(ActionContext context) {
    if (!definition.hasAuthorization()) {
      return DryRunFinding.passed(
          DryRunFinding.STAGE_AUTHORIZATION, "该动作未声明角色约束");
    }
    AuthorizationDef authorization = definition.authorization();
    String role = context.role();
    if (role == null || role.isBlank()) {
      return DryRunFinding.failed(
          DryRunFinding.STAGE_AUTHORIZATION,
          "PERMISSION_DENIED",
          "调用方未提供角色标识，无权执行动作 " + definition.id());
    }
    if (authorization.deny().contains(role)) {
      return DryRunFinding.failed(
          DryRunFinding.STAGE_AUTHORIZATION,
          "PERMISSION_DENIED",
          "角色 " + role + " 被显式拒绝执行动作 " + definition.id());
    }
    if (!authorization.allow().contains(role)) {
      return DryRunFinding.failed(
          DryRunFinding.STAGE_AUTHORIZATION,
          "PERMISSION_DENIED",
          "角色 " + role + " 无权执行动作 " + definition.id()
              + "，允许的角色为 " + authorization.allow());
    }
    return DryRunFinding.passed(
        DryRunFinding.STAGE_AUTHORIZATION, "角色 " + role + " 有权执行该动作");
  }

  /**
   * 关卡 5：R3 风险闸门。
   *
   * <p><b>语义与执行器不同，且必须不同</b>：执行器在这里直接拒绝（直调 R3 必被拦），
   * 预演器在这里标记「需要审批」。
   *
   * <p>为什么不是「标记为失败」：预演要回答的是「我现在执行会被拦吗」，
   * 答案确实是「会」，但同时要告诉智能体「走提案+审批通道就能做」。
   * 把它标成普通失败，智能体只会得出「这个动作我做不了」，
   * 而实际上它<b>能做</b>，只是要走人。
   */
  private DryRunFinding checkRiskGate() {
    if (!"R3".equals(definition.riskLevel())) {
      return DryRunFinding.passed(
          DryRunFinding.STAGE_RISK_GATE, "风险等级 " + definition.riskLevel() + "，无需人工审批");
    }
    return DryRunFinding.failed(
        DryRunFinding.STAGE_RISK_GATE,
        "RISK_REQUIRES_APPROVAL",
        "风险等级为 R3，直调一律拒绝（错误码 RISK_REQUIRES_APPROVAL），"
            + "请通过提案与人工批准通道执行");
  }

  /** 关卡 6：幂等键 —— 与执行器 {@code requiresIdempotencyKey} 同判据。 */
  private DryRunFinding checkIdempotencyKey(ActionRequest request) {
    boolean required = definition.hasEffects() || "R3".equals(definition.riskLevel());
    String key = request.idempotencyKey();
    if (key == null || key.isBlank()) {
      if (required) {
        return DryRunFinding.failed(
            DryRunFinding.STAGE_IDEMPOTENCY,
            "INVALID_ARGUMENT",
            "写操作缺少幂等键（请求头 Idempotency-Key），动作 " + definition.id());
      }
      return DryRunFinding.passed(DryRunFinding.STAGE_IDEMPOTENCY, "该动作不要求幂等键");
    }
    return DryRunFinding.passed(DryRunFinding.STAGE_IDEMPOTENCY, "幂等键已提供");
  }

  // ------------------------------------------------------------------
  // 副作用预演
  // ------------------------------------------------------------------

  /**
   * 预演副作用 —— <b>只算值，不改对象</b>。
   *
   * <p>与执行器的 {@code applyEffects} 结构逐段对应，
   * 唯一区别是：执行器调 {@code objects.setProperty} 与 {@code objects.save}，
   * 预演器把算出来的值放进 {@code updated} 与预览列表。
   */
  private void previewEffects(
      Map<String, Object> params,
      ActionContext context,
      Map<String, Object> snapshot,
      Map<String, Object> updated,
      List<DryRunReport.PropertyUpdatePreview> propertyUpdates,
      List<DryRunReport.ObjectCreationPreview> objectCreations,
      List<DryRunReport.LinkCreationPreview> linkCreations) {
    if (!definition.hasEffects()) {
      return;
    }
    ActionContext scope =
        new ActionContext(context.userId(), context.role(), context.now(), snapshot, params);

    UpdateEffect update = definition.effects().update();
    if (update != null) {
      for (Map.Entry<String, ValueExpr> entry : update.set().entrySet()) {
        Object raw = valueResolver.resolve(entry.getValue(), scope, params);
        Object value = objects.convert(update.object(), entry.getKey(), raw);
        // 只记预览，不写对象。
        propertyUpdates.add(
            new DryRunReport.PropertyUpdatePreview(
                update.object(), entry.getKey(), snapshot.get(entry.getKey()), value));
        updated.put(entry.getKey(), value);
      }
    }

    if (definition.effects().create() != null) {
      for (CreateEffect create : definition.effects().create()) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        for (Map.Entry<String, ValueExpr> entry : create.set().entrySet()) {
          Object raw = valueResolver.resolve(entry.getValue(), scope, params);
          attributes.put(
              entry.getKey(), objects.convert(create.object(), entry.getKey(), raw));
        }
        objectCreations.add(new DryRunReport.ObjectCreationPreview(create.object(), attributes));
        previewLinks(create.links(), create.object(), scope, params, linkCreations);
      }
    }

    previewLinks(
        definition.effects().links(), definition.target(), scope, params, linkCreations);
  }

  /** 预演关系副作用 —— 求出目标定位键值，但<b>不建立关联</b>。 */
  private void previewLinks(
      List<LinkEffect> links,
      String sourceObjectType,
      ActionContext scope,
      Map<String, Object> params,
      List<DryRunReport.LinkCreationPreview> linkCreations) {
    if (links == null || links.isEmpty()) {
      return;
    }
    for (LinkEffect link : links) {
      Object rawTarget = valueResolver.resolve(link.target(), scope, params);
      String targetKeyValue = String.valueOf(rawTarget);
      LinkTypeDef linkType = linkTypes.get(link.link());
      if (linkType == null) {
        throw new ValidationException("关系类型不存在: " + link.link(), link.link());
      }
      linkCreations.add(
          new DryRunReport.LinkCreationPreview(
              link.link(), sourceObjectType, linkType.target(), targetKeyValue));
    }
  }

  // ------------------------------------------------------------------
  // 分支预演
  // ------------------------------------------------------------------

  /** 分支预演 —— 与执行器 {@code routeBranch} 同判据。 */
  private DryRunReport.BranchPreview previewBranch(
      Map<String, Object> params, ActionContext context, Map<String, Object> updated) {
    if (!definition.hasOutcome()) {
      return null;
    }
    Object value = resolveOutcomeField(params, context, updated);
    for (OutcomeBranch branch : definition.outcome().outcomes()) {
      if (matches(branch.when(), value)) {
        return new DryRunReport.BranchPreview(
            definition.outcome().field(),
            value,
            true,
            pendingActionIds(branch.pendingActions()),
            approvalIds(branch.requiredApproval()),
            previewEvents(branch.events(), params, context, updated));
      }
    }
    return new DryRunReport.BranchPreview(
        definition.outcome().field(), value, false, List.of(), List.of(), List.of());
  }

  private List<String> pendingActionIds(List<PendingActionDef> pendingActions) {
    List<String> ids = new ArrayList<>();
    for (PendingActionDef pending : pendingActions) {
      ids.add(pending.action());
    }
    return ids;
  }

  private List<String> approvalIds(List<RequiredApprovalDef> approvals) {
    List<String> ids = new ArrayList<>();
    for (RequiredApprovalDef approval : approvals) {
      ids.add(approval.action());
    }
    return ids;
  }

  private List<DryRunReport.EventPreview> previewEvents(
      List<EventDef> events, Map<String, Object> params, ActionContext context, Map<String, Object> updated) {
    List<DryRunReport.EventPreview> previews = new ArrayList<>();
    ActionContext scope =
        new ActionContext(context.userId(), context.role(), context.now(), updated, params);
    for (EventDef spec : events) {
      Map<String, Object> payload = new LinkedHashMap<>();
      for (Map.Entry<String, ValueExpr> entry : spec.payload().entrySet()) {
        payload.put(entry.getKey(), valueResolver.resolve(entry.getValue(), scope, params));
      }
      previews.add(new DryRunReport.EventPreview(spec.type(), payload));
    }
    return previews;
  }

  private Object resolveOutcomeField(
      Map<String, Object> params, ActionContext context, Map<String, Object> updated) {
    String field = definition.outcome().field();
    if (field.startsWith("request.")) {
      return drill(params, field.substring("request.".length()));
    }
    if (field.startsWith("target.")) {
      return drill(updated, field.substring("target.".length()));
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
      case "exists" -> Boolean.TRUE.equals(when.value()) ? value != null : value == null;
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

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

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

  /**
   * 是否是「创建型」动作 —— 判据与执行器完全一致。
   *
   * <p>两处分家会让同一个动作在两条路径下行为分叉：预演说「需要目标对象」，
   * 执行时却跳过目标加载。
   */
  private boolean isCreateOnlyAction() {
    if (definition.targetKey() != null && !definition.targetKey().isBlank()) {
      return false;
    }
    return definition.hasEffects()
        && definition.effects().create() != null
        && !definition.effects().create().isEmpty();
  }

  /**
   * 该动作是否需要走审批通道。
   *
   * <p><b>判据与执行器一致</b>：R3 或显式声明 {@code requireApproval}。
   * 与 {@code SemanticCatalog.Action.requiresApproval()} 同口径 ——
   * 三处若不一致，智能体在「查目录」与「试运行」处会得到不同答案。
   */
  private boolean requiresApproval(List<DryRunFinding> findings) {
    boolean riskGate =
        findings.stream()
            .anyMatch(
                finding ->
                    DryRunFinding.STAGE_RISK_GATE.equals(finding.stage()) && !finding.passed());
    boolean declared =
        definition.hasAuthorization() && definition.authorization().requireApproval();
    return riskGate || declared;
  }

  /** 便捷构造 —— 用默认的值求值器与规则求值器。 */
  public static DryRunExecutor of(
      ActionTypeDef definition, InterpretedActionExecutor.ObjectAccessor objects) {
    return new DryRunExecutor(
        definition,
        objects,
        ValueResolver.of(Map.of()),
        RuleEvaluator.create(),
        Map.of(),
        Map.of());
  }
}
