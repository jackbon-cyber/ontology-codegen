package com.example.border.ontology.action;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Action 执行结果。
 *
 * <p>{@code data} 是执行后返回给调用方的业务数据，
 * {@code emittedEvents} / {@code pendingActions} / {@code approvals} 分别是本次执行
 * 实际发出的事件、生成的待办与生成的审批单标识。
 */
public record ActionResult(
    Map<String, Object> data,
    List<String> emittedEvents,
    List<String> pendingActions,
    List<String> approvals) {

  public ActionResult {
    data = copyOrdered(data);
    emittedEvents = emittedEvents == null ? List.of() : List.copyOf(emittedEvents);
    pendingActions = pendingActions == null ? List.of() : List.copyOf(pendingActions);
    approvals = approvals == null ? List.of() : List.copyOf(approvals);
  }

  private static Map<String, Object> copyOrdered(Map<String, Object> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }
}
