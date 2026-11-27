package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.PendingActionDef;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.RequestDef;
import com.example.border.ontology.model.RequiredApprovalDef;
import com.example.border.ontology.model.RuleDef;
import com.example.border.ontology.model.UpdateEffect;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Action 执行入口模板。
 *
 * <p>每个 Action Type 产出两个类：
 *
 * <ul>
 *   <li>{@code <Action>Executor} —— 执行入口（实现契约层的 {@code ActionExecutor}）。
 *       持有本动作的<b>声明投影</b>（入参约束、规则、允许角色、分支、副作用声明），
 *       并按固定顺序执行<b>前四道校验</b>：参数 → 目标 → 规则 → 权限，
 *       随后是 <b>R3 闸门</b>与<b>幂等检查</b>，最后才把事务段交出去。
 *   <li>{@code <Action>Transaction} —— 事务段（{@code @Transactional}）。
 *       副作用、分支路由、待办 / 审批单写入、审计与事件发布都在这一段内。
 * </ul>
 *
 * <p><b>为什么分成两个类</b>：四道校验必须发生在<b>事务开始之前</b>。
 * 若把校验与事务写在同一个类的同一个方法里，「校验失败无副作用」就只是文档承诺；
 * 拆成「入口类 → 事务类」后，入口类里<b>根本没有事务边界</b>，
 * 校验失败时连事务都没开，副作用与事件在物理上无从发生。
 *
 * <p><b>R3 闸门</b>：闸门在权限校验<b>之后</b>执行，且<b>无条件</b>拒绝 ——
 * 它不判断调用方是否持有审批权，因为 R3 动作只允许经提案—审批通道执行，
 * 直调一律拒绝。
 *
 * <p><b>三个执行入口</b>（8c 引入）：{@code execute}（直调）、{@code executeApproved}
 * （审批通过后执行）、{@code executeInternal}（两者共用的实现）。
 * 「审批通过后复用全部契约步骤」不是靠复制一份逻辑做到的，而是
 * <b>两条路径调用同一个 {@code executeInternal}</b> —— 两套逻辑必然漂移。
 */
public final class ActionExecutorTemplate {

  private ActionExecutorTemplate() {}

  /** 动作风险等级：R3。 */
  public static final String RISK_LEVEL_R3 = "R3";

  // ------------------------------------------------------------------
  // 执行入口
  // ------------------------------------------------------------------

  /** 渲染执行入口源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ActionTypeDef action) {
    ObjectTypeDef target = ctx.ontology().objectTypes().get(action.target());
    String entityName = SpringGenerator.entityClassName(action.target());
    String repositoryName = entityName.replace("Entity", "Repository");
    String executorName = executorClassName(action.id());
    String transactionName = transactionClassName(action.id());
    String targetKey = targetKeyOf(action, target);

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionContext");
    imports.add("com.example.border.ontology.action.ActionExecutor");
    imports.add("com.example.border.ontology.action.ActionRequest");
    imports.add("com.example.border.ontology.action.ActionResult");
    imports.add("com.example.border.ontology.action.AuthorizationException");
    imports.add("com.example.border.ontology.action.IdempotencyException");
    imports.add("com.example.border.ontology.action.NotFoundException");
    imports.add("com.example.border.ontology.action.PreconditionException");
    imports.add("com.example.border.ontology.action.ValidationException");
    imports.add("com.example.border.ontology.action.expression.RuleEvaluator");
    // 值表达式字面量（new ValueExpr(ValueSource.…)）在声明投影里被使用 ——
    // 少了这两个 import，生成物编译不过。
    imports.add("com.example.border.ontology.model.ValueExpr");
    imports.add("com.example.border.ontology.model.ValueSource");
    imports.add(SpringGenerator.BASE_PACKAGE + ".entity." + entityName);
    imports.add(SpringGenerator.BASE_PACKAGE + ".repository." + repositoryName);
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.springframework.stereotype.Component");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * ")
        .append(displayName(action))
        .append("（")
        .append(action.id())
        .append("）的执行入口。\n");
    body.append(" *\n");
    body.append(" * <p>执行顺序固定为：参数校验 → 目标加载 → 规则校验 → 权限校验 → R3 闸门 → 幂等检查 → 事务段。\n");
    body.append(" * 前四道校验全部发生在事务开始之前 —— 任一失败即无副作用、无事件。\n");
    body.append(" *\n");
    body.append(" * <p><b>直调</b>走 {@code execute}，<b>审批通过后</b>走 {@code executeApproved}，\n");
    body.append(" * 两者调用<b>同一个 {@code executeInternal}</b> —— 审批通道因此复用全部契约步骤，\n");
    body.append(" * 不会出现「两套逻辑漂移」。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(executorName)
        .append(" implements ActionExecutor, ApprovedActionExecutor {\n\n");

    body.append("  /** 动作 id。 */\n");
    body.append("  public static final String ACTION_ID = \"").append(action.id()).append("\";\n\n");
    body.append("  /** 动作风险等级。 */\n");
    body.append("  public static final String RISK_LEVEL = \"")
        .append(action.riskLevel())
        .append("\";\n\n");
    body.append("  /** 目标对象类型。 */\n");
    body.append("  public static final String TARGET_TYPE = \"")
        .append(action.target())
        .append("\";\n\n");
    body.append("  /** 目标定位键（目标类型身份键之一）。 */\n");
    body.append("  public static final String TARGET_KEY = \"").append(targetKey).append("\";\n\n");
    body.append("  /**\n");
    body.append("   * 本动作是否要求幂等键。\n");
    body.append("   *\n");
    body.append("   * <p>写操作（声明了 effects 的动作）与 R3 动作都要求幂等键 ——\n");
    body.append("   * 缺键返回 {@code INVALID_ARGUMENT}（400）。\n");
    body.append("   */\n");
    body.append("  public static final boolean REQUIRES_IDEMPOTENCY_KEY = ")
        .append(requiresIdempotencyKey(action))
        .append(";\n\n");

    appendRoles(body, action);
    appendParameters(body, action);
    appendRules(body, action);
    appendBranches(body, action);
    appendUpdateSpec(body, action);

    body.append("  private final ").append(repositoryName).append(" targetRepository;\n\n");
    body.append("  private final ").append(transactionName).append(" transaction;\n\n");
    body.append("  private final IdempotencyService idempotencyService;\n\n");
    body.append("  private final RuleEvaluator ruleEvaluator = RuleEvaluator.create();\n\n");

    body.append("  public ").append(executorName).append("(\n");
    body.append("      ").append(repositoryName).append(" targetRepository, ").append(transactionName)
        .append(" transaction, IdempotencyService idempotencyService) {\n");
    body.append("    this.targetRepository = targetRepository;\n");
    body.append("    this.transaction = transaction;\n");
    body.append("    this.idempotencyService = idempotencyService;\n");
    body.append("  }\n\n");

