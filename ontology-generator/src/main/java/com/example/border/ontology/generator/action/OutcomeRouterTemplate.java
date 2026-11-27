package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.OutcomeDef;
import com.example.border.ontology.model.PendingActionDef;
import com.example.border.ontology.model.RequiredApprovalDef;
import com.example.border.ontology.model.ValueExpr;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 分支路由模板。
 *
 * <p>产出 {@code <Action>OutcomeRouter} —— 按 {@code outcome.field} 求值选择分支；
 * 并产出共用的 {@code BranchUnmatchedException}（错误码 {@code BRANCH_UNMATCHED}）。
 *
 * <p><b>求值位置</b>（openspec §7.1）：分支求值发生在<b>副作用之后、事件发布之前</b>。
 * 这不是随意安排：
 *
 * <ul>
 *   <li>分支条件可能依赖副作用的结果 —— 例如 {@code effects.update.set} 写入的状态
 *       决定走哪个分支；因此路由的入参必须是<b>副作用应用后的目标快照</b>；
 *   <li>事件必须在分支选定后才知道发哪些 —— 事件集合是<b>分支</b>的声明，不是动作的声明。
 * </ul>
 *
 * <p><b>未命中即中止</b>：所有分支都不匹配时抛 {@code BranchUnmatchedException}
 * （错误码 {@code BRANCH_UNMATCHED}），与参数错误（{@code INVALID_ARGUMENT}）、
 * 规则失败（{@code PRECONDITION_FAILED}）<b>可区分</b>。异常在事务方法内抛出，
 * 事务因此自动回滚；异常<b>不得</b>被捕获后转成别的异常 ——
 * 那样就把「分支未命中」这个事实丢掉了。
 */
public final class OutcomeRouterTemplate {

  private OutcomeRouterTemplate() {}

  /** 渲染分支路由器源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ActionTypeDef action) {
    String className = routerClassName(action.id());

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionContext");
    imports.add("com.example.border.ontology.action.ActionRequest");
    imports.add("com.example.border.ontology.action.ValidationException");
    imports.add("com.example.border.ontology.model.ValueExpr");
    imports.add("com.example.border.ontology.model.ValueSource");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("java.util.Objects");
    imports.add("org.springframework.stereotype.Component");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * ")
        .append(displayName(action))
        .append("（")
        .append(action.id())
        .append("）的分支路由器。\n");
    body.append(" *\n");
    body.append(" * <p>按 {@code outcome.field} 求值选择分支 —— 求值发生在副作用之后、事件发布之前。\n");
    body.append(" * 所有分支都不匹配时抛 {@code BranchUnmatchedException}（错误码 BRANCH_UNMATCHED），\n");
    body.append(" * 异常在事务方法内抛出，事务因此回滚。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(className).append(" {\n\n");

    body.append("  /** 动作 id。 */\n");
    body.append("  public static final String ACTION_ID = \"").append(action.id()).append("\";\n\n");
    body.append("  /** 分支判据的取值路径（取自 outcome.field）。 */\n");
    body.append("  public static final String OUTCOME_FIELD = \"")
        .append(outcomeField(action))
        .append("\";\n\n");

    appendBranches(body, action);
    appendRoute(body);
    appendResolve(body);
    appendMatches(body);

    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 分支声明
  // ------------------------------------------------------------------

