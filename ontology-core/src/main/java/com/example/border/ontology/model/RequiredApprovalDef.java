package com.example.border.ontology.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** 需人工审批的后续 Action。 */
public record RequiredApprovalDef(String action, Map<String, ValueExpr> params) {

  public RequiredApprovalDef {
    // 保序：见 LinkTypeDef#permissions 的同类说明。
    params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
  }
}