    // ---- 执行流程 ----
    body.append("  @Override\n");
    body.append("  public ActionResult execute(ActionRequest request, ActionContext context) {\n");
    body.append("    return executeInternal(request, context, null);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 审批通过后的执行入口 —— <b>复用全部契约步骤</b>。\n");
    body.append("   *\n");
    body.append("   * <p>与直调的唯一差别是：不走 R3 闸门（R3 动作正是要经审批通道执行），\n");
    body.append("   * 并把<b>批准者</b>传给事务段 —— 批准者会另行落到审计的\n");
    body.append("   * {@code approved_by} 列，与执行者互不覆盖。\n");
    body.append("   *\n");
    body.append("   * @param request 执行请求\n");
    body.append("   * @param context 执行上下文\n");
    body.append("   * @param approvedBy 批准者标识；为空表示未经审批\n");
    body.append("   * @return 执行结果\n");
    body.append("   */\n");
    body.append("  @Override\n");
    body.append("  public ActionResult executeApproved(\n");
    body.append("      ActionRequest request, ActionContext context, String approvedBy) {\n");
    body.append("    return executeInternal(request, context, approvedBy);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 契约步骤的<b>唯一</b>实现 —— 直调与审批通过都走这里。\n");
    body.append("   *\n");
    body.append("   * <p>顺序固定：参数校验 → 目标加载 → 规则校验 → 权限校验 → R3 闸门 → 幂等检查 → 事务段。\n");
    body.append("   *\n");
    body.append("   * @param request 执行请求\n");
    body.append("   * @param context 执行上下文\n");
    body.append("   * @param approvedBy 批准者标识；为空表示未经审批（直调）\n");
    body.append("   * @return 执行结果\n");
    body.append("   */\n");
    body.append("  private ActionResult executeInternal(\n");
    body.append("      ActionRequest request, ActionContext context, String approvedBy) {\n");
    body.append("    // 补齐本体声明的默认值参数 —— 调用方未传的参数按本体 default 补上。\n");
    body.append("    // 不补的后果是 {from: request.xxx} 求值失败：本体写了默认值却拿不到。\n");
    body.append("    request =\n");
    body.append("        new ActionRequest(\n");
    body.append("            request.actionId(), withDefaults(request.params()), request.idempotencyKey());\n");
    body.append("    // 第 1 道校验：参数 —— 失败抛 ValidationException(INVALID_ARGUMENT)。\n");
    body.append("    validateRequest(request);\n");
    if (isCreatingAction(action)) {
      // 创建型动作不定位既有对象 —— 产出对象此刻还不存在，
      // 按身份键去查必然查不到，会让创建动作永远抛 NOT_FOUND。
      body.append("    // 第 2 道校验：创建型动作不加载目标（产出对象尚不存在）。\n");
      body.append("    Map<String, Object> target = Map.of();\n");
    } else {
      body.append("    // 第 2 道校验：目标加载 —— 未找到抛 NotFoundException(NOT_FOUND)。\n");
      body.append("    Map<String, Object> target = loadTarget(request);\n");
    }
    body.append("    // 第 3 道校验：业务规则 —— 未通过抛 PreconditionException(PRECONDITION_FAILED)。\n");
    body.append("    validateRules(request, context, target);\n");
    body.append("    // 第 4 道校验：权限 —— 无权抛 AuthorizationException(PERMISSION_DENIED)。\n");
    body.append("    checkAuthorization(context);\n");
    body.append("    // R3 闸门 —— 直调一律拒绝 AuthorizationException(RISK_REQUIRES_APPROVAL)。\n");
    body.append("    // 经审批通道执行时跳过闸门（approvedBy 非空）—— 审批权不是靠角色判断的，\n");
    body.append("    // 而是由提案—审批通道在调本方法之前校验过的。\n");
    body.append("    if (approvedBy == null) {\n");
    body.append("      checkRiskGate(context);\n");
    body.append("    }\n");
    body.append("    // 第 5 道：幂等检查 —— 同键同体返回首次结果，同键异体抛 IDEMPOTENCY_MISMATCH，\n");
    body.append("    // 缺键抛 INVALID_ARGUMENT。认领（写记录）在事务段里，且在副作用之前。\n");
    body.append("    ActionResult replay = checkIdempotency(request);\n");
    body.append("    if (replay != null) {\n");
    body.append("      return replay;\n");
    body.append("    }\n");
    body.append("    // 事务段 —— 幂等认领、副作用、分支、待办与审批单、审计、事件都在其内。\n");
    body.append("    return transaction.execute(request, context, target, approvedBy);\n");
    body.append("  }\n\n");

    appendParameterValidation(body);
    appendDefaults(body);
    appendTargetLoading(body, action, target, targetKey, entityName, repositoryName, ctx);
    appendRuleValidation(body);
    appendAuthorizationCheck(body);
    appendRiskGate(body, action);
    appendIdempotencyCheck(body);

    body.append("  /** 请求参数声明。 */\n");
    body.append("  public record ParameterSpec(\n");
    body.append("      String name,\n");
    body.append("      String type,\n");
    body.append("      boolean required,\n");
    body.append("      List<String> enumValues,\n");
    body.append("      boolean collection,\n");
    body.append("      Object defaultValue) {}\n\n");
    body.append("  /** 业务规则声明。 */\n");
    body.append("  public record RuleSpec(String expr, String message) {}\n\n");
    body.append("  /** 分支声明（判据 + 该分支声明的事件与后续动作）。 */\n");
    body.append("  public record BranchSpec(\n");
    body.append("      int index,\n");
    body.append("      String operator,\n");
    body.append("      Object value,\n");
    body.append("      List<String> events,\n");
    body.append("      List<").append(OutcomeSpecTemplate.FOLLOW_UP_SPEC)
        .append("> pendingActions,\n");
    body.append("      List<").append(OutcomeSpecTemplate.FOLLOW_UP_SPEC)
        .append("> requiredApprovals) {}\n\n");
    body.append("  /** effects.update.set 的声明投影。 */\n");
    body.append("  public record UpdateSpec(String property, String valueExpression) {}\n");

    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 声明投影
  // ------------------------------------------------------------------

  private static void appendRoles(StringBuilder body, ActionTypeDef action) {
    List<String> allow = new ArrayList<>();
    List<String> deny = new ArrayList<>();
    if (action.hasAuthorization()) {
      allow.addAll(action.authorization().allow());
      deny.addAll(action.authorization().deny());
    }
    body.append("  /** 允许执行本动作的角色。 */\n");
    body.append("  private static final List<String> ALLOWED_ROLES = ").append(stringList(allow))
        .append(";\n\n");
    body.append("  /** 显式拒绝执行本动作的角色。 */\n");
    body.append("  private static final List<String> DENIED_ROLES = ").append(stringList(deny))
        .append(";\n\n");
  }

