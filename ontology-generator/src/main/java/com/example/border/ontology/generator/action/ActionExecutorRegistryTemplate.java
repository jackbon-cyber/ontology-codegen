package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import com.example.border.ontology.model.ActionTypeDef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 执行入口注册表模板。
 *
 * <p>产出 {@code ActionExecutorRegistry} —— 动作 id → 执行入口的<b>唯一</b>查找点。
 *
 * <p><b>为什么要有它</b>：每个动作的执行器都是<b>具体实现类</b>（{@code <Action>Executor}），
 * 而 {@code ActionExecutor} / {@code ApprovedActionExecutor} 两个接口各自都有 N 个实现。
 * 于是按接口注入必然失败（Spring 报「expected single matching bean but found N」），
 * 按实现类注入又要在<b>每个</b>用得着执行器的控制器里把 N 个实现类<b>逐个抄一遍</b>：
 *
 * <pre>
 *   ActionController            → 抄一遍 10 个构造器参数
 *   ActionProposalController    → 再抄一遍 10 个构造器参数
 *   新增的治理控制器            → 再抄一遍 10 个构造器参数
 * </pre>
 *
 * <p>三处抄同一份清单，改动时漏一处就编译不过 —— 但更糟的是<b>漏改时行为不一致</b>：
 * 一处认识新动作、另一处不认识，症状是「某个端点说动作不存在」，极难定位。
 *
 * <p>注册表把这份清单<b>收在一处</b>：构造器参数仍按具体实现类声明
 * （否则 Spring 无从知道该注入哪个 bean），但只有这一个类需要知道全部动作。
 * 其余的控制器只注入注册表一个依赖。
 *
 * <p><b>注册表不是第二条执行路径</b>：它只做<b>查找</b>，不执行任何动作。
 * 找到的执行器仍是那个实现全部契约步骤的执行入口。
 */
public final class ActionExecutorRegistryTemplate {

  private ActionExecutorRegistryTemplate() {}

  /** 注册表类名。 */
  public static final String CLASS_NAME = "ActionExecutorRegistry";

  /** 渲染注册表源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx) {
    List<ActionTypeDef> actions = new ArrayList<>(ctx.ontology().actionTypes().values());

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionExecutor");
    imports.add("java.util.Map");
    imports.add("java.util.concurrent.ConcurrentHashMap");
    imports.add("org.springframework.stereotype.Component");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 执行入口注册表 —— 动作 id → 执行入口的唯一查找点。\n");
    body.append(" *\n");
    body.append(" * <p>执行器按<b>具体实现类</b>注入：{@code ActionExecutor} 与\n");
    body.append(" * {@code ApprovedActionExecutor} 两个接口各自都有 N 个实现，\n");
    body.append(" * 按接口注入必然失败（Spring 报「expected single matching bean but found N」）。\n");
    body.append(" * 而把这些实现类<b>逐个抄进每个控制器</b>，等于把同一份清单复制 N 遍 ——\n");
    body.append(" * 漏改一处就出现「这个端点说动作不存在、那个端点正常」的漂移。\n");
    body.append(" *\n");
    body.append(" * <p>本类把这份清单收在一处：其余控制器只注入本类一个依赖。\n");
    body.append(" *\n");
    body.append(" * <p><b>本类不执行任何动作</b> —— 它只做查找。\n");
    body.append(" * 找到的执行器仍是那个实现全部契约步骤的执行入口，不是第二条执行路径。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(CLASS_NAME).append(" {\n\n");

    body.append("  /** 动作 id → 执行入口（直调路径）。 */\n");
    body.append("  private final Map<String, ActionExecutor> executors = new ConcurrentHashMap<>();\n\n");

    body.append("  /** 动作 id → 审批通过后的执行入口。 */\n");
    body.append("  private final Map<String, ")
        .append(ApprovedActionExecutorTemplate.INTERFACE)
        .append("> approvedExecutors = new ConcurrentHashMap<>();\n\n");

    // ---- 构造器 ----
    body.append("  /**\n");
    body.append("   * 登记全部动作的执行入口。\n");
    body.append("   *\n");
    body.append("   * <p>参数类型是<b>具体实现类</b> —— 每个实现类只对应一个动作，\n");
    body.append("   * Spring 按类型即可唯一匹配；若声明成接口，多个实现会直接导致注入失败。\n");
    body.append("   */\n");
    body.append("  public ").append(CLASS_NAME).append("(\n");
    for (int i = 0; i < actions.size(); i++) {
      ActionTypeDef action = actions.get(i);
      body.append("      ")
          .append(ActionExecutorTemplate.executorClassName(action.id()))
          .append(" ")
          .append(fieldName(action.id()));
      body.append(i == actions.size() - 1 ? "\n" : ",\n");
    }
    body.append("      ) {\n");
    for (ActionTypeDef action : actions) {
      body.append("    register(\"")
          .append(action.id())
          .append("\", ")
          .append(fieldName(action.id()))
          .append(");\n");
    }
    body.append("  }\n\n");

    // ---- 解释器覆盖点 ----
    appendInterpreterOverride(body);

    // ---- 动作摘除 ----
    appendActionRemoval(body);