  private static void appendBranches(StringBuilder body, ActionTypeDef action) {
    body.append("  /** 分支声明 —— 判据取自 outcome.field。 */\n");
    body.append("  private static final List<").append(OutcomeSpecTemplate.BRANCH_SPEC)
        .append("> BRANCHES =\n");
    OutcomeDef outcome = action.hasOutcome() ? action.outcome() : null;
    List<OutcomeBranch> branches = outcome == null ? List.of() : outcome.outcomes();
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
      } else {
        body.append(when.operator()).append(" ").append(ActionLiterals.literal(when.value()))
            .append("\n");
      }
      body.append("          new ").append(OutcomeSpecTemplate.BRANCH_SPEC).append("(\n");
      body.append("              ").append(i + 1).append(",\n");
      if (when == null) {
        body.append("              null,\n");
        body.append("              null,\n");
      } else {
        body.append("              \"").append(when.operator()).append("\",\n");
        body.append("              ").append(ActionLiterals.literal(when.value())).append(",\n");
      }
      body.append("              ").append(eventSpecs(branch)).append(",\n");
      body.append("              ").append(followUpSpecs(branch.pendingActions())).append(",\n");
      body.append("              ").append(followUpSpecs(branch.requiredApproval())).append(")");
      body.append(i == branches.size() - 1 ? ");\n\n" : ",\n");
    }
  }

  /** 分支的事件声明。 */
  private static String eventSpecs(OutcomeBranch branch) {
    if (branch.events().isEmpty()) {
      return "List.of()";
    }
    List<String> parts = new ArrayList<>();
    for (EventDef event : branch.events()) {
      parts.add(
          "new "
              + OutcomeSpecTemplate.EVENT_SPEC
              + "(\""
              + ActionLiterals.escape(event.type())
              + "\", "
              + ActionLiterals.valueExprMap(event.payload())
              + ")");
    }
    return "List.of(" + String.join(", ", parts) + ")";
  }

  /**
   * 分支的后续动作声明 —— 待办与审批单各自一份，但<b>共用同一个声明类型</b>。
   *
   * <p>共用的理由：两者的形状完全相同（动作 id + 参数映射），
   * 但它们落在<b>两张不同的表</b>上、走<b>两条独立的写入路径</b> ——
   * 「共用声明类型」不等于「共用表」。
   */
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

  /** 单个后续动作的声明字面量。 */
  private static String followUpSpec(String action, Map<String, ValueExpr> params) {
    return "new "
        + OutcomeSpecTemplate.FOLLOW_UP_SPEC
        + "(\""
        + ActionLiterals.escape(action)
        + "\", "
        + ActionLiterals.valueExprMap(params)
        + ")";
  }

  // ------------------------------------------------------------------
  // 路由
  // ------------------------------------------------------------------

  private static void appendRoute(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 按 {@code outcome.field} 的取值选择分支。\n");
    body.append("   *\n");
    body.append("   * <p><b>入参是副作用应用后的目标快照</b> —— 分支条件可能依赖副作用的结果。\n");
    body.append("   *\n");
    body.append("   * @param request 执行请求\n");
    body.append("   * @param context 执行上下文（其 target 为副作用应用后的快照）\n");
    body.append("   * @return 命中的分支\n");
    body.append("   * @throws BranchUnmatchedException 所有分支均不匹配时抛出\n");
    body.append("   */\n");
    body.append("  public ").append(OutcomeSpecTemplate.BRANCH_SPEC)
        .append(" route(ActionRequest request, ActionContext context) {\n");
    body.append("    Object value = resolveOutcomeField(request, context);\n");
    body.append("    for (").append(OutcomeSpecTemplate.BRANCH_SPEC).append(" branch : BRANCHES) {\n");
    body.append("      if (matches(branch, value)) {\n");
    body.append("        return branch;\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("    throw new BranchUnmatchedException(\n");
    body.append("        \"动作 \"\n");
    body.append("            + ACTION_ID\n");
    body.append("            + \" 的分支未命中：判据 \"\n");
    body.append("            + OUTCOME_FIELD\n");
    body.append("            + \" 的取值 \"\n");
    body.append("            + value\n");
    body.append("            + \" 不匹配任何已声明分支（错误码 BRANCH_UNMATCHED）\");\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 取值
  // ------------------------------------------------------------------

  private static void appendResolve(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 求出 {@code outcome.field} 的取值。\n");
    body.append("   *\n");
    body.append("   * <p>路径前缀决定作用域：{@code request.} / {@code target.} / {@code context.}。\n");
    body.append("   * 点号路径逐段下钻，中间层必须是 Map。\n");
    body.append("   */\n");
    body.append("  private Object resolveOutcomeField(ActionRequest request, ActionContext context) {\n");
    body.append("    String field = OUTCOME_FIELD;\n");
    body.append("    if (field.startsWith(\"request.\")) {\n");
    body.append("      return drill(request.params(), field.substring(\"request.\".length()), \"request\");\n");
    body.append("    }\n");
    body.append("    if (field.startsWith(\"target.\")) {\n");
    body.append("      return drill(context.target(), field.substring(\"target.\".length()), \"target\");\n");
    body.append("    }\n");
    body.append("    if (field.startsWith(\"context.\")) {\n");
    body.append("      String key = field.substring(\"context.\".length());\n");
    body.append("      return switch (key) {\n");
    body.append("        case \"userId\" -> context.userId();\n");
    body.append("        case \"role\" -> context.role();\n");
    body.append("        case \"now\" -> context.now();\n");
    body.append("        default ->\n");
    body.append("            throw new ValidationException(\n");
    body.append("                \"无法解析上下文路径: \" + key + \"，允许的字段为 userId / role / now\", key);\n");
    body.append("      };\n");
    body.append("    }\n");
    body.append("    throw new ValidationException(\n");
    body.append("        \"分支判据路径非法: \" + field + \"，允许的前缀为 request. / target. / context.\", field);\n");
    body.append("  }\n\n");

    body.append("  /** 按点号路径逐段下钻；取不到返回 {@code null}。 */\n");
    body.append("  private Object drill(Map<String, Object> scope, String path, String scopeName) {\n");
    body.append("    Object current = scope;\n");
    body.append("    for (String segment : path.split(\"\\\\.\")) {\n");
    body.append("      if (!(current instanceof Map<?, ?> map)) {\n");
    body.append("        return null;\n");
    body.append("      }\n");
    body.append("      current = map.get(segment);\n");
    body.append("    }\n");
    body.append("    return current;\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 条件匹配
  // ------------------------------------------------------------------

  private static void appendMatches(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 判断取值是否命中该分支的条件。\n");
    body.append("   *\n");
    body.append("   * <p>支持 {@code equals} / {@code notEquals} / {@code in} / {@code exists}。\n");
    body.append("   * 无条件的分支（{@code when} 缺省）永远命中。\n");
    body.append("   */\n");
    body.append("  private boolean matches(").append(OutcomeSpecTemplate.BRANCH_SPEC)
        .append(" branch, Object value) {\n");
    body.append("    String operator = branch.operator();\n");
    body.append("    if (operator == null) {\n");
    body.append("      return true;\n");
    body.append("    }\n");
    body.append("    return switch (operator) {\n");
    body.append("      case \"equals\" -> sameValue(value, branch.value());\n");
    body.append("      case \"notEquals\" -> !sameValue(value, branch.value());\n");
    body.append("      case \"in\" -> containsValue(branch.value(), value);\n");
    body.append("      case \"exists\" ->\n");
    body.append("          Boolean.TRUE.equals(branch.value()) ? value != null : value == null;\n");
    body.append("      default ->\n");
    body.append("          throw new ValidationException(\n");
    body.append("              \"分支条件操作符非法: \"\n");
    body.append("                  + operator\n");
    body.append("                  + \"，允许值为 equals / notEquals / in / exists\",\n");
    body.append("              operator);\n");
    body.append("    };\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 两个取值是否相等。\n");
    body.append("   *\n");
    body.append("   * <p>数值按数值比较（{@code Integer 120} 与 {@code Long 120} 相等），\n");
    body.append("   * 其余按文本比较 —— 请求参数经 JSON 传输后类型可能与本体声明不同，\n");
    body.append("   * 用文本比较比「类型不符就判不等」更贴近意图。\n");
    body.append("   */\n");
    body.append("  private boolean sameValue(Object left, Object right) {\n");
    body.append("    if (left == null || right == null) {\n");
    body.append("      return left == null && right == null;\n");
    body.append("    }\n");
    body.append("    if (left instanceof Number a && right instanceof Number b) {\n");
    body.append("      return a.doubleValue() == b.doubleValue();\n");
    body.append("    }\n");
    body.append("    return Objects.equals(String.valueOf(left), String.valueOf(right));\n");
    body.append("  }\n\n");

    body.append("  /** 取值是否落在候选集合内。 */\n");
    body.append("  private boolean containsValue(Object candidates, Object value) {\n");
    body.append("    if (candidates instanceof List<?> items) {\n");
    body.append("      for (Object item : items) {\n");
    body.append("        if (sameValue(item, value)) {\n");
    body.append("          return true;\n");
    body.append("        }\n");
    body.append("      }\n");
    body.append("      return false;\n");
    body.append("    }\n");
    body.append("    return sameValue(candidates, value);\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 声明投影
  // ------------------------------------------------------------------

  // 分支声明与事件声明的类型由 OutcomeSpecTemplate 单独产出（顶层共享类型），
  // 路由器与事务段都引用它们 —— 见 OutcomeSpecTemplate 的说明。

  // ------------------------------------------------------------------
  // 分支未命中异常
  // ------------------------------------------------------------------

  /**
   * 渲染 {@code BranchUnmatchedException}。
   *
   * <p><b>为什么生成物里要有这个类</b>：契约层（{@code ontology-core}）没有它 ——
   * 它是<b>生成侧</b>的语义：分支未命中只发生在「生成物执行 Action」的路径上。
   * 错误码固定为 {@code BRANCH_UNMATCHED}，与参数错误、规则失败可区分。
   *
   * <p>该异常在事务方法内抛出 ⇒ 事务自动回滚 ⇒ 副作用不落库、无事件发布。
   */
  public static String renderException() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");
    body.append("/**\n");
    body.append(" * 分支未命中异常。\n");
    body.append(" *\n");
    body.append(" * <p>动作的 {@code outcome} 声明了若干分支，但 {@code outcome.field} 的取值\n");
    body.append(" * 不匹配其中任何一个。错误码固定为 {@code BRANCH_UNMATCHED} ——\n");
    body.append(" * 与参数错误（{@code INVALID_ARGUMENT}）、规则失败（{@code PRECONDITION_FAILED}）\n");
    body.append(" * <b>可区分</b>：三者的处置路径不同。\n");
    body.append(" *\n");
    body.append(" * <p>该异常在 {@code @Transactional} 方法内抛出，事务因此自动回滚 —-\n");
    body.append(" * 副作用不落库，且不会有任何事件发布。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public class BranchUnmatchedException extends RuntimeException {\n\n");
    body.append("  private static final long serialVersionUID = 1L;\n\n");
    body.append("  /** 错误码：分支未命中。 */\n");
    body.append("  public static final String ERROR_CODE = \"BRANCH_UNMATCHED\";\n\n");
    body.append("  private final String field;\n\n");
    body.append("  public BranchUnmatchedException(String message) {\n");
    body.append("    this(message, null);\n");
    body.append("  }\n\n");
    body.append("  /**\n");
    body.append("   * @param message 错误说明\n");
    body.append("   * @param field 未命中的判据路径；可为 {@code null}\n");
    body.append("   */\n");
    body.append("  public BranchUnmatchedException(String message, String field) {\n");
    body.append("    super(message);\n");
    body.append("    this.field = field;\n");
    body.append("  }\n\n");
    body.append("  /** 错误码，固定为 {@code BRANCH_UNMATCHED}。 */\n");
    body.append("  public String errorCode() {\n");
    body.append("    return ERROR_CODE;\n");
    body.append("  }\n\n");
    body.append("  /** 未命中的判据路径；无则为 {@code null}。 */\n");
    body.append("  public String field() {\n");
    body.append("    return field;\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 分支路由器类名。 */
  public static String routerClassName(String actionId) {
    return SpringGenerator.capitalize(SpringGenerator.toCamelCase(actionId)) + "OutcomeRouter";
  }

  /** 分支判据路径；未声明 outcome 时为空串。 */
  private static String outcomeField(ActionTypeDef action) {
    if (!action.hasOutcome()) {
      return "";
    }
    OutcomeDef outcome = action.outcome();
    return outcome.field() == null ? "" : outcome.field();
  }

  private static String displayName(ActionTypeDef action) {
    return action.name() == null ? action.id() : action.name();
  }
}
