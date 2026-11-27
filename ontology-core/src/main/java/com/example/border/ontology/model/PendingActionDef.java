package com.example.border.ontology.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 后续待办 Action（不自动执行）。 */
public record PendingActionDef(String action, Map<String, ValueExpr> params) {

  public PendingActionDef {
    // 保序：见 LinkTypeDef#permissions 的同类说明。
    params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
  }
}
