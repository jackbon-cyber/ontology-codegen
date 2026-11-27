package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;

/**
 * JSON 编解码模板。
 *
 * <p>产出 {@code ActionJsonCodec} —— 生成物侧的<b>规范化</b> JSON 序列化与 SHA-256 摘要。
 *
 * <p><b>为什么自己写而不用 Jackson</b>：本项目<b>不引入新依赖</b>，
 * 而生成物需要三件 Jackson 之外也能做的事：
 *
 * <ol>
 *   <li><b>规范化</b>（键排序）—— 幂等键的请求体哈希必须<b>确定且稳定</b>：
 *       同样的请求体必须得到同样的哈希，否则「同键同体」会被误判成「同键异体」。
 *       {@code Map} 的默认哈希与遍历顺序都不稳定，不能直接用；
 *   <li><b>摘要</b> —— SHA-256 十六进制小写；
 *   <li><b>回读</b> —— 幂等命中时要返回「首次的结果」，因此要能把落库的 JSON 读回来。
 * </ol>
 *
 * <p><b>规范化的确切含义</b>：对象的键按<b>字符串升序</b>排列后再序列化；
 * 数组保持<b>原顺序</b>（顺序是语义，不能重排）；
 * 数字按 {@code String.valueOf} 输出（同一请求体两次序列化必然一致）。
 */
public final class ActionJsonTemplate {

  private ActionJsonTemplate() {}

  /** 渲染 JSON 编解码器源码（不含溯源首行）。 */
  public static String render() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("java.nio.charset.StandardCharsets");
    imports.add("java.security.MessageDigest");
    imports.add("java.security.NoSuchAlgorithmException");
    imports.add("java.util.ArrayList");
    imports.add("java.util.Collections");
    imports.add("java.util.HexFormat");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("java.util.TreeMap");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * Action 侧的 JSON 编解码器。\n");
    body.append(" *\n");
    body.append(" * <p><b>规范化</b>是这里存在的唯一理由：幂等键的请求体哈希必须确定且稳定 ——\n");
    body.append(" * 同样的请求体必须得到同样的哈希，否则「同键同体」会被误判成「同键异体」。\n");
    body.append(" * 因此对象的键按字符串升序排列后再序列化；数组保持原顺序（顺序是语义）。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public final class ActionJsonCodec {\n\n");
    body.append("  private ActionJsonCodec() {}\n\n");

    // ---- 规范化写入 ----
    body.append("  /**\n");
    body.append("   * 序列化为<b>规范化</b>的 JSON 文本。\n");
    body.append("   *\n");
    body.append("   * @param value 待序列化的值；支持 Map / 集合 / 数组 / 标量\n");
    body.append("   * @return 规范化后的 JSON 文本\n");
    body.append("   */\n");
    body.append("  public static String writeCanonical(Object value) {\n");
    body.append("    StringBuilder out = new StringBuilder();\n");
    body.append("    write(value, out);\n");
    body.append("    return out.toString();\n");
    body.append("  }\n\n");

    body.append("  /** 递归写入一个值。 */\n");
    body.append("  private static void write(Object value, StringBuilder out) {\n");
    body.append("    if (value == null) {\n");
    body.append("      out.append(\"null\");\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    if (value instanceof String text) {\n");
    body.append("      writeString(text, out);\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    if (value instanceof Boolean flag) {\n");
    body.append("      out.append(flag ? \"true\" : \"false\");\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    if (value instanceof Number number) {\n");
    body.append("      out.append(String.valueOf(number));\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    if (value instanceof Map<?, ?> map) {\n");
    body.append("      writeObject(map, out);\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    if (value instanceof Iterable<?> items) {\n");
    body.append("      writeArray(items, out);\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    if (value.getClass().isArray()) {\n");
    body.append("      writeArray(ArrayItems.of(value), out);\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    writeString(String.valueOf(value), out);\n");
    body.append("  }\n\n");

    body.append("  /** 写对象：键按字符串升序排列。 */\n");
    body.append("  private static void writeObject(Map<?, ?> map, StringBuilder out) {\n");
    body.append("    TreeMap<String, Object> sorted = new TreeMap<>();\n");
    body.append("    for (Map.Entry<?, ?> entry : map.entrySet()) {\n");
    body.append("      sorted.put(String.valueOf(entry.getKey()), entry.getValue());\n");
    body.append("    }\n");
    body.append("    List<String> keys = new ArrayList<>(sorted.keySet());\n");
    body.append("    Collections.sort(keys);\n");
    body.append("    out.append('{');\n");
    body.append("    for (int i = 0; i < keys.size(); i++) {\n");
    body.append("      if (i > 0) {\n");
    body.append("        out.append(',');\n");
    body.append("      }\n");
    body.append("      writeString(keys.get(i), out);\n");
    body.append("      out.append(':');\n");
    body.append("      write(sorted.get(keys.get(i)), out);\n");
    body.append("    }\n");
    body.append("    out.append('}');\n");
    body.append("  }\n\n");

