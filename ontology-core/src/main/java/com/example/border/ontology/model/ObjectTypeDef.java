package com.example.border.ontology.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对象类型定义。
 *
 * <p>可空性逐字段说明：
 *
 * <ul>
 *   <li>{@code id} —— 必填。
 *   <li>{@code name} / {@code description} / {@code domain} —— 可空（纯说明）；
 *       {@code domain} 缺省时回落到本体级 {@code domain}。
 *   <li>{@code identityKeys} —— 永不为 null；缺省为空列表（是否必须非空由 Validator 判定）。
 *   <li>{@code properties} —— 永不为 null；缺省为空列表。
 *   <li>{@code lifecycle} —— <b>可空</b>。是否声明状态机请用 {@link #hasLifecycle()} 判定，不要直接解引用。
 *   <li>{@code permissions} —— 永不为 null；缺省为空映射。描述该对象类型的读/写权限。
 *   <li>{@code extension} / {@code extensionRef} —— 布尔标志与可选引用路径。
 *   <li>{@code sourceFile} —— 必填，该对象类型所属的 YAML 文件（相对本体根目录的 POSIX 路径）。
 * </ul>
 *
 * <p><b>为什么要有 {@code description}</b>：本体 YAML 里本就允许写这一段说明
 * （此前被加载器当作纯注释丢弃）。语义目录要把对象类型「是什么」讲给智能体听，
 * 而属性名与类型回答不了这个问题 —— 丢掉它等于让智能体只能按字面猜。
 */
public record ObjectTypeDef(
    String id,
    String name,
    String description,
    String domain,
    List<String> identityKeys,
    List<PropertyDef> properties,
    LifecycleDef lifecycle,
    Map<String, List<String>> permissions,
    boolean extension,
    String extensionRef,
    String sourceFile) {

  /** 权限维度：读。 */
  public static final String PERMISSION_READ = "read";

  /** 权限维度：写。 */
  public static final String PERMISSION_WRITE = "write";

  public ObjectTypeDef {
    identityKeys = identityKeys == null ? List.of() : List.copyOf(identityKeys);
    properties = properties == null ? List.of() : List.copyOf(properties);
    permissions = copyOrdered(permissions);
  }

  /** 是否声明了状态机。{@code lifecycle} 可空，下游必须先调用本方法。 */
  public boolean hasLifecycle() {
    return lifecycle != null;
  }

  /**
   * 某权限维度上被允许的角色。
   *
   * <p><b>未声明即不可写</b> —— 缺省返回空列表，而不是「全部放行」。
   * 治理规则里，「没写」必须读作「不允许」：漏写一条权限的后果应该是
   * 「功能不可用、报错指向本体」，而不是「静默放开」。
   */
  public List<String> rolesFor(String dimension) {
    return permissions.getOrDefault(dimension, List.of());
  }

  /** 是否有角色被允许写该对象类型。 */
  public boolean hasWritePermission() {
    return !rolesFor(PERMISSION_WRITE).isEmpty();
  }

  private static Map<String, List<String>> copyOrdered(Map<String, List<String>> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    Map<String, List<String>> copy = new LinkedHashMap<>();
    for (Map.Entry<String, List<String>> entry : source.entrySet()) {
      copy.put(entry.getKey(), entry.getValue() == null ? List.of() : List.copyOf(entry.getValue()));
    }
    return java.util.Collections.unmodifiableMap(copy);
  }
}
