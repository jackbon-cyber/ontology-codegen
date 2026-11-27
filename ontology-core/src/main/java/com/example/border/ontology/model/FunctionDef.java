package com.example.border.ontology.model;

import java.util.List;

/**
 * Function 定义（阶段 1 仅支持 {@code computed}）。
 *
 * <p>可空性逐字段说明：
 *
 * <ul>
 *   <li>{@code id} —— 必填。
 *   <li>{@code name} —— 可空。
 *   <li>{@code kind} —— <b>必填</b>（语义必填）。取值见 {@link #ALLOWED_KINDS}。
 *   <li>{@code inputs} —— 永不为 null；缺省为空列表。
 *   <li>{@code language} / {@code ref} —— 可空；引用型函数至少应声明其一。
 *   <li>{@code sourceFile} —— 必填，该 Function 所属的 YAML 文件（相对本体根目录的 POSIX 路径）。
 * </ul>
 */
public record FunctionDef(
    String id,
    String name,
    String kind,
    List<FunctionParam> inputs,
    String language,
    String ref,
    String sourceFile) {

  /** 允许的函数种类。 */
  public static final List<String> ALLOWED_KINDS = List.of("computed");

  public FunctionDef {
    inputs = inputs == null ? List.of() : List.copyOf(inputs);
  }
}
