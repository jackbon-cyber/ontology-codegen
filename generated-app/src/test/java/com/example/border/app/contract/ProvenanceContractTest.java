package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 契约测试 7：每个生成文件都带溯源首行 —— 源 YAML 路径、本体版本、内容哈希。
 *
 * <p><b>为什么溯源是契约而不是日志</b>：本体是唯一真源，生成物是它的投影。
 * 当线上出了问题，第一个要回答的问题是「这份代码是从哪份本体生成的、哪一版」。
 * 没有溯源首行，这个问题只能靠翻 git 历史猜 —— 而本体与生成物可能不同步提交。
 *
 * <p>因此本测试不只断言「首行存在」，还断言<b>首行里的信息是真的</b>：
 * 源文件路径确实存在、版本与当前本体一致、哈希与当前本体内容一致。
 */
class ProvenanceContractTest {

  private static final Path ONTOLOGY_DIR = Path.of("..", "ontology").toAbsolutePath().normalize();
  /** 项目根 —— 溯源首行里的 source 路径是相对项目根的（如 {@code ontology/ontology.yaml}）。 */
  private static final Path PROJECT_ROOT = ONTOLOGY_DIR.getParent();
  private static final Path GENERATED_ROOT =
      Path.of("target", "generated-sources", "generated").toAbsolutePath().normalize();

  /** 溯源首行格式：// GENERATED — source: {源路径} | ontology: {版本} | hash: {哈希} */
  private static final Pattern PROVENANCE =
      Pattern.compile(
          "^// GENERATED — source: (.+?) \\| ontology: (.+?) \\| hash: ([0-9a-f]{64})$");

  @Test
  @DisplayName("每个生成文件的首行都是合规的溯源标记")
  void everyGeneratedFileHasProvenanceHeader() throws IOException {
    List<Path> sources = generatedJavaSources();
    assertThat(sources).as("应生成出待检查的源码").isNotEmpty();

    for (Path source : sources) {
      String first = Files.readAllLines(source).get(0);
      Matcher matcher = PROVENANCE.matcher(first);
      assertThat(matcher.matches())
          .as("%s 的首行应是溯源标记，实际：%s", source.getFileName(), first)
          .isTrue();
    }
  }

  @Test
  @DisplayName("溯源首行里的源路径真实存在，版本与哈希与当前本体一致")
  void provenancePointsToRealSource() throws IOException {
    Ontology ontology = new OntologyLoader().load(ONTOLOGY_DIR);
    String expectedHash = contentHash(ONTOLOGY_DIR);

    for (Path source : generatedJavaSources()) {
      String first = Files.readAllLines(source).get(0);
      Matcher matcher = PROVENANCE.matcher(first);
      assertThat(matcher.matches()).as("%s 首行格式不合规", source.getFileName()).isTrue();

      String sourceRef = matcher.group(1);
      String version = matcher.group(2);
      String hash = matcher.group(3);

      assertThat(version)
          .as("%s 的溯源版本应与本体一致", source.getFileName())
          .isEqualTo(ontology.version());
      assertThat(hash)
          .as("%s 的溯源哈希应与当前本体内容一致", source.getFileName())
          .isEqualTo(expectedHash);

      // 源路径相对项目根解析后必须真实存在 —— 指向空气的溯源等于没有溯源。
      Path resolved = PROJECT_ROOT.resolve(sourceRef).normalize();
      assertThat(Files.isRegularFile(resolved))
          .as("%s 的溯源源文件应存在：%s", source.getFileName(), resolved)
          .isTrue();
    }
  }

  @Test
  @DisplayName("生成目录里没有游离于生成物之外的文件 —— 每个 .java 都由生成器产出")
  void noStrayFilesInGeneratedTree() throws IOException {
    List<String> names = new ArrayList<>();
    for (Path source : generatedJavaSources()) {
      names.add(source.getFileName().toString());
    }
    assertThat(names).as("生成目录不应为空").isNotEmpty();
    // 每个生成文件都必须在首行声明自己是生成物 —— 手写文件混进生成目录会让
    // 「下一次生成会不会覆盖它」变成一个说不清的问题。
    for (Path source : generatedJavaSources()) {
      String first = Files.readAllLines(source).get(0);
      assertThat(first)
          .as("%s 应声明自己是生成物", source.getFileName())
          .startsWith("// GENERATED");
    }
  }

  /**
   * 本体内容哈希 —— 与生成器 {@code GeneratorContext.computeContentHash} 的算法一致。
   *
   * <p><b>为什么在测试里重算而不是引用生成器</b>：generated-app 是<b>消费</b>生成物的模块，
   * 不应依赖生成器模块（那会把「生成物依赖生成器」变成循环依赖）。
   * 这里重算是刻意的 —— 哈希算法写死在两处，任何一边改动都会让本测试失败，
   * 这正是要的效果。
   */
  private String contentHash(Path root) throws IOException {
    List<Path> files;
    try (Stream<Path> stream = Files.walk(root)) {
      files =
          stream
              .filter(Files::isRegularFile)
              .filter(p -> {
                String name = p.getFileName().toString();
                return name.endsWith(".yaml") || name.endsWith(".yml");
              })
              .sorted(Comparator.comparing(p -> root.relativize(p).toString().replace('\\', '/')))
              .toList();
    }
    MessageDigest digest;
    try {
      digest = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
    for (Path file : files) {
      digest.update(Files.readAllBytes(file));
    }
    return HexFormat.of().formatHex(digest.digest());
  }

  /** 收集生成目录下的全部 Java 源文件。 */
  private List<Path> generatedJavaSources() throws IOException {
    if (!Files.isDirectory(GENERATED_ROOT)) {
      return List.of();
    }
    List<Path> result = new ArrayList<>();
    try (var stream = Files.walk(GENERATED_ROOT)) {
      stream
          .filter(p -> p.getFileName().toString().endsWith(".java"))
          .sorted()
          .forEach(result::add);
    }
    return result;
  }
}
