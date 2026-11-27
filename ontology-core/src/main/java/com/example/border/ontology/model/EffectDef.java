package com.example.border.ontology.model;

import java.util.List;

/** Action 的副作用声明：更新 / 创建 / 建关系。 */
public record EffectDef(UpdateEffect update, List<CreateEffect> create, List<LinkEffect> links) {

  public EffectDef {
    create = create == null ? List.of() : List.copyOf(create);
    links = links == null ? List.of() : List.copyOf(links);
  }
}
