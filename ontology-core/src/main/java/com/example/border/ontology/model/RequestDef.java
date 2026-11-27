package com.example.border.ontology.model;

import java.util.List;

/** Action 的入参声明。 */
public record RequestDef(List<PropertyDef> properties) {

  public RequestDef {
    properties = properties == null ? List.of() : List.copyOf(properties);
  }
}
