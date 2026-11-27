package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.spring.SpringGenerator;

/**
 * 「审批通过后可执行」的执行入口契约。
 *
 * <p>产出生成物侧的 {@code ApprovedActionExecutor} 接口 —— 每个 Action 的执行器都实现它。
 *
 * <p><b>为什么要有这个接口</b>（openspec §7.5）：提案—审批通道在批准之后要执行那个 R3 动作。
 * 若控制器直接持有 {@code ActionExecutor}，它调到的只有「直调」那条路径 ——
 * 那条路径上 R3 动作会被闸门挡住。于是出现了两难：
 *
 * <ul>
 *   <li>要么控制器走反射/强转去调「审批变体」—— 脆弱且不可读；
 *   <li>要么另写一条执行路径 —— 两套逻辑必然漂移。
 * </ul>
 *
 * <p>本接口是第三条路：<b>把「审批通过后的执行」表达成契约的一部分</b>。
 * 它不是第二条实现 —— 实现仍然只有执行器里的那一个 {@code executeInternal}，
 * 接口只是让提案通道有一个类型安全的调用点。
 *
 * <p><b>接口方法的实参</b>：{@code approvedBy} 是批准者标识。它会一路传到审计的
 * {@code approved_by} 列 —— 与审计里的 {@code operator}（实际执行者）<b>分列两个字段</b>，
 * 二者互不覆盖（openspec §7.6）。
 */
public final class ApprovedActionExecutorTemplate {

  private ApprovedActionExecutorTemplate() {}

  /** 接口类名。 */
  public static final String INTERFACE = "ApprovedActionExecutor";

  /** 渲染接口源码（不含溯源首行）。 */
  public static String render() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");
    body.append("import com.example.border.ontology.action.ActionContext;\n");
    body.append("import com.example.border.ontology.action.ActionRequest;\n");
    body.append("import com.example.border.ontology.action.ActionResult;\n\n");
    body.append("/**\n");
    body.append(" * 「审批通过后可执行」的执行入口契约。\n");
    body.append(" *\n");
    body.append(" * <p>提案—审批通道在批准之后通过本接口执行那个动作。\n");
    body.append(" * 本接口<b>不是</b>第二条执行路径 —— 它背后仍是执行器里的同一个实现，\n");
    body.append(" * 契约步骤（参数 → 目标 → 规则 → 权限 → 幂等 → 事务 → 事件）一步不少。\n");
    body.append(" *\n");
    body.append(" * <p>{@code approvedBy} 是批准者标识 —— 它会被另行记入审计的\n");
    body.append(" * {@code approved_by} 列，与实际执行者（{@code operator}）互不覆盖。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public interface ").append(INTERFACE).append(" {\n\n");
    body.append("  /**\n");
    body.append("   * 执行一个已批准的 Action。\n");
    body.append("   *\n");
    body.append("   * @param request 执行请求（含入参与幂等键）\n");
    body.append("   * @param context 执行上下文\n");
    body.append("   * @param approvedBy 批准者标识\n");
    body.append("   * @return 执行结果\n");
    body.append("   */\n");
    body.append("  ActionResult executeApproved(\n");
    body.append("      ActionRequest request, ActionContext context, String approvedBy);\n");
    body.append("}\n");
    return body.toString();
  }
}
