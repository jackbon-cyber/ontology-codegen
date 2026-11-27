package com.example.border.ontology.reference;

import java.util.List;

/**
 * MDM 对象类型表条目。
 *
 * <p>可空性：
 *
 * <ul>
 *   <li>{@code id} —— 必填。
 *   <li>{@code name} / {@code domain} —— 可空。
 *   <li>{@code identityKeys} —— 永不为 null；缺省为空列表。
 *   <li>{@code relationWhitelist} —— 永不为 null；缺省为空列表。
 *   <li>{@code extension} / {@code extensionRef} —— 布尔标志与可选变更单路径。
 * </ul>
 */
public record MdmObjectType(
    String id,
    String name,
    String domain,
    List<String> identityKeys,
    List<RelationEntry> relationWhitelist,
    boolean extension,
    String extensionRef) {

  public MdmObjectType {
    identityKeys = identityKeys == null ? List.of() : List.copyOf(identityKeys);
    relationWhitelist = relationWhitelist == null ? List.of() : List.copyOf(relationWhitelist);
  }
}
