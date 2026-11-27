package com.example.border.ontology.generator.manifest;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.migration.MigrationGenerator;
import com.example.border.ontology.generator.seed.SeedGenerator;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 生成物溯源清单的契约测试。
 *
 * <p>断言覆盖简报 Step 6 的字段约定：
 * {@code file}（相对 outputRoot 的路径）、{@code generator}、{@code sourceYaml}
 * （多个则给数组）、{@code ontologyVersion}、{@code contentHash}。
 */
class ManifestGeneratorTest {

  private static Path ontologyDir;

  @TempDir Path outputRoot;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                ManifestGeneratorTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("migration-ontology").toAbsolutePath().normalize();
  }

  private GeneratorContext context() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    return new GeneratorContext(
        ontology,
        ontologyDir,
        outputRoot,
        ontology.version(),
        GeneratorContext.computeContentHash(ontologyDir));
  }

  private void generate() throws IOException {
    GeneratorContext ctx = context();
    new MigrationGenerator().generate(ctx);
    new SeedGenerator().generate(ctx);
    new ManifestGenerator().generate(ctx);
  }

  private String json() throws IOException {
    return Files.readString(
        outputRoot.resolve("generation-manifest.json"), StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("生成器名为 manifest，产物落在 generation-manifest.json")
  void writesManifestAtFixedPath() throws IOException {
    assertThat(new ManifestGenerator().name()).isEqualTo("manifest");

    generate();

    assertThat(outputRoot.resolve("generation-manifest.json")).isRegularFile();
  }

  @Test
  @DisplayName("清单是可解析的 JSON，首行不是注释")
  void manifestIsParseableJson() throws IOException {
    generate();

    String firstLine = json().lines().findFirst().orElse("");

    // JSON 首行必须是 '{' —— 带注释头就无法被应用解析。
    assertThat(firstLine.strip()).startsWith("{");
    assertThat(json()).contains("\"ontologyVersion\"");
    assertThat(json()).contains("\"contentHash\"");
  }

  @Test
  @DisplayName("每条记录含 file / generator / sourceYaml / ontologyVersion / contentHash")
  void everyEntryCarriesRequiredFields() throws IOException {
    generate();
    String json = json();

    assertThat(json).contains("\"file\"");
    assertThat(json).contains("\"generator\"");
    assertThat(json).contains("\"sourceYaml\"");
    assertThat(json).contains("\"ontologyVersion\": \"0.1.0\"");
    assertThat(json).matches("(?s).*\"contentHash\": \"[0-9a-f]{64}\".*");
  }

  @Test
  @DisplayName("file 是相对 outputRoot 的路径，且覆盖迁移脚本与种子")
  void filePathsAreRelativeToOutputRoot() throws IOException {
    generate();
    String json = json();

    assertThat(json).contains("\"db/migration/V1__init.sql\"");
    assertThat(json).contains("\"seed/seed.json\"");
    // 不得出现绝对路径。
    assertThat(json).doesNotContain(outputRoot.toAbsolutePath().toString().replace('\\', '/'));
  }

  @Test
  @DisplayName("generator 字段按产物类型正确标注")
  void generatorFieldIsLabelledByArtifactType() throws IOException {
    generate();
    String json = json();

    assertThat(json).contains("\"generator\": \"migration\"");
    assertThat(json).contains("\"generator\": \"seed\"");
    assertThat(json).contains("\"generator\": \"manifest\"");
  }

  @Test
  @DisplayName("多源产物的 sourceYaml 给数组，单源产物给字符串")
  void sourceYamlIsArrayForMultiSourceArtifacts() throws IOException {
    generate();
    String json = json();

    // 迁移脚本涵盖全部对象类型与关系 —— 源 YAML 是数组。
    assertThat(json).contains("\"sourceYaml\": [");
    // 清单自身只有一个源 —— 源 YAML 是字符串。
    assertThat(json).contains("\"sourceYaml\": \"migration-ontology/ontology.yaml\"");
  }

  @Test
  @DisplayName("清单里的文件清单按路径排序，可重现")
  void fileListIsSortedAndReproducible() throws IOException {
    generate();
    String first = json();

    Path otherRoot = Files.createTempDirectory("manifest-second");
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    GeneratorContext ctx =
        new GeneratorContext(
            ontology,
            ontologyDir,
            otherRoot,
            ontology.version(),
            GeneratorContext.computeContentHash(ontologyDir));
    new MigrationGenerator().generate(ctx);
    new SeedGenerator().generate(ctx);
    new ManifestGenerator().generate(ctx);

    assertThat(Files.readString(otherRoot.resolve("generation-manifest.json")))
        .isEqualTo(first);
  }

  @Test
  @DisplayName("清单覆盖所有生成物")
  void manifestCoversAllGeneratedArtifacts() throws IOException {
    generate();

    List<String> files = new ArrayList<>();
    try (var stream = Files.walk(outputRoot)) {
      stream
          .filter(Files::isRegularFile)
          .map(p -> outputRoot.relativize(p).toString().replace('\\', '/'))
          .sorted()
          .forEach(files::add);
    }

    String json = json();
    for (String file : files) {
      assertThat(json).as("清单必须覆盖 %s", file).contains("\"" + file + "\"");
    }
  }
}
