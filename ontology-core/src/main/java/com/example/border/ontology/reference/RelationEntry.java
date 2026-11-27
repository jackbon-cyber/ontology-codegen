package com.example.border.ontology.reference;

/** MDM 关系白名单条目。 */
public record RelationEntry(String link, String target) {

  public RelationEntry {
    if (link == null || link.isBlank()) {
      throw new IllegalArgumentException("relationWhitelist 条目缺少 link");
    }
  }
}