    body.append("  /** 写数组：保持原顺序。 */\n");
    body.append("  private static void writeArray(Iterable<?> items, StringBuilder out) {\n");
    body.append("    out.append('[');\n");
    body.append("    boolean first = true;\n");
    body.append("    for (Object item : items) {\n");
    body.append("      if (!first) {\n");
    body.append("        out.append(',');\n");
    body.append("      }\n");
    body.append("      first = false;\n");
    body.append("      write(item, out);\n");
    body.append("    }\n");
    body.append("    out.append(']');\n");
    body.append("  }\n\n");

    body.append("  /** 写字符串（含转义）。 */\n");
    body.append("  private static void writeString(String text, StringBuilder out) {\n");
    body.append("    out.append('\"');\n");
    body.append("    for (int i = 0; i < text.length(); i++) {\n");
    body.append("      char c = text.charAt(i);\n");
    body.append("      switch (c) {\n");
    body.append("        case '\"' -> out.append(\"\\\\\\\"\");\n");
    body.append("        case '\\\\' -> out.append(\"\\\\\\\\\");\n");
    body.append("        case '\\n' -> out.append(\"\\\\n\");\n");
    body.append("        case '\\r' -> out.append(\"\\\\r\");\n");
    body.append("        case '\\t' -> out.append(\"\\\\t\");\n");
    body.append("        case '\\b' -> out.append(\"\\\\b\");\n");
    body.append("        case '\\f' -> out.append(\"\\\\f\");\n");
    body.append("        default -> {\n");
    body.append("          if (c < 0x20) {\n");
    body.append("            out.append(String.format(\"\\\\u%04x\", (int) c));\n");
    body.append("          } else {\n");
    body.append("            out.append(c);\n");
    body.append("          }\n");
    body.append("        }\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("    out.append('\"');\n");
    body.append("  }\n\n");

    // ---- 摘要 ----
    body.append("  /**\n");
    body.append("   * 计算文本的 SHA-256 摘要（十六进制小写）。\n");
    body.append("   *\n");
    body.append("   * @param text 待摘要的文本\n");
    body.append("   * @return 64 位十六进制小写摘要\n");
    body.append("   */\n");
    body.append("  public static String sha256(String text) {\n");
    body.append("    try {\n");
    body.append("      MessageDigest digest = MessageDigest.getInstance(\"SHA-256\");\n");
    body.append("      byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));\n");
    body.append("      return HexFormat.of().formatHex(bytes);\n");
    body.append("    } catch (NoSuchAlgorithmException e) {\n");
    body.append("      throw new IllegalStateException(\"SHA-256 不可用\", e);\n");
    body.append("    }\n");
    body.append("  }\n\n");

    // ---- 回读 ----
    body.append("  /**\n");
    body.append("   * 解析 JSON 文本。\n");
    body.append("   *\n");
    body.append("   * <p>对象解析为 {@code Map<String, Object>}，数组解析为 {@code List<Object>}，\n");
    body.append("   * 数字按「整型则 Long、否则 Double」解析 —— 足够表达幂等结果回读的需要。\n");
    body.append("   *\n");
    body.append("   * @param text JSON 文本\n");
    body.append("   * @return 解析出的值；文本为空时返回 {@code null}\n");
    body.append("   */\n");
    body.append("  public static Object parse(String text) {\n");
    body.append("    if (text == null || text.isBlank()) {\n");
    body.append("      return null;\n");
    body.append("    }\n");
    body.append("    Parser parser = new Parser(text);\n");
    body.append("    parser.skipWhitespace();\n");
    body.append("    return parser.readValue();\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 解析 JSON 对象文本。\n");
    body.append("   *\n");
    body.append("   * <p>幂等结果与提案参数都以 JSON 对象落库，因此回读时直接取对象 —���\n");
    body.append("   * 取不到对象时返回空 Map（而不是 {@code null}），调用方不必判空。\n");
    body.append("   *\n");
    body.append("   * @param text JSON 文本\n");
    body.append("   * @return 解析出的对象；文本为空或不是对象时返回空 Map\n");
    body.append("   */\n");
    body.append("  @SuppressWarnings(\"unchecked\")\n");
    body.append("  public static Map<String, Object> readObject(String text) {\n");
    body.append("    Object parsed = parse(text);\n");
    body.append("    if (parsed instanceof Map<?, ?> map) {\n");
    body.append("      return (Map<String, Object>) map;\n");
    body.append("    }\n");
    body.append("    return Map.of();\n");
    body.append("  }\n\n");

    body.append("  /** 极简 JSON 解析器 —— 只服务于本模块落库结果的回读。 */\n");
    body.append("  private static final class Parser {\n\n");
    body.append("    private final String text;\n");
    body.append("    private int index;\n\n");
    body.append("    Parser(String text) {\n");
    body.append("      this.text = text;\n");
    body.append("    }\n\n");
    body.append("    void skipWhitespace() {\n");
    body.append("      while (index < text.length() && Character.isWhitespace(text.charAt(index))) {\n");
    body.append("        index++;\n");
    body.append("      }\n");
    body.append("    }\n\n");
    body.append("    Object readValue() {\n");
    body.append("      skipWhitespace();\n");
    body.append("      if (index >= text.length()) {\n");
    body.append("        throw new IllegalArgumentException(\"JSON 文本意外结束\");\n");
    body.append("      }\n");
    body.append("      char c = text.charAt(index);\n");
    body.append("      return switch (c) {\n");
    body.append("        case '{' -> readObject();\n");
    body.append("        case '[' -> readArray();\n");
    body.append("        case '\"' -> readString();\n");
    body.append("        case 't' -> readLiteral(\"true\", Boolean.TRUE);\n");
    body.append("        case 'f' -> readLiteral(\"false\", Boolean.FALSE);\n");
    body.append("        case 'n' -> readLiteral(\"null\", null);\n");
    body.append("        default -> readNumber();\n");
    body.append("      };\n");
    body.append("    }\n\n");
    body.append("    Map<String, Object> readObject() {\n");
    body.append("      Map<String, Object> result = new LinkedHashMap<>();\n");
    body.append("      index++;\n");
    body.append("      skipWhitespace();\n");
    body.append("      if (index < text.length() && text.charAt(index) == '}') {\n");
    body.append("        index++;\n");
    body.append("        return result;\n");
    body.append("      }\n");
    body.append("      while (true) {\n");
    body.append("        skipWhitespace();\n");
    body.append("        String key = readString();\n");
    body.append("        skipWhitespace();\n");
    body.append("        if (index >= text.length() || text.charAt(index) != ':') {\n");
    body.append("          throw new IllegalArgumentException(\"JSON 对象缺少冒号\");\n");
    body.append("        }\n");
    body.append("        index++;\n");
    body.append("        result.put(key, readValue());\n");
    body.append("        skipWhitespace();\n");
    body.append("        if (index >= text.length()) {\n");
    body.append("          throw new IllegalArgumentException(\"JSON 对象未闭合\");\n");
    body.append("        }\n");
    body.append("        char c = text.charAt(index++);\n");
    body.append("        if (c == '}') {\n");
    body.append("          return result;\n");
    body.append("        }\n");
    body.append("        if (c != ',') {\n");
    body.append("          throw new IllegalArgumentException(\"JSON 对象出现意外字符: \" + c);\n");
    body.append("        }\n");
    body.append("      }\n");
    body.append("    }\n\n");
    body.append("    List<Object> readArray() {\n");
    body.append("      List<Object> result = new ArrayList<>();\n");
    body.append("      index++;\n");
    body.append("      skipWhitespace();\n");
    body.append("      if (index < text.length() && text.charAt(index) == ']') {\n");
    body.append("        index++;\n");
    body.append("        return result;\n");
    body.append("      }\n");
    body.append("      while (true) {\n");
    body.append("        result.add(readValue());\n");
    body.append("        skipWhitespace();\n");
    body.append("        if (index >= text.length()) {\n");
    body.append("          throw new IllegalArgumentException(\"JSON 数组未闭合\");\n");
    body.append("        }\n");
    body.append("        char c = text.charAt(index++);\n");
    body.append("        if (c == ']') {\n");
    body.append("          return result;\n");
    body.append("        }\n");
    body.append("        if (c != ',') {\n");
    body.append("          throw new IllegalArgumentException(\"JSON 数组出现意外字符: \" + c);\n");
    body.append("        }\n");
    body.append("      }\n");
    body.append("    }\n\n");
    body.append("    String readString() {\n");
    body.append("      if (index >= text.length() || text.charAt(index) != '\"') {\n");
    body.append("        throw new IllegalArgumentException(\"JSON 字符串必须以引号开头\");\n");
    body.append("      }\n");
    body.append("      index++;\n");
    body.append("      StringBuilder out = new StringBuilder();\n");
    body.append("      while (index < text.length()) {\n");
    body.append("        char c = text.charAt(index++);\n");
    body.append("        if (c == '\"') {\n");
    body.append("          return out.toString();\n");
    body.append("        }\n");
    body.append("        if (c != '\\\\') {\n");
    body.append("          out.append(c);\n");
    body.append("          continue;\n");
    body.append("        }\n");
    body.append("        if (index >= text.length()) {\n");
    body.append("          break;\n");
    body.append("        }\n");
    body.append("        char escaped = text.charAt(index++);\n");
    body.append("        switch (escaped) {\n");
    body.append("          case '\"' -> out.append('\"');\n");
    body.append("          case '\\\\' -> out.append('\\\\');\n");
    body.append("          case '/' -> out.append('/');\n");
    body.append("          case 'n' -> out.append('\\n');\n");
    body.append("          case 'r' -> out.append('\\r');\n");
    body.append("          case 't' -> out.append('\\t');\n");
    body.append("          case 'b' -> out.append('\\b');\n");
    body.append("          case 'f' -> out.append('\\f');\n");
    body.append("          case 'u' -> {\n");
    body.append("            if (index + 4 > text.length()) {\n");
    body.append("              throw new IllegalArgumentException(\"JSON 的 Unicode 转义不完整\");\n");
    body.append("            }\n");
    body.append("            out.append((char) Integer.parseInt(text.substring(index, index + 4), 16));\n");
    body.append("            index += 4;\n");
    body.append("          }\n");
    body.append("          default -> out.append(escaped);\n");
    body.append("        }\n");
    body.append("      }\n");
    body.append("      throw new IllegalArgumentException(\"JSON 字符串未闭合\");\n");
    body.append("    }\n\n");
    body.append("    Object readLiteral(String literal, Object value) {\n");
    body.append("      if (!text.startsWith(literal, index)) {\n");
    body.append("        throw new IllegalArgumentException(\"JSON 字面量非法: \" + literal);\n");
    body.append("      }\n");
    body.append("      index += literal.length();\n");
    body.append("      return value;\n");
    body.append("    }\n\n");
    body.append("    Object readNumber() {\n");
    body.append("      int start = index;\n");
    body.append("      boolean decimal = false;\n");
    body.append("      while (index < text.length()) {\n");
    body.append("        char c = text.charAt(index);\n");
    body.append("        if (c == '-' || c == '+' || (c >= '0' && c <= '9')) {\n");
    body.append("          index++;\n");
    body.append("          continue;\n");
    body.append("        }\n");
    body.append("        if (c == '.' || c == 'e' || c == 'E') {\n");
    body.append("          decimal = true;\n");
    body.append("          index++;\n");
    body.append("          continue;\n");
    body.append("        }\n");
    body.append("        break;\n");
    body.append("      }\n");
    body.append("      String literal = text.substring(start, index);\n");
    body.append("      if (literal.isEmpty()) {\n");
    body.append("        throw new IllegalArgumentException(\"JSON 数值非法\");\n");
    body.append("      }\n");
    body.append("      if (decimal) {\n");
    body.append("        return Double.valueOf(literal);\n");
    body.append("      }\n");
    body.append("      try {\n");
    body.append("        return Long.valueOf(literal);\n");
    body.append("      } catch (NumberFormatException e) {\n");
    body.append("        return Double.valueOf(literal);\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 数组元素的视图 —— 供 {@code write} 处理对象数组与基本类型数组。\n");
    body.append("   *\n");
    body.append("   * <p>基本类型数组（{@code int[]} 等）不能直接强转成 {@code Object[]}，\n");
    body.append("   * 因此统一用反射按元素取箱。\n");
    body.append("   */\n");
    body.append("  private static final class ArrayItems {\n\n");
    body.append("    private ArrayItems() {}\n\n");
    body.append("    static List<Object> of(Object array) {\n");
    body.append("      int length = java.lang.reflect.Array.getLength(array);\n");
    body.append("      List<Object> items = new ArrayList<>(length);\n");
    body.append("      for (int i = 0; i < length; i++) {\n");
    body.append("        items.add(java.lang.reflect.Array.get(array, i));\n");
    body.append("      }\n");
    body.append("      return items;\n");
    body.append("    }\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }
}
