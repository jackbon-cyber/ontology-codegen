package com.example.border.ontology.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 创建副作用：新建对象并可同时建立关系。 */
public record CreateEffect(String object, Map<String, ValueExpr> set, List<LinkEffect> links) {

  public CreateEffect {
    // 保序：见 LinkTypeDef#permissions 的同类说明。
    set = set == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(set));
    links = links == null ? List.of() : List.copyOf(links);
  }
}
