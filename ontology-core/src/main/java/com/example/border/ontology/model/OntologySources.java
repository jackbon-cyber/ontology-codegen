package com.example.border.ontology.model;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 定义来源索引：回答「某个定义 id 来自哪个 YAML 文件」。
 *
 * <p>键是定义 id，值是该定义所属文件的绝对规范化路径。按类别分桶，避免不同类别的 id 撞车。
 * 每个桶内部保持 YAML 声明顺序（{@link LinkedHashMap}）。
 */
public record OntologySources(
    Map<String, Path> objectTypes,
    Map<String, Path> linkTypes,
    Map<String, Path> actionTypes,
    Map<String, Path> functions,
    Map<String, Path> sharedProperties,
    Map<String, Path> roles) {

  public OntologySources {
    objectTypes = copyOrdered(objectTypes);
    linkTypes = copyOrdered(linkTypes);
    actionTypes = copyOrdered(actionTypes);
    functions = copyOrdered(functions);
    sharedProperties = copyOrdered(sharedProperties);
    roles = copyOrdered(roles);
  }

  private static Map<String, Path> copyOrdered(Map<String, Path> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }

  /**
   * 按定义 id 查找来源文件。
   *
   * <p>依次在对象类型、关系、动作、函数、共享属性、角色六个桶中查找；
   * 找不到时返回 {@code null}（调用方需自行判断）。
   */
  public Path sourceOf(String definitionId) {
    if (definitionId == null) {
      return null;
    }
    for (Map<String, Path> bucket :
        List.of(objectTypes, linkTypes, actionTypes, functions, sharedProperties, roles)) {
      Path found = bucket.get(definitionId);
      if (found != null) {
        return found;
      }
    }
    return null;
  }
}
