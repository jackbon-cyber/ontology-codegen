package com.example.border.ontology.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 值表达式。
 *
 * <p>{@code CONST} 时 {@code literal} 有值、{@code path} 为空；
 * 其余来源 {@code path} 有值、{@code literal} 为空。{@code transform} 可为 null。
 *
 * <p>{@code literal} 保留 YAML 原始标量类型（Integer / Double / Boolean / String），
 * 不做字符串化，避免 {@code {const: 120}} 与 {@code default: 120} 语义不一致。
 *
 * <p>{@code params} 是<b>函数实参</b>，<b>只对 {@code FN} 来源有意义</b>：
 *
 * <ul>
 *   <li>键 —— 参数名，与本体里该 {@link FunctionDef} 的 {@code inputs[].name} 对应；
 *   <li>值 —— <b>嵌套的值表达式</b>。参数本身也要能求值（{@code {from: target.x}}），
 *       求值发生在函数被调用<b>之前</b>，因此函数收到的是已求值的具体值。
 * </ul>
 *
 * <p>{@code params} 缺省为空 Map，<b>永不为 null</b>，且保持 YAML 声明顺序。
 */
public record ValueExpr(
    ValueSource source, String path, Object literal, String transform, Map<String, ValueExpr> params) {

  public ValueExpr {
    // 保序：见 UpdateEffect#set 的同类说明。
    params = copyOrdered(params);
  }

  private static Map<String, ValueExpr> copyOrdered(Map<String, ValueExpr> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }
}
