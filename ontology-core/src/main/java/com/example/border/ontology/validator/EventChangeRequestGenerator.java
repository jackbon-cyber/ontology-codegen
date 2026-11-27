package com.example.border.ontology.validator;

import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.reference.PendingEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 事件变更申请单生成器。
 *
 * <p>遍历全部 Action 的全部 outcome 分支的 {@code events}，收集其中出现在冻结参考事件目录
 * {@code pendingAddition} 区（待新增申请区）的事件类型，为每一个产出一条申请条目。
 *
 * <p><b>为什么要生成申请单</b>：待新增申请区的事件类型<b>尚未获批</b> ——
 * 它们能通过一致性校验（不构成失败），但必须走 EventHub 变更评审。
 * 本生成器把「本闭环用到哪些待新增类型、为什么需要它们」整理成一份 Markdown 申请单，
 * 作为评审材料。
 *
 * <p><b>没有命中时不生成文件</b>：返回 {@code false}，不留下空申请单 ——
 * 一份没有任何条目的申请单只会让人误以为「申请过了」。
 *
 * <p><b>幂等</b>：同一份本体重复生成会覆盖同名文件，内容按事件类型稳定排序。
 */
public final class EventChangeRequestGenerator {

  public EventChangeRequestGenerator() {}

  /**
   * 生成事件变更申请单。
   *
   * @param ontology 本体快照
   * @param outputFile 申请单的输出路径（父目录不存在时会被创建）
   * @return 是否生成了申请单 —— 没有待新增申请区的事件时返回 {@code false} 且不创建文件
   */
  public boolean generate(Ontology ontology, Path outputFile) {
    Map<String, PendingEvent> pending = indexPending(ontology);
    if (pending.isEmpty()) {
      return false;
    }
    Map<String, PendingEvent> used = usedPendingEvents(ontology, pending);
    if (used.isEmpty()) {
      return false;
    }
    try {
      Path parent = outputFile.toAbsolutePath().normalize().getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      Files.writeString(outputFile, render(ontology, used), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException("事件变更申请单写入失败: " + outputFile + " - " + e.getMessage(), e);
    }
    return true;
  }

  /** 收集本体的产出事件中命中待新增申请区的类型（保持申请单的出现顺序）。 */
  private Map<String, PendingEvent> usedPendingEvents(
      Ontology ontology, Map<String, PendingEvent> pending) {
    Map<String, PendingEvent> used = new LinkedHashMap<>();
    for (ActionTypeDef actionType : ontology.actionTypes().values()) {
      if (!actionType.hasOutcome()) {
        continue;
      }
      for (OutcomeBranch branch : actionType.outcome().outcomes()) {
        for (EventDef event : branch.events()) {
          PendingEvent candidate = pending.get(event.type());
          if (candidate != null) {
            used.putIfAbsent(event.type(), candidate);
          }
        }
      }
    }
    return used;
  }

  /** 待新增申请区按事件类型建立的索引。 */
  private static Map<String, PendingEvent> indexPending(Ontology ontology) {
    Map<String, PendingEvent> index = new LinkedHashMap<>();
    for (PendingEvent event : ontology.events().pendingAddition()) {
      index.put(event.eventType(), event);
    }
    return index;
  }

  /** 渲染申请单正文。 */
  private String render(Ontology ontology, Map<String, PendingEvent> used) {
    StringBuilder sb = new StringBuilder();
    sb.append("# EventHub 事件变更申请单\n\n");
    sb.append("> 本文件由 `EventChangeRequestGenerator` 自动生成，内容来自冻结参考事件目录的\n");
    sb.append("> `pendingAddition`（待新增申请区）与本体的产出事件声明。\n");
    sb.append(">\n");
    sb.append("> 申请区的事件类型**尚未获批** —— 它们能通过一致性校验，但须经 EventHub 变更评审\n");
    sb.append("> 方可进入冻结目录（`frozen` 区）。\n\n");
    sb.append("- 本体：").append(ontology.id()).append("（").append(ontology.version()).append("）\n");
    sb.append("- 本域产品：").append(domainProduct(ontology)).append("\n");
    sb.append("- 申请事件数：").append(used.size()).append("\n\n");

    sb.append("## 申请事件清单\n\n");
    int index = 1;
    for (PendingEvent event : used.values()) {
      sb.append("### ").append(index++).append(". ").append(event.eventType()).append("\n\n");
      sb.append("- 事件类型（eventType）：").append(event.eventType()).append("\n");
      sb.append("- 拟定生产方（proposedProducer）：").append(event.proposedProducer()).append("\n");
      sb.append("- 拟定消费者（proposedConsumers）：").append(consumers(event)).append("\n");
      sb.append("- 申请理由（reason）：\n\n");
      sb.append("  ").append(event.reason()).append("\n\n");
    }

    sb.append("## 需回写位置\n\n");
    sb.append("事件目录源文档《平台架构设计方案.md》§23.3.7\n");
    sb.append("「事件目录全表」—— 评审通过后把上述事件类型从待新增区移入冻结区，\n");
    sb.append("并更新 `ontology/_reference/event-catalog.yaml` 的 `frozen` 区。\n");
    return sb.toString();
  }

  /** 消费者列表的展示形式（空列表显式写成「（无）」而不是留空）。 */
  private String consumers(PendingEvent event) {
    List<String> consumers = new ArrayList<>(event.proposedConsumers());
    return consumers.isEmpty() ? "（无）" : String.join("、", consumers);
  }

  /** 本域产品标识：取事件目录的 {@code domainProduct}，缺失时回落到 MDM 表的同名字段。 */
  private static String domainProduct(Ontology ontology) {
    String fromEvents = ontology.events().domainProduct();
    if (fromEvents != null && !fromEvents.isBlank()) {
      return fromEvents;
    }
    String fromMdm = ontology.mdm().domainProduct();
    return fromMdm == null ? "（未声明）" : fromMdm;
  }
}
