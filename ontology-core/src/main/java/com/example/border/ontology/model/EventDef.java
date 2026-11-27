package com.example.border.ontology.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 分支产出的事件。 */
public record EventDef(String type, Map<String, ValueExpr> payload) {

  public EventDef {
    // 保序：见 LinkTypeDef#permissions 的同类说明。
    payload = payload == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
  }
}
