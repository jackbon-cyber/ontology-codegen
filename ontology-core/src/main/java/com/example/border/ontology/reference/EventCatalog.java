package com.example.border.ontology.reference;

import java.util.List;

/**
 * 事件目录（冻结参考 {@code _reference/event-catalog.yaml}）。
 *
 * <p>{@code domainProduct} 是本域产品标识（设计文档 §5.0），跨域事件校验时与事件的
 * {@code producer} / {@code proposedProducer} 比对。
 */
public record EventCatalog(
    List<CatalogEvent> frozen, List<PendingEvent> pendingAddition, String domainProduct) {

  public EventCatalog {
    frozen = frozen == null ? List.of() : List.copyOf(frozen);
    pendingAddition = pendingAddition == null ? List.of() : List.copyOf(pendingAddition);
  }
}
