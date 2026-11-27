package com.example.border.ontology.generator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 生成物的溯源标记写入器。
 *
 * <p>每个生成文件的第一行固定为：
 *
 * <pre>{@code // GENERATED — source: ontology/object-types/vessel.yaml | ontology: 0.1.0 | hash: <sha256>}</pre>
 *
 * <p>三要素（源 YAML 路径、本体版本、本体内容哈希）缺一不可 —— 少了任何一项，
 * 读者就无法判断生成物是否与当前本体同步。
 */
public final class ProvenanceWriter {

  private ProvenanceWriter() {}

  /**
   * 构造溯源首行（不含行尾换行）。
   *
   * @param sourceYamlPath 源 YAML 的溯源路径（如 {@code ontology/object-types/vessel.yaml}）
   * @param ontologyVersion 本体版本号
   * @param contentHash 本体内容哈希
   */
  public static String headerLine(
      String sourceYamlPath, String ontologyVersion, String contentHash) {
    return "// GENERATED — source: "
        + sourceYamlPath
        + " | ontology: "
        + ontologyVersion
        + " | hash: "
        + contentHash;
  }

  /**
   * 构造溯源首行，注释前缀按文件类型选取。
   *
   * <p>Java 用 {@code //}，其余（如 {@code openapi.yaml}）用 {@code #} ——
   * 否则 YAML 文件的第一行不是合法 YAML，契约就解析不了。
   */
  public static String headerLineFor(
      Path file, String sourceYamlPath, String ontologyVersion, String contentHash) {
    String body = headerLine(sourceYamlPath, ontologyVersion, contentHash);
    // headerLine 以 "// " 开头；剥掉这三字符，换成目标文件类型的注释前缀。
    return commentPrefix(file) + body.substring(3);
  }

  /** 该文件类型使用的行注释前缀。 */
  public static String commentPrefix(Path file) {
    String name = file.getFileName().toString().toLowerCase();
    if (name.endsWith(".java") || name.endsWith(".kt") || name.endsWith(".groovy")) {
      return "// ";
    }
    // SQL 用 `--` —— `#` 不是标准 SQL 的行注释（PostgreSQL / Flyway 都不认）。
    if (name.endsWith(".sql")) {
      return "-- ";
    }
    return "# ";
  }

  /**
   * 把溯源首行写入文件（覆盖写）。
   *
   * @param file 目标文件
   * @param sourceYamlPath 源 YAML 的溯源路径
   * @param ontologyVersion 本体版本号
   * @param contentHash 本体内容哈希
   */
  public static void writeHeader(
      Path file, String sourceYamlPath, String ontologyVersion, String contentHash) {
    String content =
        headerLineFor(file, sourceYamlPath, ontologyVersion, contentHash) + System.lineSeparator();
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(
          file,
          content,
          StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          StandardOpenOption.TRUNCATE_EXISTING,
          StandardOpenOption.WRITE);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // ------------------------------------------------------------------
  // 路径工具
  // ------------------------------------------------------------------

  /** 是否是 YAML 文件（{@code .yaml} / {@code .yml}）。 */
  public static boolean isYaml(Path file) {
    String name = file.getFileName().toString().toLowerCase();
    return name.endsWith(".yaml") || name.endsWith(".yml");
  }

  /** 转成 POSIX 分隔符，保证跨机器一致。 */
  public static String toPosix(Path path) {
    return path.toString().replace('\\', '/');
  }

  /**
   * 本体目录的「溯源前缀」。
   *
   * <p>取本体目录自身的目录名（如 {@code ontology}），拼在相对路径前，
   * 让溯源路径既能定位到仓库内的位置，又不泄露本机绝对路径。
   */
  public static String ontologyPrefix(Path ontologyDir) {
    Path abs = ontologyDir.toAbsolutePath().normalize();
    Path name = abs.getFileName();
    return name == null ? "ontology" : name.toString();
  }

  /**
   * 把「相对本体目录的源文件路径」转成溯源路径。
   *
   * <p>{@code object-types/vessel.yaml} → {@code ontology/object-types/vessel.yaml}。
   */
  public static String provenancePath(Path ontologyDir, String relativeSource) {
    if (relativeSource == null || relativeSource.isEmpty()) {
      return ontologyPrefix(ontologyDir) + "/ontology.yaml";
    }
    String posix = toPosix(Path.of(relativeSource));
    if (posix.startsWith(ontologyPrefix(ontologyDir) + "/")) {
      return posix;
    }
    return ontologyPrefix(ontologyDir) + "/" + posix;
  }

  /** 本体描述文件（{@code ontology.yaml}）的溯源路径。 */
  public static String descriptorSourcePath(Path ontologyDir) {
    return provenancePath(ontologyDir, "ontology.yaml");
  }
}
