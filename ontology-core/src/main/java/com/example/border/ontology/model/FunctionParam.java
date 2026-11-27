package com.example.border.ontology.model;

/**
 * 函数入参。
 *
 * <p>可空性：
 *
 * <ul>
 *   <li>{@code name} —— 必填。
 *   <li>{@code type} —— 可空（泛型参数可不指定类型）。
 *   <li>{@code defaultValue} —— 可空；保留 YAML 原始标量类型。
 * </ul>
 */
public record FunctionParam(String name, String type, Object defaultValue) {}
