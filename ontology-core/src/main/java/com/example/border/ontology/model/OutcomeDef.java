package com.example.border.ontology.model;

import java.util.List;

/** Action 的条件化分支声明。 */
public record OutcomeDef(String field, List<OutcomeBranch> outcomes) {

  public OutcomeDef {
    outcomes = outcomes == null ? List.of() : List.copyOf(outcomes);
  }
}
