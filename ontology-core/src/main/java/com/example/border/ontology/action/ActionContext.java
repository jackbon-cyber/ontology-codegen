package com.example.border.ontology.action;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Action 执行上下文。
 *
 * <p>{@code target} 是目标对象<b>当前</b>属性的快照（属性名 → 值），
 * {@code request} 是 Action 的入参（属性名 → 值）。
 *
 * <p>两个 Map 都在构造时拷贝为不可变，且保序 —— 保序是为了错误消息里参数顺序可预期。
 */
public record ActionContext(
    String userId, String role, Instant now, Map<String, Object> target, Map<String, Object> request) {

  public ActionContext {
    target = copyOrdered(target);
    request = copyOrdered(request);
  }

  private static Map<String, Object> copyOrdered(Map<String, Object> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }
}
