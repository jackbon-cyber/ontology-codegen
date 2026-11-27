package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;

/**
 * 分支声明、事件声明与后续动作声明的共享类型模板。
 *
 * <p>产出三个<b>顶层</b> record：{@code ActionBranchSpec}、{@code ActionEventSpec}
 * 与 {@code ActionFollowUpSpec}。
 *
 * <p><b>为什么是顶层而不是嵌套在路由器里</b>：事务段要用「分支声明」来取事件，
 * 而路由器也要用它来返回结果 —— 两者必须引用<b>同一个</b>类型。
 * 若把 record 嵌在路由器类里，事务段就得写
 * {@code <Action>OutcomeRouter.BranchSpec}，每加一个动作就多一份类名前缀；
 * 顶层共享类型让两侧都只写 {@code ActionBranchSpec}。
 *
 * <p><b>「后续动作声明」为什么也要带参数</b>：待办与审批单都要把「待执行动作的参数」
 * 一起落库（{@code params_json}）。若声明里只留动作 id，参数就得在运行时另找来源 ——
 * 而本体已经声明了它。{@code ActionFollowUpSpec} 因此带「动作 id + 参数映射」两段。
 */
public final class OutcomeSpecTemplate {

  private OutcomeSpecTemplate() {}

  /** 分支声明的类名。 */
  public static final String BRANCH_SPEC = "ActionBranchSpec";

  /** 事件声明的类名。 */
  public static final String EVENT_SPEC = "ActionEventSpec";

  /** 后续动作声明（待办 / 审批单）的类名。 */
  public static final String FOLLOW_UP_SPEC = "ActionFollowUpSpec";

  /** 渲染分支声明类型源码（不含溯源首行）。 */
  public static String renderBranchSpec() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 分支声明（判据 + 该分支的事件与后续动作）。\n");
    body.append(" *\n");
    body.append(" * <p>{@code operator} 为 {@code null} 表示无条件分支（默认分支）。\n");
    body.append(" *\n");
    body.append(" * <p>{@code pendingActions} 与 {@code requiredApprovals} 是<b>两套独立</b>的列表 ——\n");
    body.append(" * 待办与审批单落在两张不同的表上，互不影响。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public record ").append(BRANCH_SPEC).append("(\n");
    body.append("    int index,\n");
    body.append("    String operator,\n");
    body.append("    Object value,\n");
    body.append("    List<").append(EVENT_SPEC).append("> events,\n");
    body.append("    List<").append(FOLLOW_UP_SPEC).append("> pendingActions,\n");
    body.append("    List<").append(FOLLOW_UP_SPEC).append("> requiredApprovals) {}\n");
    return body.toString();
  }

  /** 渲染事件声明类型源码（不含溯源首行）。 */
  public static String renderEventSpec() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.model.ValueExpr");
    imports.add("java.util.Map");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 事件声明（类型 + 载荷的值表达式）。\n");
    body.append(" *\n");
    body.append(" * <p>载荷的值表达式在<b>分支选定之后</b>求值，因此能引用副作用写入后的目标快照。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public record ").append(EVENT_SPEC).append("(String type, Map<String, ValueExpr> payload) {}\n");
    return body.toString();
  }

  /** 渲染后续动作声明类型源码（不含溯源首行）。 */
  public static String renderFollowUpSpec() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.model.ValueExpr");
    imports.add("java.util.Map");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 后续动作声明（待办与审批单共用）。\n");
    body.append(" *\n");
    body.append(" * <p>{@code action} 是待执行 / 待审批的动作 id；\n");
    body.append(" * {@code params} 是该动作的参数映射（值表达式）。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public record ").append(FOLLOW_UP_SPEC)
        .append("(String action, Map<String, ValueExpr> params) {}\n");
    return body.toString();
  }
}
