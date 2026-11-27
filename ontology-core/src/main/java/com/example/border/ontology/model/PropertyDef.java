package com.example.border.ontology.model;

import java.util.List;

/**
 * 属性定义。
 *
 * <p>{@code enumValues} 对应 YAML 的 {@code enum}（或 {@code enumValues}），
 * {@code defaultValue} 对应 YAML 的 {@code default}（或 {@code defaultValue}）。
 *
 * <p>可空性逐字段说明：
 *
 * <ul>
 *   <li>{@code name} —— 必填。
 *   <li>{@code type} —— 必填（语义必填）。取值见 {@link #ALLOWED_TYPES}。
 *   <li>{@code required} —— 布尔标志，缺省为 {@code false}。
 *   <li>{@code description} —— 可空（纯说明文本，不参与建模语义）。
 *   <li>{@code enumValues} —— 永不为 null；缺省为空列表。
 *   <li>{@code defaultValue} —— 可空；缺省无值。保留 YAML 原始标量类型（Integer / Boolean / String）。
 *   <li>{@code collection} / {@code auto} —— 布尔标志，缺省为 {@code false}。
 *   <li>{@code sourceFile} —— 必填，该属性所属的 YAML 文件（相对本体根目录的 POSIX 路径）。
 * </ul>
 */
public record PropertyDef(
    String name,
    String type,
    boolean required,
    String description,
    List<String> enumValues,
    Object defaultValue,
    boolean collection,
    boolean auto,
    String sourceFile) {

  /** 允许的类型取值。 */
  public static final List<String> ALLOWED_TYPES =
      List.of("string", "integer", "boolean", "datetime", "decimal");

  public PropertyDef {
    enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
  }
}
