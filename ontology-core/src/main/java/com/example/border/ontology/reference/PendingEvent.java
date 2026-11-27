package com.example.border.ontology.reference;

import java.util.List;

/**
 * 事件目录中的待新增申请事件。
 *
 * <p>可空性：
 *
 * <ul>
 *   <li>{@code eventType} —— 必填。
 *   <li>{@code reason} —— 必填（申请理由）。
 *   <li>{@code proposedProducer} —— 必填（拟定生产方）。
 *   <li>{@code proposedConsumers} —— 永不为 null；缺省为空列表。
 * </ul>
 */
public record PendingEvent(
    String eventType,
    String reason,
    String proposedProducer,
    List<String> proposedConsumers) {

  public PendingEvent {
    proposedConsumers = proposedConsumers == null ? List.of() : List.copyOf(proposedConsumers);
  }
}
