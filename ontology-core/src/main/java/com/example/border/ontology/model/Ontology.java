package com.example.border.ontology.model;

import com.example.border.ontology.reference.EventCatalog;
import com.example.border.ontology.reference.IamRoles;
import com.example.border.ontology.reference.MdmObjectTypes;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 本体快照。
 *
 * <p>{@code mdm} / {@code events} / {@code iam} 是从 {@code _reference/} 加载的三份冻结参考。
 * 它们**不再允许为 null** —— 本体没有冻结参考就无法做一致性校验，加载期直接失败。
 *
 * <p>所有 Map 字段都保持 YAML 声明顺序（{@link LinkedHashMap} + {@link Collections#unmodifiableMap}），
 * 以保证生成物在不同 JVM 进程间顺序稳定。
 */
public record Ontology(
    String id,
    String version,
    String domain,
    Map<String, ObjectTypeDef> objectTypes,
    Map<String, PropertyDef> sharedProperties,
    Map<String, LinkTypeDef> linkTypes,
    Map<String, ActionTypeDef> actionTypes,
    Map<String, FunctionDef> functions,
    List<RoleDef> roles,
    MdmObjectTypes mdm,
    EventCatalog events,
    IamRoles iam,
    OntologySources sources) {

  public Ontology {
    objectTypes = copyOrdered(objectTypes);
    sharedProperties = copyOrdered(sharedProperties);
    linkTypes = copyOrdered(linkTypes);
    actionTypes = copyOrdered(actionTypes);
    functions = copyOrdered(functions);
    roles = roles == null ? List.of() : List.copyOf(roles);
  }

  private static <V> Map<String, V> copyOrdered(Map<String, V> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }
}
