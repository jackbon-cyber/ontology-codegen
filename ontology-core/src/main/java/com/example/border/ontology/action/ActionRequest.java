package com.example.border.ontology.action;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Action 执行请求。
 *
 * <p>{@code params} 是 Action 声明的入参（属性名 → 值），
 * {@code idempotencyKey} 是写操作要求的幂等键（读操作可为空）。
 */
public record ActionRequest(String actionId, Map<String, Object> params, String idempotencyKey) {

  public ActionRequest {
    params = copyOrdered(params);
  }

  private static Map<String, Object> copyOrdered(Map<String, Object> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }
}
