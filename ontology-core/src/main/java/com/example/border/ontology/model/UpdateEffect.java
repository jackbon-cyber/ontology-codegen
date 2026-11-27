package com.example.border.ontology.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 更新副作用：更新目标对象属性。 */
public record UpdateEffect(String object, Map<String, ValueExpr> set) {

  public UpdateEffect {
    // 保序：见 LinkTypeDef#permissions 的同类说明。
    set = copyOrdered(set);
  }

  private static Map<String, ValueExpr> copyOrdered(Map<String, ValueExpr> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }
}
