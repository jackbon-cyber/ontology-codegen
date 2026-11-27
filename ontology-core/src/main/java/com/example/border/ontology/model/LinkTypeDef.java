package com.example.border.ontology.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 关系类型定义。
 *
 * <p>可空性逐字段说明：
 *
 * <ul>
 *   <li>{@code id} / {@code source} / {@code target} —— 必填。
 *   <li>{@code name} / {@code description} —— 可空（纯说明）。
 *   <li>{@code cardinality} —— <b>必填</b>（语义必填）。取值见 {@link #ALLOWED_CARDINALITIES}。
 *   <li>{@code inverse} —— 可空；声明时必须指向已声明的 Link（由 Validator 判定）。
 *   <li>{@code joinTable} —— 可空；多对多时通常需要。
 *   <li>{@code permissions} —— 永不为 null；缺省为空映射。键序按 YAML 声明顺序保留。
 *   <li>{@code sourceFile} —— 必填，该关系所属的 YAML 文件（相对本体根目录的 POSIX 路径）。
 * </ul>
 *
 * <p><b>为什么要有 {@code description}</b>：关系的方向与基数回答得了「怎么连」，
 * 回答不了「这条关系在业务上意味着什么」。语义目录要把它讲给智能体听，
 * 而「生成任务」与「这次查验是哪条布控指令引发的」在数据上是同一条边，
 * 语义上完全不同 —— 没有这句话，智能体只能靠 id 字面猜。
 */
public record LinkTypeDef(
    String id,
    String name,
    String description,
    String source,
    String target,
    String cardinality,
    String inverse,
    String joinTable,
    Map<String, List<String>> permissions,
    String sourceFile) {

  /** 允许的基数取值。 */
  public static final List<String> ALLOWED_CARDINALITIES =
      List.of("one_to_one", "many_to_one", "one_to_many", "many_to_many");

  public LinkTypeDef {
    // 保序：Map.copyOf 的迭代顺序是 unspecified，会让生成物顺序在不同 JVM 进程间漂移。
    permissions = copyOrdered(permissions);
  }

  private static Map<String, List<String>> copyOrdered(Map<String, List<String>> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    Map<String, List<String>> copy = new LinkedHashMap<>();
    for (Map.Entry<String, List<String>> entry : source.entrySet()) {
      copy.put(entry.getKey(), entry.getValue() == null ? List.of() : List.copyOf(entry.getValue()));
    }
    return Collections.unmodifiableMap(copy);
  }
}
