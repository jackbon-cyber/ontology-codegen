package com.example.border.ontology.generator.json;

import java.util.List;
import java.util.Map;

/**
 * 确定性 JSON 序列化器。
 *
 * <p>本项目的生成物必须<b>逐字节可重现</b>：同一份本体在任意机器、任意时刻生成的
 * {@code seed.json} 与 {@code generation-manifest.json} 必须完全一致。
 * 因此这里不使用任何带时间戳或随机序的库，而是自己序列化：
 *
 * <ul>
 *   <li>换行一律用 {@code \n}（不跟随平台 —— Windows 上生成的产物必须与 Linux 上的逐字节相同）；
 *   <li>缩进固定两空格；
 *   <li>对象键保持<b>插入顺序</b>（Map 的迭代顺序），不排序 —— 排序会打乱「本体声明顺序」这一语义；
 *   <li>浮点数按 {@code Double.toString} 输出，整数按 {@code Integer.toString} 输出。
 * </ul>
 */
public final class JsonWriter {

  private JsonWriter() {}

  /** 序列化一个 JSON 值树（对象/数组/标量），末尾带一个换行。 */
  public static String write(Object value) {
    StringBuilder sb = new StringBuilder();
    writeValue(sb, value, 0);
    sb.append('\n');
    return sb.toString();
  }

  private static void writeValue(StringBuilder sb, Object value, int depth) {
    if (value == null) {
      sb.append("null");
    } else if (value instanceof Map<?, ?> map) {
      writeObject(sb, map, depth);
    } else if (value instanceof List<?> list) {
      writeArray(sb, list, depth);
    } else if (value instanceof String s) {
      writeString(sb, s);
    } else if (value instanceof Boolean b) {
      sb.append(b.booleanValue() ? "true" : "false");
    } else if (value instanceof Integer || value instanceof Long || value instanceof Short) {
      sb.append(value);
    } else if (value instanceof Double || value instanceof Float) {
      sb.append(value);
    } else {
      writeString(sb, String.valueOf(value));
    }
  }

  private static void writeObject(StringBuilder sb, Map<?, ?> map, int depth) {
    if (map.isEmpty()) {
      sb.append("{}");
      return;
    }
    sb.append("{\n");
    int index = 0;
    for (Map.Entry<?, ?> entry : map.entrySet()) {
      indent(sb, depth + 1);
      writeString(sb, String.valueOf(entry.getKey()));
      sb.append(": ");
      writeValue(sb, entry.getValue(), depth + 1);
      if (++index < map.size()) {
        sb.append(',');
      }
      sb.append('\n');
    }
    indent(sb, depth);
    sb.append('}');
  }

  private static void writeArray(StringBuilder sb, List<?> list, int depth) {
    if (list.isEmpty()) {
      sb.append("[]");
      return;
    }
    sb.append("[\n");
    for (int i = 0; i < list.size(); i++) {
      indent(sb, depth + 1);
      writeValue(sb, list.get(i), depth + 1);
      if (i < list.size() - 1) {
        sb.append(',');
      }
      sb.append('\n');
    }
    indent(sb, depth);
    sb.append(']');
  }

  private static void indent(StringBuilder sb, int depth) {
    sb.append("  ".repeat(depth));
  }

  /** 写 JSON 字符串（含引号与转义）。 */
  private static void writeString(StringBuilder sb, String value) {
    sb.append('"');
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      switch (c) {
        case '"' -> sb.append("\\\"");
        case '\\' -> sb.append("\\\\");
        case '\n' -> sb.append("\\n");
        case '\r' -> sb.append("\\r");
        case '\t' -> sb.append("\\t");
        case '\b' -> sb.append("\\b");
        case '\f' -> sb.append("\\f");
        default -> {
          if (c < 0x20) {
            sb.append(String.format("\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
        }
      }
    }
    sb.append('"');
  }
}
