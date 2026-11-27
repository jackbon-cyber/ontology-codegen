package com.example.border.ontology.reference;

import java.util.List;

/**
 * 事件目录中的已冻结事件。
 *
 * <p>可空性：
 *
 * <ul>
 *   <li>{@code eventType} —— 必填。
 *   <li>{@code producer} —— 必填（唯一生产方，CT-05）。
 *   <li>{@code consumers} —— 永不为 null；缺省为空列表。
 *   <li>{@code payloadSchema} —— 可空；指向源文档的 payload Schema 章节引用。
 * </ul>
 */
public record CatalogEvent(
    String eventType, String producer, List<String> consumers, String payloadSchema) {

  public CatalogEvent {
    consumers = consumers == null ? List.of() : List.copyOf(consumers);
  }
}
