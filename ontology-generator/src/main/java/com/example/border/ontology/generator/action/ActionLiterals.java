package com.example.border.ontology.generator.action;

import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 生成代码里的 Java 字面量渲染工具。
 *
 * <p>Action 层的三个模板（副作用应用器 / 分支路由器 / 事件发布器）都要把本体里的
 * 值表达式（{@link ValueExpr}）落成生成代码里的字面量，因此字面量渲染规则<b>必须只有一处</b> ——
 * 三处各写一遍必然漂移，而漂移的后果是「生成物与本体声明对不上」，这是最难在运行期发现的缺陷。
 *
 * <p><b>字面量的类型保真</b>：本体的 {@code const} 保留 YAML 原始标量类型
 * （{@code Integer} / {@code Double} / {@code Boolean} / {@code String}），
 * 渲染时同样不字符串化 —— 否则 {@code {const: 120}} 与 {@code {const: "120"}}
 * 在生成物里会变得无法区分，而它们在本体里本就是两个不同的值。
 */
final class ActionLiterals {

  private ActionLiterals() {}

  /** 任意值的 Java 字面量文本。 */
  static String literal(Object value) {
    if (value == null) {
      return "null";
    }
    if (value instanceof String text) {
      return "\"" + escape(text) + "\"";
    }
    if (value instanceof Boolean || value instanceof Number) {
      return String.valueOf(value);
    }
    if (value instanceof List<?> items) {
      List<String> parts = new ArrayList<>();
      for (Object item : items) {
        parts.add(literal(item));
      }
      return "List.of(" + String.join(", ", parts) + ")";
    }
    if (value instanceof Map<?, ?> map) {
      List<String> parts = new ArrayList<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        parts.add(literal(String.valueOf(entry.getKey())) + ", " + literal(entry.getValue()));
      }
      return "Map.of(" + String.join(", ", parts) + ")";
    }
    return "\"" + escape(String.valueOf(value)) + "\"";
  }

  /** 字符串列表字面量。 */
  static String stringList(List<String> values) {
    if (values == null || values.isEmpty()) {
      return "List.of()";
    }
    List<String> parts = new ArrayList<>();
    for (String value : values) {
      parts.add("\"" + escape(value) + "\"");
    }
    return "List.of(" + String.join(", ", parts) + ")";
  }

  /**
   * 值表达式的 Java 字面量。
   *
   * <p>渲染成契约层的 {@code ValueExpr} 记录构造调用 —— 生成代码因此<b>直接复用</b>
   * 契约层的求值器，而不是自己再实现一套表达式语义。
   */
  static String valueExpr(ValueExpr expr) {
    if (expr == null) {
      return "new ValueExpr(ValueSource.CONST, null, null, null, Map.of())";
    }
    ValueSource source = expr.source();
    String sourceName = source == null ? "CONST" : source.name();
    String path = expr.path() == null ? "null" : "\"" + escape(expr.path()) + "\"";
    String literal = literal(expr.literal());
    String transform = expr.transform() == null ? "null" : "\"" + escape(expr.transform()) + "\"";
    String params = valueExprMap(expr.params());
    return "new ValueExpr(ValueSource."
        + sourceName
        + ", "
        + path
        + ", "
        + literal
        + ", "
        + transform
        + ", "
        + params
        + ")";
  }

  /** 值表达式映射的 Java 字面量。 */
  static String valueExprMap(Map<String, ValueExpr> exprs) {
    if (exprs == null || exprs.isEmpty()) {
      return "Map.of()";
    }
    List<String> parts = new ArrayList<>();
    for (Map.Entry<String, ValueExpr> entry : exprs.entrySet()) {
      parts.add("\"" + escape(entry.getKey()) + "\", " + valueExpr(entry.getValue()));
    }
    return "Map.of(" + String.join(", ", parts) + ")";
  }

  /** 转义字符串字面量中的引号与反斜杠。 */
  static String escape(String text) {
    if (text == null) {
      return "";
    }
    return text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
  }
}
