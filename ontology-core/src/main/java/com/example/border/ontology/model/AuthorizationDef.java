package com.example.border.ontology.model;

import java.util.List;

/** Action 的授权声明。 */
public record AuthorizationDef(List<String> allow, List<String> deny, boolean requireApproval) {

  public AuthorizationDef {
    allow = allow == null ? List.of() : List.copyOf(allow);
    deny = deny == null ? List.of() : List.copyOf(deny);
  }
}
