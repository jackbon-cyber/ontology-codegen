package com.example.border.ontology.loader;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * 基于 SnakeYAML {@code compose} 的节点树。
 *
 * <p>SnakeYAML 的 {@code load()} 返回的是普通 Java 对象，丢失了「字段在文件中的第几行」这一信息。
 * 本体加载是严格加载（未知字段必须带行号报错），因此这里保留 {@code Node} 树：
 * 每个映射项都记住键所在的行号，从而可以在报错时给出「文件:行号」。
 *
 * <p>行号一律为 1 起始（SnakeYAML 的 {@code Mark#getLine()} 是 0 起始）。
 */
final class YamlTree {

  /** 节点种类。 */
  enum Kind {
    SCALAR,
    SEQ,
    MAP,
    NULL
  }

  /** 映射项：键、值、键所在行号（1 起始）。 */
  record Entry(String key, YamlTree value, int keyLine) {}

  private final Kind kind;
  private final String scalar;
  private final Object value;
  private final List<YamlTree> items;
  private final List<Entry> entries;
  private final int line;
  private final Path file;

  private YamlTree(
      Kind kind,
      String scalar,
      Object value,
      List<YamlTree> items,
      List<Entry> entries,
      int line,
      Path file) {
    this.kind = kind;
    this.scalar = scalar;
    this.value = value;
    this.items = items;
    this.entries = entries;
    this.line = line;
    this.file = file;
  }

  /** 解析一个 YAML 文件；文件为空时返回 {@code null}。 */
  static YamlTree parse(Path file) {
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      Node node = new Yaml().compose(reader);
      if (node == null) {
        return null;
      }
      return convert(node, file);
    } catch (java.io.IOException e) {
      throw new LoadException(file.toAbsolutePath().normalize().toString(), 0, "文件读取失败: " + e.getMessage());
    } catch (org.yaml.snakeyaml.error.MarkedYAMLException e) {
      // <b>YAML 语法错误</b>（括号没配对、缩进错位、引号未闭合……）。
      // SnakeYAML 抛的是自己的异常 —— 不拦住它，调用方拿到的就是 500 而不是
      // 「第几行有问题」。这里翻译成带行号的 LoadException。
      int line = 0;
      String problem = e.getProblem();
      if (e.getProblemMark() != null) {
        line = e.getProblemMark().getLine() + 1;
      }
      throw new LoadException(
          file.toAbsolutePath().normalize().toString(),
          line,
          "YAML 语法错误: " + (problem == null ? e.getMessage() : problem),
          e);
    }
  }

  private static YamlTree convert(Node node, Path file) {
    int line = node.getStartMark().getLine() + 1;
    if (node instanceof MappingNode mapping) {
      List<Entry> entries = new ArrayList<>();
      for (NodeTuple tuple : mapping.getValue()) {
        Node keyNode = tuple.getKeyNode();
        String key = keyNode instanceof ScalarNode scalar ? scalar.getValue() : keyNode.toString();
        int keyLine = keyNode.getStartMark().getLine() + 1;
        entries.add(new Entry(key, convert(tuple.getValueNode(), file), keyLine));
      }
      return new YamlTree(Kind.MAP, null, null, null, entries, line, file);
    }
    if (node instanceof SequenceNode sequence) {
      List<YamlTree> items = new ArrayList<>();
      for (Node child : sequence.getValue()) {
        items.add(convert(child, file));
      }
      return new YamlTree(Kind.SEQ, null, null, items, null, line, file);
    }
    if (node instanceof ScalarNode scalar) {
      if (Tag.NULL.equals(scalar.getTag())) {
        return new YamlTree(Kind.NULL, null, null, null, null, line, file);
      }
      return new YamlTree(Kind.SCALAR, scalar.getValue(), typedScalar(scalar), null, null, line, file);
    }
    throw new LoadException(
        file.toAbsolutePath().normalize().toString(),
        line,
        "不支持的 YAML 节点类型: " + node.getNodeId());
  }

  /** 按 YAML 标签把标量转成强类型值（布尔 / 整数 / 浮点 / 字符串）。 */
  private static Object typedScalar(ScalarNode scalar) {
    String raw = scalar.getValue();
    Tag tag = scalar.getTag();
    if (Tag.BOOL.equals(tag)) {
      return Boolean.parseBoolean(raw);
    }
    if (Tag.INT.equals(tag)) {
      try {
        return Integer.valueOf(raw);
      } catch (NumberFormatException ignored) {
        return raw;
      }
    }
    if (Tag.FLOAT.equals(tag)) {
      try {
        return Double.valueOf(raw);
      } catch (NumberFormatException ignored) {
        return raw;
      }
    }
    return raw;
  }

  Kind kind() {
    return kind;
  }

  String scalar() {
    return scalar;
  }

  List<YamlTree> items() {
    return items == null ? List.of() : items;
  }

  List<Entry> entries() {
    return entries == null ? List.of() : entries;
  }

  /** 本节点所在行号（1 起始）。 */
  int line() {
    return line;
  }

  Path file() {
    return file;
  }

  /** 本节点是否是映射。 */
  boolean isMap() {
    return kind == Kind.MAP;
  }

  /** 本节点是否是序列。 */
  boolean isSeq() {
    return kind == Kind.SEQ;
  }

  /** 本节点是否为显式 null。 */
  boolean isNull() {
    return kind == Kind.NULL;
  }

  /** 按键查找值节点；不存在或值为 null 时返回 {@code null}。 */
  YamlTree get(String key) {
    for (Entry entry : entries()) {
      if (entry.key().equals(key)) {
        return entry.value().isNull() ? null : entry.value();
      }
    }
    return null;
  }

  /** 标量的原始类型化取值（保留整数 / 布尔 / 字符串的区分）。 */
  Object value() {
    return value;
  }

  /** 按键查找值节点，存在且非 null 时返回 {@code true}。 */
  boolean has(String key) {
    return get(key) != null;
  }

  /** 按键查找值节点所在行号；不存在时返回本节点行号。 */
  int lineOf(String key) {
    for (Entry entry : entries()) {
      if (entry.key().equals(key)) {
        return entry.keyLine();
      }
    }
    return line;
  }
}
