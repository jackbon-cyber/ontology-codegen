package com.example.border.ontology.model;

import java.util.List;

/**
 * 角色定义。{@code internal: true} 表示内部系统身份，不映射 IAM 角色码。
 *
 * <p>可空性逐字段说明：
 *
 * <ul>
 *   <li>{@code id} —— 必填。
 *   <li>{@code name} —— 可空。
 *   <li>{@code iamRole} —— 可空；{@code internal: true} 的角色刻意不映射 IAM 角色码。
 *   <li>{@code internal} —— 布尔标志，缺省为 {@code false}。
 *   <li>{@code permissions} —— 永不为 null；缺省为空列表。
 *   <li>{@code sourceFile} —— 必填，该角色所属的 YAML 文件（相对本体根目录的 POSIX 路径）。
 * </ul>
 */
public record RoleDef(
    String id,
    String name,
    String iamRole,
    boolean internal,
    List<String> permissions,
    String sourceFile) {

  public RoleDef {
    permissions = permissions == null ? List.of() : List.copyOf(permissions);
  }
}
