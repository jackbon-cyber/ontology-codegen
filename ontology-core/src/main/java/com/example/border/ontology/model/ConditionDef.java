package com.example.border.ontology.model;

import java.util.List;

/**
 * 分支条件。
 *
 * <p>可空性：
 *
 * <ul>
 *   <li>{@code operator} —— 必填。取值见 {@link #ALLOWED_OPERATORS}。
 *   <li>{@code value} —— {@code equals} / {@code notEquals} / {@code in} 时必填（保留 YAML 原始标量类型）；
 *       {@code exists} 时为布尔值（{@code exists: true} / {@code exists: false}）。
 * </ul>
 */
public record ConditionDef(String operator, Object value) {

  /** 支持的操作符。 */
  public static final List<String> ALLOWED_OPERATORS =
      List.of("equals", "notEquals", "in", "exists");
}