    // ---- register ----
    body.append("  /**\n");
    body.append("   * 登记一个动作的执行入口。\n");
    body.append("   *\n");
    body.append("   * <p>同一个 bean 同时登记到两张表：它既是直调入口，也是审批通过后的入口。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @param executor 该动作的执行器\n");
    body.append("   */\n");
    body.append("  private <T extends ActionExecutor & ")
        .append(ApprovedActionExecutorTemplate.INTERFACE)
        .append("> void register(String actionId, T executor) {\n");
    body.append("    approvedExecutors.put(actionId, executor);\n");
    body.append("    executors.put(actionId, executor);\n");
    body.append("  }\n\n");

    // ---- find ----
    body.append("  /**\n");
    body.append("   * 查找某个动作的执行入口（直调用）。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @return 执行入口；动作未声明时返回 {@code null}\n");
    body.append("   */\n");
    body.append("  public ActionExecutor find(String actionId) {\n");
    body.append("    return executors.get(actionId);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 查找某个动作「审批通过后」的执行入口。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @return 执行入口；动作未声明时返回 {@code null}\n");
    body.append("   */\n");
    body.append("  public ")
        .append(ApprovedActionExecutorTemplate.INTERFACE)
        .append(" findApproved(String actionId) {\n");
    body.append("    return approvedExecutors.get(actionId);\n");
    body.append("  }\n\n");

    body.append("  /** 某个动作是否已登记。 */\n");
    body.append("  public boolean contains(String actionId) {\n");
    body.append("    return executors.containsKey(actionId);\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  /**
   * 产出「运行时解释器覆盖」的接入点。
   *
   * <p><b>为什么要有这个覆盖点</b>：生成物里每个动作的执行器都是<b>编译期固化</b>的。
   * 要让某个动作改由本体 YAML 在运行时解释执行，就必须有一个生成器之外的介入点 ——
   * 否则只能手工改生成物，而手工改动会在下次生成时被覆盖。
   *
   * <p><b>覆盖点怎么用</b>：应用侧提供一个实现了
   * {@code ActionExecutor} 与 {@code ApprovedActionExecutor} 的 bean，
   * 调用 {@code registry.overrideWithInterpreter(actionId, bean)} 即可接管该动作。
   *
   * <p><b>为什么两条路径必须等价</b>：同一个动作在两条路径下必须给出相同的结果、
   * 相同的事件、相同的审计。漂移的症状是「有时候能解控、有时候不能」——
   * 极难定位。所以覆盖不是「换掉」，而是「并排」，由契约测试钉死一致性。
   */
  private static void appendInterpreterOverride(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 用运行时解释器覆盖某个动作的执行入口。\n");
    body.append("   *\n");
    body.append("   * <p><b>这是接入点，不是第二条执行路径</b> —— 覆盖之后，\n");
    body.append("   * 该动作的直调与审批通道都走同一个解释器，契约步骤一步不少。\n");
    body.append("   *\n");
    body.append("   * <p>覆盖必须在动作登记之后调用 —— 否则会被随后的登记覆盖掉。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @param executor 解释器提供的执行入口\n");
    body.append("   */\n");
    body.append("  public void overrideWithInterpreter(\n");
    body.append("      String actionId, ActionExecutor executor) {\n");
    body.append("    if (!(executor instanceof ").append(ApprovedActionExecutorTemplate.INTERFACE)
        .append(" approved)) {\n");
    body.append("      throw new IllegalArgumentException(\n");
    body.append("          \"解释器必须同时实现 ").append(ApprovedActionExecutorTemplate.INTERFACE)
        .append("：动作 \" + actionId + \" 的审批通道必须能执行\");\n");
    body.append("    }\n");
    body.append("    executors.put(actionId, executor);\n");
    body.append("    approvedExecutors.put(actionId, approved);\n");
    body.append("  }\n\n");
  }

  /**
   * 产出「摘除动作执行入口」的接入点。
   *
   * <p><b>为什么需要它</b>：本体里删掉一个动作后，热加载会换掉运行时引擎 ——
   * 但<b>生成物注册表</b>里那个动作的执行器还在。若不摘除，
   * 调用方仍能调到那个动作，而它执行的是<b>已被本体删除的旧规则</b>：
   * <b>半生效</b>，比「彻底不可用」危险得多。
   *
   * <p>摘除后调用方拿到的是「动作不存在」，与「本体里没有这个动作」一致。
   */
  private static void appendActionRemoval(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 摘除某个动作的执行入口。\n");
    body.append("   *\n");
    body.append("   * <p><b>为什么需要它</b>：本体里删掉动作后，生成物里的执行器还在。\n");
    body.append("   * 不摘除的话，那个动作仍能调到，但跑的是已被本体删除的旧规则 ——\n");
    body.append("   * 半生效比彻底不可用危险得多。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @return 是否确实摘除了（动作本就不存在时返回 {@code false}）\n");
    body.append("   */\n");
    body.append("  public boolean removeAction(String actionId) {\n");
    body.append("    boolean removed = executors.remove(actionId) != null;\n");
    body.append("    approvedExecutors.remove(actionId);\n");
    body.append("    return removed;\n");
    body.append("  }\n\n");
  }

  /** 动作 id → 构造器参数名。 */
  private static String fieldName(String actionId) {
    return EffectsApplierTemplate.lowerCamel(ActionExecutorTemplate.executorClassName(actionId));
  }
}
