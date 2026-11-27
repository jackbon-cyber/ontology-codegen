package com.example.border.ontology.generator.manifest;

import com.example.border.ontology.generator.Generator;
import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.json.JsonWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 生成物溯源清单生成器。
 *
 * <p>产出 {@code generation-manifest.json}，逐个文件记录：相对 {@code outputRoot} 的路径、
 * 生成器名、源 YAML（相对本体目录的路径）、本体版本与内容哈希。
 *
 * <p>清单本身<b>不写溯源首行</b> —— 它是 JSON，首行必须是 {@code {}  才可被解析。
 * 溯源信息以清单自身的字段（{@code ontologyVersion} / {@code contentHash}）承载。
 */
public final class ManifestGenerator implements Generator {

  /** 产物相对 {@code outputRoot} 的路径。 */
  public static final String RELATIVE_PATH = "generation-manifest.json";

  @Override
  public String name() {
    return "manifest";
  }

  @Override
  public void generate(GeneratorContext ctx) throws IOException {
    String json = render(ctx);
    Path target = ctx.outputRoot().resolve(RELATIVE_PATH);
    Files.createDirectories(target.getParent());
    Files.writeString(
        target,
        json,
        StandardCharsets.UTF_8,
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE);
  }

  /** 渲染清单 JSON。 */
  public String render(GeneratorContext ctx) {
    Map<String, Object> root = new LinkedHashMap<>();
    root.put("ontologyVersion", ctx.ontologyVersion());
    root.put("contentHash", ctx.contentHash());

    List<Map<String, Object>> files = new ArrayList<>();
    for (Path file : listFiles(ctx.outputRoot())) {
      String relative = relativeOf(ctx.outputRoot(), file);
      files.add(entry(ctx, relative));
    }
    // 清单自身也必须列进去 —— 它是生成物的一部分。
    // 首次生成时清单文件尚不存在（render 先于写盘），因此显式补一条。
    if (files.stream().noneMatch(e -> RELATIVE_PATH.equals(e.get("file")))) {
      files.add(entry(ctx, RELATIVE_PATH));
    }
    files.sort(Comparator.comparing(e -> (String) e.get("file")));
    root.put("files", files);

    return JsonWriter.write(root);
  }

  /** 一条清单记录。 */
  private static Map<String, Object> entry(GeneratorContext ctx, String relative) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("file", relative);
    entry.put("generator", generatorOf(relative));
    entry.put("sourceYaml", sourceYamlOf(ctx, relative));
    entry.put("ontologyVersion", ctx.ontologyVersion());
    entry.put("contentHash", ctx.contentHash());
    return entry;
  }

  /** 输出目录下的全部文件，按相对路径排序。 */
  private static List<Path> listFiles(Path root) {
    List<Path> result = new ArrayList<>();
    if (!Files.isDirectory(root)) {
      return result;
    }
    try (var stream = Files.walk(root)) {
      stream.filter(Files::isRegularFile).forEach(result::add);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    result.sort(Comparator.comparing(p -> relativeOf(root, p)));
    return result;
  }

  /** 相对输出根目录的 POSIX 路径。 */
  private static String relativeOf(Path root, Path file) {
    return root.relativize(file).toString().replace('\\', '/');
  }

  /**
   * 由产物路径推断生成器名。
   *
   * <p>路径是唯一的判据 —— 生成器之间不共享注册表，避免为了记录归属而引入额外的耦合。
   */
  static String generatorOf(String relativePath) {
    if (relativePath.startsWith("db/migration/")) {
      return "migration";
    }
    if (relativePath.startsWith("seed/")) {
      return "seed";
    }
    if (relativePath.equals(RELATIVE_PATH)) {
      return "manifest";
    }
    if (relativePath.endsWith("openapi.yaml")) {
      return "openapi";
    }
    if (relativePath.endsWith(".java")) {
      return "spring";
    }
    return "unknown";
  }

  /**
   * 产物的源 YAML 路径。
   *
   * <p>单源产物给一个字符串；多源产物（迁移脚本涵盖全部对象类型与关系）给数组 ——
   * 简报的字段约定是「源 YAML 相对路径，多个则给数组」。
   */
  static Object sourceYamlOf(GeneratorContext ctx, String relativePath) {
    if (relativePath.startsWith("db/migration/")) {
      // 迁移脚本涵盖全部对象类型、关系与共享属性 —— 源 YAML 是数组。
      return allSourceYaml(ctx);
    }
    if (relativePath.startsWith("seed/")) {
      // 种子来自单一的种子文件。
      return ctx.provenancePath("seed/seed.yaml");
    }
    if (relativePath.equals(RELATIVE_PATH)) {
      return ctx.descriptorSourcePath();
    }
    if (relativePath.endsWith(".java")) {
      return sourceOfJavaFile(ctx, relativePath);
    }
    return ctx.descriptorSourcePath();
  }

  /**
   * 由生成的 Java 源文件反查其源 YAML。
   *
   * <p>生成物首行的溯源标记里已写了源 YAML 路径 —— 直接读回来，不再重复推断。
   */
  private static Object sourceOfJavaFile(GeneratorContext ctx, String relativePath) {
    Path file = ctx.outputRoot().resolve(relativePath);
    try {
      List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
      if (lines.isEmpty()) {
        return ctx.descriptorSourcePath();
      }
      String header = lines.get(0);
      int index = header.indexOf("source: ");
      if (index < 0) {
        return ctx.descriptorSourcePath();
      }
      String rest = header.substring(index + "source: ".length());
      int bar = rest.indexOf(" |");
      return bar < 0 ? rest.trim() : rest.substring(0, bar).trim();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** 本体的全部源 YAML 路径（去重保序）。 */
  static List<String> allSourceYaml(GeneratorContext ctx) {
    Map<String, Boolean> seen = new LinkedHashMap<>();
    for (var def : ctx.ontology().objectTypes().values()) {
      seen.put(ctx.provenancePath(def.sourceFile()), Boolean.TRUE);
    }
    for (var link : ctx.ontology().linkTypes().values()) {
      seen.put(ctx.provenancePath(link.sourceFile()), Boolean.TRUE);
    }
    for (var property : ctx.ontology().sharedProperties().values()) {
      seen.put(ctx.provenancePath(property.sourceFile()), Boolean.TRUE);
    }
    seen.put(ctx.descriptorSourcePath(), Boolean.TRUE);
    return new ArrayList<>(seen.keySet());
  }
}
