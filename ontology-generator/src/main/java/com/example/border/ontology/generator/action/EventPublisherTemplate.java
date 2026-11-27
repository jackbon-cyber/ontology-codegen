package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 事件发布器模板。
 *
 * <p>产出 {@code ActionEventPublisher} —— 在<b>事务提交后</b>发布分支声明的事件。
 *
 * <p><b>为什么必须是「提交后」</b>（openspec §6.8）：事件一旦发布，下游（RISK / BORDER）
 * 就会当作「这件事已经发生」来处理。若在事务内发布，而事务随后回滚
 * （分支未命中、副作用失败、任何约束冲突），下游看到的却是<b>一件从未发生的事</b> ——
 * 这类不一致无法靠下游补偿修复。
 *
 * <p><b>机制</b>：用 Spring 的 {@code TransactionSynchronizationManager}
 * 注册一个同步回调，在 {@code afterCommit()} 里发布。
 * {@code afterCommit} <b>只在事务真正提交后</b>触发；回滚时
 * {@code afterCompletion(STATUS_ROLLED_BACK)} 触发而 {@code afterCommit} 不触发 ——
 * 因此「回滚不发布」是<b>机制保证</b>的，不是靠 if 判断凑出来的。
 *
 * <p><b>发布失败的处理</b>（本类的裁决）：回调里的异常<b>不能</b>影响已提交的响应 ——
 * 事务已经提交，数据已经落库，此时抛异常只会让调用方误以为执行失败，
 * 并可能诱发重试（而重试会造成重复副作用）。因此发布失败被<b>捕获并记录</b>，
 * 不向上抛出。
 *
 * <p><b>不在事务中时</b>：若当前没有活动的事务同步（例如方法被非事务路径调用），
 * 则<b>立即发布</b> —— 此时没有「回滚」这回事，延后发布反而会让调用方拿不到事件。
 *
 * <p><b>事件用列表而非映射</b>：事件集合必须与分支声明<b>完全一致</b>（无多无缺）。
 * 若用「类型 → 载荷」的映射，同类型的事件会被合并掉 —— 那就漏发了。
 * 因此这里用<b>有序列表</b>，每个元素一个事件。
 */
public final class EventPublisherTemplate {

  private EventPublisherTemplate() {}

  /** 渲染事件发布器源码（不含溯源首行）。 */
  public static String render() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("java.util.ArrayList");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.slf4j.Logger");
    imports.add("org.slf4j.LoggerFactory");
    imports.add("org.springframework.stereotype.Component");
    imports.add("org.springframework.transaction.support.TransactionSynchronization");
    imports.add("org.springframework.transaction.support.TransactionSynchronizationManager");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * Action 事件发布器。\n");
    body.append(" *\n");
    body.append(" * <p>事件在<b>事务提交后</b>发布：发布动作注册在事务同步的 {@code afterCommit} 回调上，\n");
    body.append(" * 事务回滚时该回调不触发，因此<b>回滚不发布</b>。\n");
    body.append(" *\n");
    body.append(" * <p>事件用<b>有序列表</b>表达 —— 同类型的事件不会被合并，\n");
    body.append(" * 保证「事件集合与分支声明完全一致（无多无缺）」。\n");
    body.append(" *\n");
    body.append(" * <p>发布失败被捕获并记录，不向上抛出 —— 事务已提交，数据已落库，\n");
    body.append(" * 此时抛异常会让调用方误判执行失败并诱发重试。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ActionEventPublisher {\n\n");
    body.append("  private static final Logger LOG = LoggerFactory.getLogger(ActionEventPublisher.class);\n\n");

    body.append("  /** 事件载荷的键：事件类型。 */\n");
    body.append("  public static final String TYPE = \"type\";\n\n");
    body.append("  /** 事件载荷的键：事件体。 */\n");
    body.append("  public static final String PAYLOAD = \"payload\";\n\n");

    body.append("  /**\n");
    body.append("   * 注册事件发布 —— 在事务提交后真正发布。\n");
    body.append("   *\n");
    body.append("   * <p>调用方拿到的是<b>将要发布</b>的事件类型列表（用于回填执行结果），\n");
    body.append("   * 真正的发布发生在提交之后。\n");
    body.append("   *\n");
    body.append("   * @param events 待发布的事件列表；每个元素含 {@code type} 与 {@code payload} 两个键\n");
    body.append("   * @return 待发布的事件类型列表（保持声明顺序）\n");
    body.append("   */\n");
    body.append("  public List<String> publishAfterCommit(List<Map<String, Object>> events) {\n");
    body.append("    if (events == null || events.isEmpty()) {\n");
    body.append("      return List.of();\n");
    body.append("    }\n");
    body.append("    List<Map<String, Object>> pending = new ArrayList<>(events);\n");
    body.append("    List<String> types = new ArrayList<>();\n");
    body.append("    for (Map<String, Object> event : pending) {\n");
    body.append("      types.add(String.valueOf(event.get(TYPE)));\n");
    body.append("    }\n");
    body.append("    if (!TransactionSynchronizationManager.isSynchronizationActive()) {\n");
    body.append("      // 当前没有活动的事务 —— 没有「回滚」这回事，立即发布。\n");
    body.append("      publishAll(pending);\n");
    body.append("      return types;\n");
    body.append("    }\n");
    body.append("    TransactionSynchronizationManager.registerSynchronization(\n");
    body.append("        new TransactionSynchronization() {\n");
    body.append("          @Override\n");
    body.append("          public void afterCommit() {\n");
    body.append("            publishAll(pending);\n");
    body.append("          }\n");
    body.append("        });\n");
    body.append("    return types;\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 逐个发布事件。\n");
    body.append("   *\n");
    body.append("   * <p>单个事件的发布失败只记录日志，不影响其余事件 ——\n");
    body.append("   * 「多发一个」与「漏发一个」都是缺陷，但让第一个失败就把后面的全丢掉，\n");
    body.append("   * 缺陷面更大。\n");
    body.append("   */\n");
    body.append("  private void publishAll(List<Map<String, Object>> events) {\n");
    body.append("    for (Map<String, Object> event : events) {\n");
    body.append("      String type = String.valueOf(event.get(TYPE));\n");
    body.append("      try {\n");
    body.append("        publish(type, event.get(PAYLOAD));\n");
    body.append("      } catch (RuntimeException e) {\n");
    body.append("        // 事务已提交，发布失败不能影响已完成的执行 —— 记录后继续。\n");
    body.append("        LOG.error(\"事件发布失败: {}\", type, e);\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 发布单个事件。\n");
    body.append("   *\n");
    body.append("   * <p>本模板不绑定具体的消息中间件 —— 事件如何落到消息总线由应用侧决定。\n");
    body.append("   * 默认实现记录一条日志，保证「事件被发布了」这一事实可观测；\n");
    body.append("   * 需要接入消息中间件时替换本方法即可，发布时机（提交后）不受影响。\n");
    body.append("   */\n");
    body.append("  protected void publish(String type, Object payload) {\n");
    body.append("    LOG.info(\"发布事件: {} 载荷={}\", type, payload);\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }
}