  private static void appendParameters(StringBuilder body, ActionTypeDef action) {
    body.append("  /** 请求参数声明（required / type / enum / collection）。 */\n");
    body.append("  private static final List<ParameterSpec> PARAMETERS =\n");
    List<PropertyDef> properties = requestProperties(action);
    if (properties.isEmpty()) {
      body.append("      List.of();\n\n");
      return;
    }
    body.append("      List.of(\n");
    for (int i = 0; i < properties.size(); i++) {
      PropertyDef property = properties.get(i);
      body.append("          new ParameterSpec(\n");
      body.append("              \"").append(property.name()).append("\",\n");
      body.append("              \"").append(property.type()).append("\",\n");
      body.append("              ").append(property.required()).append(",\n");
      body.append("              ").append(stringList(property.enumValues())).append(",\n");
      body.append("              ").append(property.collection()).append(",\n");
      body.append("              ").append(defaultLiteral(property)).append(")");
      body.append(i == properties.size() - 1 ? ");\n\n" : ",\n");
    }
  }

  /**
   * 请求参数默认值的 Java 字面量。
   *
   * <p>本体声明了 {@code default} 的参数在调用方未传时必须补上默认值 ——
   * 否则 {@code {from: request.xxx}} 这类引用会因为路径不存在而求值失败，
   * 本体作者写了默认值却拿不到，等于默认值形同虚设。
   */
  private static String defaultLiteral(PropertyDef property) {
    Object value = property.defaultValue();
    if (value == null) {
      return "null";
    }
    if (value instanceof String text) {
      return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    return String.valueOf(value);
  }

  /**
   * 按本体声明的 {@code default} 补齐缺失的请求参数。
   *
   * <p>调用方没传的参数，若本体声明了默认值，则以默认值补齐。
   * 本体声明了默认值却不让它生效，等于让 {@code {from: request.xxx}} 永远求值失败。
   *
   * <p><b>同时把「声明了但没传」的参数显式置为 {@code null}</b> ——
   * 请求作用域必须覆盖<b>全部已声明参数</b>，否则 {@code {from: request.evidence_refs}}
   * 这类引用在调用方没传该参数时会因「路径不存在」而失败，
   * 而「可选项没传」本应是「取到 null」，不是「取值报错」。
   */
  private static void appendDefaults(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 补齐请求参数：默认值 + 声明了但没传的参数（置 null）。\n");
    body.append("   *\n");
    body.append("   * <p>只补「调用方没传且本体声明了 default」的参数 ——\n");
    body.append("   * 调用方显式传值永远优先于默认值。\n");
    body.append("   */\n");
    body.append("  private static Map<String, Object> withDefaults(Map<String, Object> params) {\n");
    body.append("    Map<String, Object> result = new LinkedHashMap<>(params);\n");
    body.append("    for (ParameterSpec spec : PARAMETERS) {\n");
    body.append("      if (!result.containsKey(spec.name())) {\n");
    body.append("        result.put(spec.name(), spec.defaultValue());\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("    return result;\n");
    body.append("  }\n\n");
  }

  private static void appendRules(StringBuilder body, ActionTypeDef action) {
    body.append("  /** 业务规则声明（受限表达式）。 */\n");
    body.append("  private static final List<RuleSpec> RULES =\n");
    List<RuleDef> rules = action.validation();
    if (rules.isEmpty()) {
      body.append("      List.of();\n\n");
      return;
    }
    body.append("      List.of(\n");
    for (int i = 0; i < rules.size(); i++) {
      RuleDef rule = rules.get(i);
      body.append("          new RuleSpec(\n");
      body.append("              \"").append(escape(rule.expr())).append("\",\n");
      body.append("              ")
          .append(rule.message() == null ? "null" : "\"" + escape(rule.message()) + "\"")
          .append(")");
      body.append(i == rules.size() - 1 ? ");\n\n" : ",\n");
    }
  }

  private static void appendBranches(StringBuilder body, ActionTypeDef action) {
    body.append("  /** 分支声明 —— 判据取自 outcome.field。 */\n");
    body.append("  private static final List<BranchSpec> BRANCHES =\n");
    if (!action.hasOutcome()) {
      body.append("      List.of();\n\n");
      return;
    }
    List<OutcomeBranch> branches = action.outcome().outcomes();
    if (branches.isEmpty()) {
      body.append("      List.of();\n\n");
      return;
    }
    body.append("      List.of(\n");
    for (int i = 0; i < branches.size(); i++) {
      OutcomeBranch branch = branches.get(i);
      ConditionDef when = branch.when();
      body.append("          // 分支 ").append(i + 1).append("：");
      if (when == null) {
        body.append("无条件（默认分支）\n");
        body.append("          new BranchSpec(\n");
        body.append("              ").append(i + 1).append(",\n");
        body.append("              null,\n");
        body.append("              null,\n");
      } else {
        body.append(when.operator()).append(" ").append(literal(when.value())).append("\n");
        body.append("          new BranchSpec(\n");
        body.append("              ").append(i + 1).append(",\n");
        body.append("              \"").append(when.operator()).append("\",\n");
        body.append("              ").append(literal(when.value())).append(",\n");
      }
      List<String> events = new ArrayList<>();
      for (EventDef event : branch.events()) {
        events.add(event.type());
      }
      body.append("              ").append(stringList(events)).append(",\n");
      body.append("              ").append(followUpSpecs(branch.pendingActions())).append(",\n");
      body.append("              ").append(followUpSpecs(branch.requiredApproval())).append(")");
      body.append(i == branches.size() - 1 ? ");\n\n" : ",\n");
    }
  }

  /** 待办 / 审批的声明投影（动作 id + 参数映射）。 */
  private static String followUpSpecs(List<? extends Object> defs) {
    if (defs == null || defs.isEmpty()) {
      return "List.of()";
    }
    List<String> parts = new ArrayList<>();
    for (Object def : defs) {
      if (def instanceof PendingActionDef pending) {
        parts.add(followUpSpec(pending.action(), pending.params()));
      } else if (def instanceof RequiredApprovalDef approval) {
        parts.add(followUpSpec(approval.action(), approval.params()));
      }
    }
    if (parts.isEmpty()) {
      return "List.of()";
    }
    return "List.of(" + String.join(", ", parts) + ")";
  }

  /** 单个待办 / 审批的声明字面量。 */
  private static String followUpSpec(String action, Map<String, ValueExpr> params) {
    return "new "
        + OutcomeSpecTemplate.FOLLOW_UP_SPEC
        + "(\""
        + escape(action)
        + "\", "
        + ActionLiterals.valueExprMap(params)
        + ")";
  }

  private static void appendUpdateSpec(StringBuilder body, ActionTypeDef action) {
    body.append("  /** effects.update.set 的声明投影 —— 副作用应用以此为准。 */\n");
    body.append("  private static final List<UpdateSpec> UPDATE_SPEC =\n");
    UpdateEffect update = updateEffect(action);
    if (update == null || update.set().isEmpty()) {
      body.append("      List.of();\n\n");
      return;
    }
    List<Map.Entry<String, ValueExpr>> entries = new ArrayList<>(update.set().entrySet());
    body.append("      List.of(\n");
    for (int i = 0; i < entries.size(); i++) {
      Map.Entry<String, ValueExpr> entry = entries.get(i);
      body.append("          new UpdateSpec(\"")
          .append(entry.getKey())
          .append("\", \"")
          .append(escape(valueExprText(entry.getValue())))
          .append("\")");
      body.append(i == entries.size() - 1 ? ");\n\n" : ",\n");
    }
  }

  // ------------------------------------------------------------------
  // 四道校验
  // ------------------------------------------------------------------

  private static void appendParameterValidation(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 第 1 道校验：按 request.properties 检查必填性、类型、枚举取值与集合形态。\n");
    body.append("   *\n");
    body.append("   * <p>失败抛 {@code ValidationException}（错误码 INVALID_ARGUMENT），\n");
    body.append("   * 消息必须点名出错的参数名。\n");
    body.append("   */\n");
    body.append("  private void validateRequest(ActionRequest request) {\n");
    body.append("    for (ParameterSpec spec : PARAMETERS) {\n");
    body.append("      Object value = request.params().get(spec.name());\n");
    body.append("      if (value == null) {\n");
    body.append("        if (spec.required()) {\n");
    body.append("          throw new ValidationException(\n");
    body.append("              \"缺少必填参数: \" + spec.name() + \"（动作 \" + ACTION_ID + \"）\", spec.name());\n");
    body.append("        }\n");
    body.append("        continue;\n");
    body.append("      }\n");
    body.append("      if (spec.collection()) {\n");
    body.append("        // 集合参数接受集合或单值 —— 单值视作单元素集合，\n");
    body.append("        // 调用方传 \"EV-001\" 与 [\"EV-001\"] 语义相同。\n");
    body.append("        if (value instanceof java.util.Collection<?> collection) {\n");
    body.append("          for (Object item : collection) {\n");
    body.append("            if (!spec.enumValues().isEmpty()\n");
    body.append("                && !spec.enumValues().contains(String.valueOf(item))) {\n");
    body.append("              throw new ValidationException(\n");
    body.append("                  \"参数 \" + spec.name() + \" 取值非法：\" + item + \"，允许取值为 \"\n");
    body.append("                      + spec.enumValues(), spec.name());\n");
    body.append("            }\n");
    body.append("          }\n");
    body.append("        } else if (!typeMatches(spec.type(), value)) {\n");
    body.append("          throw new ValidationException(\n");
    body.append("              \"参数 \" + spec.name() + \" 类型非法：期望 \" + spec.type() + \"，实际为 \"\n");
    body.append("                  + value.getClass().getSimpleName(), spec.name());\n");
    body.append("        }\n");
    body.append("        continue;\n");
    body.append("      }\n");
    body.append("      if (!typeMatches(spec.type(), value)) {\n");
    body.append("        throw new ValidationException(\n");
    body.append("            \"参数 \" + spec.name() + \" 类型非法：期望 \" + spec.type() + \"，实际为 \"\n");
    body.append("                + value.getClass().getSimpleName(), spec.name());\n");
    body.append("      }\n");
    body.append("      if (!spec.enumValues().isEmpty() && !spec.enumValues().contains(String.valueOf(value))) {\n");
    body.append("        throw new ValidationException(\n");
    body.append("            \"参数 \" + spec.name() + \" 取值非法：\" + value + \"，允许取值为 \"\n");
    body.append("                + spec.enumValues(), spec.name());\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("  }\n\n");
    body.append("  /** 参数类型是否匹配本体声明的类型。 */\n");
    body.append("  private static boolean typeMatches(String type, Object value) {\n");
    body.append("    return switch (type) {\n");
    body.append("      case \"string\" -> value instanceof String;\n");
    body.append("      case \"integer\" -> value instanceof Number;\n");
    body.append("      case \"boolean\" -> value instanceof Boolean;\n");
    body.append("      case \"datetime\" -> value instanceof java.time.LocalDateTime;\n");
    body.append("      case \"decimal\" -> value instanceof java.math.BigDecimal || value instanceof Double;\n");
    body.append("      default -> true;\n");
    body.append("    };\n");
    body.append("  }\n\n");
  }

  private static void appendTargetLoading(
      StringBuilder body,
      ActionTypeDef action,
      ObjectTypeDef target,
      String targetKey,
      String entityName,
      String repositoryName,
      GeneratorContext ctx) {
    if (isCreatingAction(action)) {
      // 创建型动作不生成目标加载方法 —— 它没有「当前目标对象」可加载。
      body.append("  /**\n");
      body.append("   * 创建型动作不加载目标 —— 产出对象在本次执行前并不存在。\n");
      body.append("   */\n\n");
      return;
    }
    String finder = "findBy" + SpringGenerator.capitalize(SpringGenerator.toCamelCase(targetKey));
    body.append("  /**\n");
    body.append("   * 第 2 道校验：按 target 与 targetKey 定位目标对象。\n");
    body.append("   *\n");
    body.append("   * <p>定位键取自本体声明的 {@code targetKey}，不使用命名约定推断；\n");
    body.append("   * 未找到抛 {@code NotFoundException}（错误码 NOT_FOUND）。\n");
    body.append("   */\n");
    body.append("  private Map<String, Object> loadTarget(ActionRequest request) {\n");
    body.append("    Object keyValue = request.params().get(TARGET_KEY);\n");
    body.append("    if (keyValue == null) {\n");
    body.append("      throw new ValidationException(\n");
    body.append("          \"缺少目标定位键 \" + TARGET_KEY + \"（动作 \" + ACTION_ID + \"）\", TARGET_KEY);\n");
    body.append("    }\n");
    body.append("    List<").append(entityName).append("> candidates =\n");
    body.append("        targetRepository.").append(finder).append("(")
        .append(keyConversion(target, targetKey)).append(");\n");
    body.append("    if (candidates.isEmpty()) {\n");
    body.append("      throw new NotFoundException(\n");
    body.append("          \"目标对象不存在: \"\n");
    body.append("              + TARGET_TYPE\n");
    body.append("              + \"[\"\n");
    body.append("              + TARGET_KEY\n");
    body.append("              + \"=\"\n");
    body.append("              + keyValue\n");
    body.append("              + \"]\");\n");
    body.append("    }\n");
    body.append("    return snapshot(candidates.get(0));\n");
    body.append("  }\n\n");

    body.append("  /** 目标对象的当前属性快照（供规则求值与副作用取值使用）。 */\n");
    body.append("  private Map<String, Object> snapshot(").append(entityName).append(" entity) {\n");
    body.append("    Map<String, Object> snapshot = new LinkedHashMap<>();\n");
    for (PropertyDef property : snapshotProperties(ctx, target)) {
      body.append("    snapshot.put(\"")
          .append(property.name())
          .append("\", entity.get")
          .append(SpringGenerator.capitalize(SpringGenerator.toCamelCase(property.name())))
          .append("());\n");
    }
    body.append("    return snapshot;\n");
    body.append("  }\n\n");
  }

  private static void appendRuleValidation(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 第 3 道校验：逐条求值 validation.rules。\n");
    body.append("   *\n");
    body.append("   * <p>任一条为 false 即抛 {@code PreconditionException}（错误码 PRECONDITION_FAILED），\n");
    body.append("   * 消息必须点名未通过的规则。\n");
    body.append("   */\n");
    body.append("  private void validateRules(\n");
    body.append("      ActionRequest request, ActionContext context, Map<String, Object> target) {\n");
    body.append("    if (RULES.isEmpty()) {\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    ActionContext ruleContext =\n");
    body.append("        new ActionContext(\n");
    body.append("            context.userId(), context.role(), context.now(), target, request.params());\n");
    body.append("    for (RuleSpec rule : RULES) {\n");
    body.append("      if (!ruleEvaluator.evaluate(rule.expr(), ruleContext)) {\n");
    body.append("        throw new PreconditionException(\n");
    body.append("            \"业务规则未通过: \"\n");
    body.append("                + rule.expr()\n");
    body.append("                + (rule.message() == null ? \"\" : \"（\" + rule.message() + \"）\"),\n");
    body.append("            rule.expr());\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("  }\n\n");
  }

  private static void appendAuthorizationCheck(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 第 4 道校验：按 authorization.allow / deny 判定调用方角色。\n");
    body.append("   *\n");
    body.append("   * <p>无权抛 {@code AuthorizationException}（错误码 PERMISSION_DENIED）。\n");
    body.append("   */\n");
    body.append("  private void checkAuthorization(ActionContext context) {\n");
    body.append("    String role = context.role();\n");
    body.append("    if (role == null || role.isBlank()) {\n");
    body.append("      throw new AuthorizationException(\n");
    body.append("          \"调用方未提供角色标识，无权执行动作 \" + ACTION_ID);\n");
    body.append("    }\n");
    body.append("    if (DENIED_ROLES.contains(role)) {\n");
    body.append("      throw new AuthorizationException(\n");
    body.append("          \"角色 \" + role + \" 被显式拒绝执行动作 \" + ACTION_ID);\n");
    body.append("    }\n");
    body.append("    if (!ALLOWED_ROLES.contains(role)) {\n");
    body.append("      throw new AuthorizationException(\n");
    body.append("          \"角色 \" + role + \" 无权执行动作 \" + ACTION_ID);\n");
    body.append("    }\n");
    body.append("  }\n\n");
  }

  private static void appendRiskGate(StringBuilder body, ActionTypeDef action) {
    boolean r3 = RISK_LEVEL_R3.equals(action.riskLevel());
    body.append("  /**\n");
    body.append("   * R3 闸门 —— 风险等级为 R3 的动作<b>直调一律拒绝</b>。\n");
    body.append("   *\n");
    body.append("   * <p>闸门在权限校验<b>之后</b>执行，但拒绝是<b>无条件</b>的：\n");
    body.append("   * 它不判断调用方是否持有审批权 —— R3 动作只能经提案—审批通道执行，\n");
    body.append("   * 直调请求（无论携带何种角色标识）一律返回 RISK_REQUIRES_APPROVAL。\n");
    body.append("   */\n");
    body.append("  private void checkRiskGate(ActionContext context) {\n");
    if (!r3) {
      body.append("    // 本动作的风险等级为 ").append(action.riskLevel()).append("，不触发 R3 闸门。\n");
      body.append("    return;\n");
    } else {
      body.append("    if (!\"").append(RISK_LEVEL_R3).append("\".equals(RISK_LEVEL)) {\n");
      body.append("      return;\n");
      body.append("    }\n");
      body.append("    throw AuthorizationException.riskRequiresApproval(\n");
      body.append("        \"动作 \"\n");
      body.append("            + ACTION_ID\n");
      body.append("            + \" 的风险等级为 R3，直调一律拒绝（错误码 RISK_REQUIRES_APPROVAL），\"\n");
      body.append("            + \"请通过提案与人工批准通道执行\");\n");
    }
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 幂等检查
  // ------------------------------------------------------------------

  /**
   * 幂等检查（执行入口侧）。
   *
   * <p>三种情形（openspec §6.9）：
   *
   * <ul>
   *   <li><b>缺键</b> → 写操作缺键抛 {@code ValidationException}（INVALID_ARGUMENT，400）；
   *   <li><b>同键异体</b> → 抛 {@code IdempotencyException}（IDEMPOTENCY_MISMATCH，409）；
   *   <li><b>同键同体</b> → 返回首次的结果，<b>副作用不再发生</b>。
   * </ul>
   *
   * <p>本方法只做<b>判定</b>；<b>认领</b>（写记录）在事务段里、且在副作用之前 ——
   * 那样认领记录才能与副作用在同一事务里提交。
   */
  private static void appendIdempotencyCheck(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 第 5 道：幂等检查。\n");
    body.append("   *\n");
    body.append("   * <p>缺键 → {@code ValidationException}（INVALID_ARGUMENT）；\n");
    body.append("   * 同键异体 → {@code IdempotencyException}（IDEMPOTENCY_MISMATCH）；\n");
    body.append("   * 同键同体 → 返回首次的结果，副作用不再发生。\n");
    body.append("   *\n");
    body.append("   * @param request 执行请求\n");
    body.append("   * @return 首次执行的结果；本次是首次执行时返回 {@code null}\n");
    body.append("   */\n");
    body.append("  private ActionResult checkIdempotency(ActionRequest request) {\n");
    body.append("    String key = request.idempotencyKey();\n");
    body.append("    if (key == null || key.isBlank()) {\n");
    body.append("      if (REQUIRES_IDEMPOTENCY_KEY) {\n");
    body.append("        throw new ValidationException(\n");
    body.append("            \"写操作缺少幂等键（请求头 Idempotency-Key），动作 \" + ACTION_ID, \"Idempotency-Key\");\n");
    body.append("      }\n");
    body.append("      return null;\n");
    body.append("    }\n");
    body.append("    IdempotencyRecordEntity existing = idempotencyService.find(key);\n");
    body.append("    if (existing == null) {\n");
    body.append("      return null;\n");
    body.append("    }\n");
    body.append("    String hash = idempotencyService.hashRequest(request.params());\n");
    body.append("    if (!hash.equals(existing.getRequestHash())\n");
    body.append("        || !request.actionId().equals(existing.getActionId())) {\n");
    body.append("      throw new IdempotencyException(\n");
    body.append("          \"幂等键 \"\n");
    body.append("              + key\n");
    body.append("              + \" 已用于不同的请求体（错误码 IDEMPOTENCY_MISMATCH）\",\n");
    body.append("          key);\n");
    body.append("    }\n");
    body.append("    // 同键同体 —— 返回首次的结果，副作用不再发生。\n");
    body.append("    ActionResult replay = idempotencyService.toResult(existing);\n");
    body.append("    return replay;\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 事务段
  // ------------------------------------------------------------------

  /**
   * 渲染事务段源码（不含溯源首行）。
   *
   * <p><b>事务段内的顺序是硬约束</b>（openspec §7.1）：
   *
   * <pre>
   *   幂等认领 → 副作用应用 → 分支路由 → 待办写入 → 审批单写入 → 审计留痕 → 幂等结果回填 → 事务提交后发布事件
   * </pre>
   *
   * <p>分支求值在<b>副作用之后</b>：分支条件可能依赖副作用写入的结果。
   * 事件发布在<b>分支之后</b>：事件集合由所选分支的声明决定。
   *
   * <p><b>幂等认领在最前</b>：认领记录必须与副作用在同一事务里提交，
   * 否则「副作用只发生一次」会退化成「副作用发生两次、第二次被拒绝」。
   */
  public static String renderTransaction(GeneratorContext ctx, ActionTypeDef action) {
    String transactionName = transactionClassName(action.id());
    String applierName = EffectsApplierTemplate.applierClassName(action.id());
    String routerName = OutcomeRouterTemplate.routerClassName(action.id());
    ObjectTypeDef target = ctx.ontology().objectTypes().get(action.target());
    String targetKey = targetKeyOf(action, target);

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");
    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionContext");
    imports.add("com.example.border.ontology.action.ActionRequest");
    imports.add("com.example.border.ontology.action.ActionResult");
    imports.add("com.example.border.ontology.model.ValueExpr");
    imports.add("com.example.border.ontology.action.value.ValueResolver");
    imports.add("java.util.ArrayList");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.springframework.stereotype.Component");
    imports.add("org.springframework.transaction.annotation.Transactional");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * ")
        .append(displayName(action))
        .append("（")
        .append(action.id())
        .append("）的事务段。\n");
    body.append(" *\n");
    body.append(" * <p>本类承接四道校验<b>之后</b>的全部动作，事务边界在本方法上：\n");
    body.append(" * 幂等认领、副作用（update / create / links）、分支路由、待办与审批单写入、\n");
    body.append(" * 审计留痕、事件发布都在此事务内完成，事务回滚时不会留下任何痕迹。\n");
    body.append(" *\n");
    body.append(" * <p>本段按下列顺序执行：\n");
    body.append(" * <ul>\n");
    body.append(" *   <li>幂等认领：写入幂等记录，<b>在副作用之前</b>；</li>\n");
    body.append(" *   <li>副作用应用：按 effects 的声明写入属性、创建对象、建立关系；</li>\n");
    body.append(" *   <li>分支路由：求值 outcome.field，按声明的分支选中一个；</li>\n");
    body.append(" *   <li>待办写入：写入待办记录表；</li>\n");
    body.append(" *   <li>审批单写入：写入审批单表；</li>\n");
    body.append(" *   <li>审计留痕：写入审计表（含执行前值与执行后值）；</li>\n");
    body.append(" *   <li>幂等结果回填：把首次执行的结果写回幂等记录；</li>\n");
    body.append(" *   <li>事件发布：注册在事务提交回调上，提交后才发布。</li>\n");
    body.append(" * </ul>\n");
    body.append(" *\n");
    body.append(" * <p><b>分支求值在副作用之后、事件发布之前</b> —— 分支条件可能依赖副作用写入的结果，\n");
    body.append(" * 而事件集合由所选分支决定。分支未命中抛 {@code BranchUnmatchedException}，\n");
    body.append(" * 事务因此回滚，副作用不落库、无事件发布。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(transactionName).append(" {\n\n");

    body.append("  /** 动作 id。 */\n");
    body.append("  public static final String ACTION_ID = \"").append(action.id()).append("\";\n\n");
    body.append("  /** 目标对象类型。 */\n");
    body.append("  public static final String TARGET_TYPE = \"")
        .append(action.target())
        .append("\";\n\n");
    body.append("  /** 目标定位键。 */\n");
    body.append("  public static final String TARGET_KEY = \"").append(targetKey).append("\";\n\n");

    body.append("  /** 审计要记录的字段（audit.logFields）。 */\n");
    body.append("  private static final List<String> AUDIT_LOG_FIELDS = ")
        .append(stringList(action.auditLogFields()))
        .append(";\n\n");

    body.append("  private final ").append(applierName).append(" effectsApplier;\n\n");
    body.append("  private final ").append(routerName).append(" outcomeRouter;\n\n");
    body.append("  private final ActionEventPublisher eventPublisher;\n\n");
    body.append("  private final PendingActionService pendingActionService;\n\n");
    body.append("  private final ApprovalService approvalService;\n\n");
    body.append("  private final AuditService auditService;\n\n");
    body.append("  private final IdempotencyService idempotencyService;\n\n");
    body.append("  private final ValueResolver valueResolver;\n\n");

    body.append("  public ").append(transactionName).append("(\n");
    body.append("      ").append(applierName).append(" effectsApplier,\n");
    body.append("      ").append(routerName).append(" outcomeRouter,\n");
    body.append("      ActionEventPublisher eventPublisher,\n");
    body.append("      PendingActionService pendingActionService,\n");
    body.append("      ApprovalService approvalService,\n");
    body.append("      AuditService auditService,\n");
    body.append("      IdempotencyService idempotencyService) {\n");
    body.append("    this.effectsApplier = effectsApplier;\n");
    body.append("    this.outcomeRouter = outcomeRouter;\n");
    body.append("    this.eventPublisher = eventPublisher;\n");
    body.append("    this.pendingActionService = pendingActionService;\n");
    body.append("    this.approvalService = approvalService;\n");
    body.append("    this.auditService = auditService;\n");
    body.append("    this.idempotencyService = idempotencyService;\n");
    body.append("    this.valueResolver = ValueResolver.of(ActionFunctionInvokers.of());\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 在事务内执行副作用、分支路由与审计留痕。\n");
    body.append("   *\n");
    body.append("   * @param request 执行请求\n");
    body.append("   * @param context 执行上下文（操作人、角色与时刻）\n");
    body.append("   * @param target 目标对象的当前属性快照\n");
    body.append("   * @param approvedBy 批准者标识；未经审批的执行为 {@code null}\n");
    body.append("   * @return 执行结果\n");
    body.append("   */\n");
    body.append("  @Transactional\n");
    body.append("  public ActionResult execute(\n");
    body.append("      ActionRequest request,\n");
    body.append("      ActionContext context,\n");
    body.append("      Map<String, Object> target,\n");
    body.append("      String approvedBy) {\n");

    // ---- 步骤 0：幂等认领 ----
    body.append("    // 步骤 0：幂等认领 —— <b>必须在副作用之前</b>，且与副作用同事务。\n");
    body.append("    // 认领记录与副作用要么一起提交、要么一起回滚：\n");
    body.append("    // 这样「副作用只发生一次」才成立 —— 若认领写在副作用之后，\n");
    body.append("    // 失败重试就会让副作用发生两次、第二次被拒绝。\n");
    body.append("    idempotencyService.claim(\n");
    body.append("        request.idempotencyKey(),\n");
    body.append("        ACTION_ID,\n");
    body.append("        idempotencyService.hashRequest(request.params()));\n\n");

    // ---- 步骤 1：副作用应用 ----
    body.append("    // 步骤 1：副作用应用 —— update / create / links 同事务完成。\n");
    body.append("    // 返回的是副作用应用后的目标快照：分支条件可能依赖副作用写入的结果。\n");
    body.append("    Map<String, Object> updatedTarget = effectsApplier.apply(request, context, target);\n");
    body.append("    ActionContext updatedContext =\n");
    body.append("        new ActionContext(\n");
    body.append("            context.userId(), context.role(), context.now(), updatedTarget, request.params());\n\n");

    // ---- 步骤 2：分支路由 ----
    body.append("    // 步骤 2：分支路由 —— 求值 outcome.field 并选中分支。\n");
    body.append("    // 分支未命中抛 BranchUnmatchedException（BRANCH_UNMATCHED），事务因此回滚。\n");
    body.append("    ").append(OutcomeSpecTemplate.BRANCH_SPEC).append(" branch =\n");
    body.append("        outcomeRouter.route(request, updatedContext);\n\n");

    // ---- 步骤 3：待办写入 ----
    body.append("    // ---- 步骤 3：待办写入（pending_action 表）----\n");
    body.append("    // 待办是「后续待执行的 Action」—— 写入只是登记，不在自动执行路径上。\n");
    body.append("    List<String> pendingActions = new ArrayList<>();\n");
    body.append("    for (").append(OutcomeSpecTemplate.FOLLOW_UP_SPEC).append(" spec : branch.pendingActions()) {\n");
    body.append("      pendingActions.add(\n");
    body.append("          pendingActionService\n");
    body.append("              .create(\n");
    body.append("                  ACTION_ID,\n");
    body.append("                  TARGET_TYPE,\n");
    body.append("                  targetKeyValue(target),\n");
    body.append("                  spec.action(),\n");
    body.append("                  resolveParams(spec, request, updatedContext))\n");
    body.append("              .getId());\n");
    body.append("    }\n\n");

    // ---- 步骤 4：审批单写入 ----
    body.append("    // ---- 步骤 4：审批单写入（approval_request 表）----\n");
    body.append("    // 审批单是「需人工批准的 Action」—— 与待办是<b>两套机制、两张表</b>，互不影响。\n");
    body.append("    List<String> approvals = new ArrayList<>();\n");
    body.append("    for (").append(OutcomeSpecTemplate.FOLLOW_UP_SPEC)
        .append(" spec : branch.requiredApprovals()) {\n");
    body.append("      approvals.add(\n");
    body.append("          approvalService\n");
    body.append("              .create(\n");
    body.append("                  spec.action(),\n");
    body.append("                  resolveParams(spec, request, updatedContext),\n");
    body.append("                  context.userId())\n");
    body.append("              .getId());\n");
    body.append("    }\n\n");

    // ---- 步骤 5：审计留痕 ----
    body.append("    // ---- 步骤 5：审计留痕（action_audit 表）----\n");
    body.append("    // 执行者与批准者<b>分列两个字段</b>：operator 记实际执行者，\n");
    body.append("    // approved_by 记批准者 —— 批准者绝不覆盖执行者。\n");
    body.append("    // before 取自执行前的目标快照，after 取自副作用应用后的目标快照。\n");
    body.append("    Map<String, Object> auditBefore = auditValues(target, request.params());\n");
    body.append("    Map<String, Object> auditAfter = auditValues(updatedTarget, request.params());\n");
    body.append("    auditService.record(\n");
    body.append("        ACTION_ID,\n");
    body.append("        TARGET_TYPE,\n");
    body.append("        targetKeyValue(target),\n");
    body.append("        context.userId(),\n");
    body.append("        approvedBy,\n");
    body.append("        AUDIT_LOG_FIELDS,\n");
    body.append("        auditBefore,\n");
    body.append("        auditAfter);\n\n");

    // ---- 步骤 6：事件发布 ----
    body.append("    // 步骤 6：事件发布 —— 按所选分支的声明发布，事务提交后才真正发布。\n");
    body.append("    List<Map<String, Object>> events = resolveEvents(branch, request, updatedContext);\n");
    body.append("    List<String> emittedEvents = eventPublisher.publishAfterCommit(events);\n\n");

    body.append("    ActionResult result =\n");
    body.append("        new ActionResult(updatedTarget, emittedEvents, pendingActions, approvals);\n\n");

    // ---- 步骤 7：幂等结果回填 ----
    body.append("    // 步骤 7：幂等结果回填 —— 同键同体的重放据此返回首次的结果。\n");
    body.append("    idempotencyService.complete(request.idempotencyKey(), idempotencyService.toJson(result));\n\n");

    body.append("    return result;\n");
    body.append("  }\n\n");

    appendResolveEvents(body);
    appendResolveParams(body);
    appendAuditValues(body);
    appendTargetKeyValue(body);

    body.append("}\n");
    return body.toString();
  }

  /** 分支事件的载荷求值。 */
  private static void appendResolveEvents(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 求出所选分支声明的事件（类型 + 载荷）。\n");
    body.append("   *\n");
    body.append("   * <p>事件集合<b>完全来自分支声明</b> —— 不多不少。\n");
    body.append("   * 载荷的值表达式在此刻求值，因此能引用副作用写入后的目标快照。\n");
    body.append("   */\n");
    body.append("  private List<Map<String, Object>> resolveEvents(\n");
    body.append("      ").append(OutcomeSpecTemplate.BRANCH_SPEC)
        .append(" branch, ActionRequest request, ActionContext context) {\n");
    body.append("    List<Map<String, Object>> events = new ArrayList<>();\n");
    body.append("    for (").append(OutcomeSpecTemplate.EVENT_SPEC).append(" spec : branch.events()) {\n");
    body.append("      Map<String, Object> payload = new LinkedHashMap<>();\n");
    body.append("      for (Map.Entry<String, ValueExpr> entry : spec.payload().entrySet()) {\n");
    body.append("        payload.put(\n");
    body.append("            entry.getKey(),\n");
    body.append("            valueResolver.resolve(entry.getValue(), context, request.params()));\n");
    body.append("      }\n");
    body.append("      Map<String, Object> event = new LinkedHashMap<>();\n");
    body.append("      event.put(ActionEventPublisher.TYPE, spec.type());\n");
    body.append("      event.put(ActionEventPublisher.PAYLOAD, payload);\n");
    body.append("      events.add(event);\n");
    body.append("    }\n");
    body.append("    return events;\n");
    body.append("  }\n\n");
  }

  /** 待办 / 审批的参数求值。 */
  private static void appendResolveParams(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 求出待办 / 审批的参数映射。\n");
    body.append("   *\n");
    body.append("   * <p>参数的值表达式在此刻求值，因此能引用副作用写入后的目标快照。\n");
    body.append("   */\n");
    body.append("  private Map<String, Object> resolveParams(\n");
    body.append("      ").append(OutcomeSpecTemplate.FOLLOW_UP_SPEC)
        .append(" spec, ActionRequest request, ActionContext context) {\n");
    body.append("    Map<String, Object> params = new LinkedHashMap<>();\n");
    body.append("    for (Map.Entry<String, ValueExpr> entry : spec.params().entrySet()) {\n");
    body.append("      params.put(\n");
    body.append("          entry.getKey(),\n");
    body.append("          valueResolver.resolve(entry.getValue(), context, request.params()));\n");
    body.append("    }\n");
    body.append("    return params;\n");
    body.append("  }\n\n");
  }

  /** 审计字段的取值（前后各一份）。 */
  private static void appendAuditValues(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 取审计字段的取值。\n");
    body.append("   *\n");
    body.append("   * <p>被审计的字段既可能是目标对象的属性，也可能是请求参数 —���\n");
    body.append("   * 目标快照里没有就取请求参数；两者都没有则记为 {@code null}。\n");
    body.append("   */\n");
    body.append("  private Map<String, Object> auditValues(\n");
    body.append("      Map<String, Object> snapshot, Map<String, Object> requestParams) {\n");
    body.append("    Map<String, Object> values = new LinkedHashMap<>();\n");
    body.append("    for (String field : AUDIT_LOG_FIELDS) {\n");
    body.append("      if (snapshot.containsKey(field)) {\n");
    body.append("        values.put(field, snapshot.get(field));\n");
    body.append("      } else {\n");
    body.append("        values.put(field, requestParams.get(field));\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("    return values;\n");
    body.append("  }\n\n");
  }

  /** 目标定位键的取值。 */
  private static void appendTargetKeyValue(StringBuilder body) {
    body.append("  /** 目标定位键的取值（用于待办与审计）。 */\n");
    body.append("  private String targetKeyValue(Map<String, Object> snapshot) {\n");
    body.append("    Object value = snapshot.get(TARGET_KEY);\n");
    body.append("    return value == null ? null : String.valueOf(value);\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 执行入口类名。 */
  public static String executorClassName(String actionId) {
    return SpringGenerator.capitalize(SpringGenerator.toCamelCase(actionId)) + "Executor";
  }

  /** 事务段类名。 */
  public static String transactionClassName(String actionId) {
    return SpringGenerator.capitalize(SpringGenerator.toCamelCase(actionId)) + "Transaction";
  }

  /**
   * 目标定位键：本体声明的 targetKey，缺省时取目标类型的第一个身份键。
   *
   * <p><b>创建型动作也返回身份键</b> —— 该常量用于标识「本动作产出什么对象」，
   * 不是「去哪里找目标」。是否真的去加载目标，由 {@link #isCreatingAction} 单独判定。
   */
  static String targetKeyOf(ActionTypeDef action, ObjectTypeDef target) {
    if (action.targetKey() != null && !action.targetKey().isBlank()) {
      return action.targetKey();
    }
    if (target != null && !target.identityKeys().isEmpty()) {
      return target.identityKeys().get(0);
    }
    return "id";
  }

  /**
   * 本动作是否是<b>创建型</b>动作。
   *
   * <p><b>判据</b>：本体未显式声明 {@code targetKey}，且副作用只声明了 {@code create}
   * （没有 {@code update}）。
   *
   * <p><b>为什么要有这个区分</b>：创建型动作的产出对象<b>尚不存在</b>，
   * 没有「当前目标对象」可加载。若照样按身份键去查目标，查到的必然是空 ——
   * 创建动作永远抛 NOT_FOUND，第一步就走不通。
   *
   * <p>本体的 {@code targetKey} 是<b>可选</b>的：省略它即表示「本动作不定位既有对象」。
   * 生成器不得用命名约定把它补成某个身份键 —— 那会把「不定位」误读成「定位但找不到」。
   */
  static boolean isCreatingAction(ActionTypeDef action) {
    if (action.targetKey() != null && !action.targetKey().isBlank()) {
      return false;
    }
    if (!action.hasEffects()) {
      return false;
    }
    var effects = action.effects();
    return effects.update() == null && !effects.create().isEmpty();
  }

  private static List<PropertyDef> requestProperties(ActionTypeDef action) {
    if (!action.hasRequest()) {
      return List.of();
    }
    RequestDef request = action.request();
    return request.properties();
  }

  private static UpdateEffect updateEffect(ActionTypeDef action) {
    if (!action.hasEffects()) {
      return null;
    }
    return action.effects().update();
  }

  /** 目标对象的快照属性：自身属性 + 共享属性。 */
  private static List<PropertyDef> snapshotProperties(GeneratorContext ctx, ObjectTypeDef target) {
    List<PropertyDef> properties = new ArrayList<>();
    if (target == null) {
      return properties;
    }
    properties.addAll(target.properties());
    properties.addAll(ctx.ontology().sharedProperties().values());
    return properties;
  }

  /** 定位键的取值转换表达式（按身份键声明的类型）。 */
  private static String keyConversion(ObjectTypeDef target, String targetKey) {
    String type = "string";
    if (target != null) {
      for (PropertyDef property : target.properties()) {
        if (property.name().equals(targetKey)) {
          type = property.type();
          break;
        }
      }
    }
    return switch (type) {
      case "integer" -> "Integer.valueOf(String.valueOf(keyValue))";
      case "boolean" -> "Boolean.valueOf(String.valueOf(keyValue))";
      case "datetime" -> "java.time.LocalDateTime.parse(String.valueOf(keyValue))";
      case "decimal" -> "new java.math.BigDecimal(String.valueOf(keyValue))";
      default -> "String.valueOf(keyValue)";
    };
  }

  /** 值表达式的可读文本（供声明投影使用）。 */
  private static String valueExprText(ValueExpr expr) {
    if (expr == null) {
      return "{const: null}";
    }
    ValueSource source = expr.source();
    if (source == null) {
      return "{const: null}";
    }
    return switch (source) {
      case CONST -> "{const: " + literal(expr.literal()) + "}";
      case REQUEST -> "{from: request." + expr.path() + "}";
      case TARGET -> "{from: target." + expr.path() + "}";
      case CONTEXT -> "{from: context." + expr.path() + "}";
      case FN -> "{from: fn." + expr.path() + "}";
    };
  }

  /** 字面量的 Java 字面量文本。 */
  private static String literal(Object value) {
    if (value == null) {
      return "null";
    }
    if (value instanceof String text) {
      return "\"" + escape(text) + "\"";
    }
    if (value instanceof Boolean || value instanceof Number) {
      return String.valueOf(value);
    }
    if (value instanceof List<?> items) {
      List<String> parts = new ArrayList<>();
      for (Object item : items) {
        parts.add(literal(item));
      }
      return "List.of(" + String.join(", ", parts) + ")";
    }
    return "\"" + escape(String.valueOf(value)) + "\"";
  }

  /** 字符串列表字面量。 */
  private static String stringList(List<String> values) {
    if (values == null || values.isEmpty()) {
      return "List.of()";
    }
    List<String> parts = new ArrayList<>();
    for (String value : values) {
      parts.add("\"" + escape(value) + "\"");
    }
    return "List.of(" + String.join(", ", parts) + ")";
  }

  private static String displayName(ActionTypeDef action) {
    return action.name() == null ? action.id() : action.name();
  }

  /** 是否要求幂等键：写操作（声明了 effects）或 R3 动作。 */
  private static boolean requiresIdempotencyKey(ActionTypeDef action) {
    return action.hasEffects() || RISK_LEVEL_R3.equals(action.riskLevel());
  }

  /** 转义字符串字面量中的引号与反斜杠。 */
  private static String escape(String text) {
    if (text == null) {
      return "";
    }
    return text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
  }
}
