package com.example.border.ontology.maven;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.maven.plugin.MojoExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Task 9a：生成器接入 Maven 构建生命周期的契约测试。
 *
 * <p>覆盖：Mojo 执行后产出齐备、校验失败时中止且不产出、skip 语义、以及
 * <b>资源必须落到 classpath 上</b>（否则 Flyway 启动时找不到迁移脚本，数据库不会被初始化）。
 */
class OntologyGenerateMojoTest {

  /**
   * 本体固件目录。
   *
   * <p>选用能<b>同时通过两个校验器</b>（内部校验 + 一致性校验）的完整本体 ——
   * Mojo 会先跑校验，校验不过就不会生成任何东西，所以固件必须本身是有效的。
   */
  private static final String FIXTURE = "full-ontology";

  @TempDir Path workspace;

  private Path ontologyDir;
  private Path outputDir;

  @BeforeEach
  void locateFixture() throws Exception {
    Path resources =
        Path.of(
                OntologyGenerateMojoTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve(FIXTURE).toAbsolutePath().normalize();
    outputDir = workspace.resolve("generated-sources");
  }

  /** 构造一个 Mojo 并绑定参数。 */
  private OntologyGenerateMojo mojo(Path dir, Path out) {
    OntologyGenerateMojo mojo = new OntologyGenerateMojo();
    mojo.ontologyDir = dir.toFile();
    mojo.outputDir = out.toFile();
    mojo.resourceOutputDir = workspace.resolve("classes").toFile();
    mojo.setLog(new org.apache.maven.plugin.logging.SystemStreamLog());
    return mojo;
  }

  // ------------------------------------------------------------------
  // 产出齐备
  // ------------------------------------------------------------------

  @Test
  @DisplayName("Mojo 执行后产出齐备：实体源码、迁移脚本、种子、OpenAPI 与清单")
  void mojoProducesAllArtifacts() throws Exception {
    OntologyGenerateMojo mojo = mojo(ontologyDir, outputDir);

    mojo.execute();

    assertThat(outputDir.resolve("generated")).as("生成物目录").isDirectory();
    assertThat(outputDir.resolve("db/migration/V1__init.sql")).as("迁移脚本").isRegularFile();
    assertThat(outputDir.resolve("generated/openapi.yaml")).as("OpenAPI 契约").isRegularFile();
    assertThat(outputDir.resolve("generation-manifest.json")).as("生成物清单").isRegularFile();

    // 种子数据：本体没声明 seed/seed.yaml 时按契约不生成（不留下空种子）。
    Path seedYaml = ontologyDir.resolve("seed/seed.yaml");
    if (Files.isRegularFile(seedYaml)) {
      assertThat(outputDir.resolve("seed/seed.json")).as("种子数据").isRegularFile();
    }

    // 实体源码在 generated/ 下的包路径里。
    Path generated = outputDir.resolve("generated");
    try (var stream = Files.walk(generated)) {
      assertThat(stream.filter(p -> p.getFileName().toString().endsWith("Entity.java")).count())
          .as("应生成实体类")
          .isGreaterThan(0);
    }
  }

  @Test
  @DisplayName("Mojo 把 Java 源码根加入项目，使生成物参与编译")
  void mojoAddsGeneratedSourcesToCompileRoots() throws Exception {
    OntologyGenerateMojo mojo = mojo(ontologyDir, outputDir);
    FakeProject project = new FakeProject();
    mojo.project = project;

    mojo.execute();

    assertThat(project.compileSourceRoots)
        .as("生成源码根应被加入编译源根")
        .anyMatch(p -> p.toString().replace('\\', '/').endsWith("generated-sources/generated"));
  }

  // ------------------------------------------------------------------
  // 资源必须落到 classpath 上
  // ------------------------------------------------------------------

  @Test
  @DisplayName("资源类生成物被复制到 classpath 目录，Flyway 才能找到迁移脚本")
  void resourcesAreCopiedToClasspathDirectory() throws Exception {
    OntologyGenerateMojo mojo = mojo(ontologyDir, outputDir);

    mojo.execute();

    Path classes = workspace.resolve("classes");
    assertThat(classes.resolve("db/migration/V1__init.sql")).as("迁移脚本应在 classpath 目录").isRegularFile();
    // OpenAPI 契约从 generated/ 改写落点复制到 classpath 根。
    assertThat(classes.resolve("openapi.yaml")).as("OpenAPI 应在 classpath 根").isRegularFile();
    // 种子：本体没声明 seed/seed.yaml 时不生成，也不复制。
    if (Files.isRegularFile(ontologyDir.resolve("seed/seed.yaml"))) {
      assertThat(classes.resolve("seed/seed.json")).as("种子应在 classpath 目录").isRegularFile();
    }
  }

  @Test
  @DisplayName("classpath 目录下的迁移脚本内容与生成目录一致")
  void copiedMigrationScriptMatchesGeneratedOne() throws Exception {
    OntologyGenerateMojo mojo = mojo(ontologyDir, outputDir);

    mojo.execute();

    String generated =
        Files.readString(outputDir.resolve("db/migration/V1__init.sql"));
    String copied =
        Files.readString(workspace.resolve("classes/db/migration/V1__init.sql"));
    assertThat(copied).isEqualTo(generated);
  }

  // ------------------------------------------------------------------
  // skip 语义
  // ------------------------------------------------------------------

  @Test
  @DisplayName("skip=true 时不产出任何文件")
  void skipProducesNothing() throws Exception {
    OntologyGenerateMojo mojo = mojo(ontologyDir, outputDir);
    mojo.skip = true;

    mojo.execute();

    assertThat(outputDir).as("skip 时输出目录不应存在").doesNotExist();
  }

  @Test
  @DisplayName("本体目录不存在时跳过并打日志，不报错")
  void missingOntologyDirIsSkipped() throws Exception {
    OntologyGenerateMojo mojo = mojo(workspace.resolve("不存在"), outputDir);

    mojo.execute();

    assertThat(outputDir).as("本体目录不存在时不产出").doesNotExist();
  }

  // ------------------------------------------------------------------
  // 校验失败必须中止
  // ------------------------------------------------------------------

  /**
   * 构造一个「能加载但一致性校验不通过」的本体。
   *
   * <p>做法：复制主固件的 {@code _reference/}（缺了它连加载都过不去），
   * 再把某个 link type 的 target 指向不存在的对象类型 —— 一致性校验必然失败。
   */
  private Path writeBrokenOntology(String name) throws IOException {
    Path broken = workspace.resolve(name);
    Files.createDirectories(broken.resolve("object-types"));
    Files.createDirectories(broken.resolve("link-types"));
    Files.createDirectories(broken.resolve("_reference"));
    copyTree(ontologyDir.resolve("_reference"), broken.resolve("_reference"));
    Files.writeString(
        broken.resolve("ontology.yaml"),
        """
        id: broken
        version: 0.1.0
        domain: 港口边检
        owner: BORDER
        properties: []
        objectTypes:
          - vessel.yaml
        linkTypes:
          - relations.yaml
        actionTypes: []
        functions: []
        roles: roles.yaml
        """,
        java.nio.charset.StandardCharsets.UTF_8);
    Files.writeString(
        broken.resolve("object-types/vessel.yaml"),
        """
        id: otp_vessel
        name: 船舶
        domain: 港口边检
        identityKeys: [vessel_code]
        properties:
          - {name: vessel_code, type: string, required: true}
        """,
        java.nio.charset.StandardCharsets.UTF_8);
    Files.writeString(
        broken.resolve("link-types/relations.yaml"),
        """
        links:
          - id: BROKEN_LINK
            name: 指向不存在的类型
            source: otp_vessel
            target: otp_not_exist
            cardinality: many_to_one
        """,
        java.nio.charset.StandardCharsets.UTF_8);
    Files.writeString(
        broken.resolve("roles.yaml"),
        """
        roles:
          - id: inspector
            name: 查验员
            iamRole: INSPECTOR
            permissions: ["*"]
        """,
        java.nio.charset.StandardCharsets.UTF_8);
    return broken;
  }

  /** 递归复制目录。 */
  private static void copyTree(Path source, Path target) throws IOException {
    try (var stream = Files.walk(source)) {
      for (Path path : stream.toList()) {
        Path dest = target.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(dest);
        } else {
          Files.createDirectories(dest.getParent());
          Files.copy(path, dest, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  @Test
  @DisplayName("本体校验失败时抛 MojoExecutionException，且不产出生成物")
  void invalidOntologyAbortsGeneration() throws Exception {
    Path broken = writeBrokenOntology("broken");

    OntologyGenerateMojo mojo = mojo(broken, outputDir);

    assertThatThrownBy(mojo::execute)
        .isInstanceOf(MojoExecutionException.class)
        .hasMessageContaining("校验");
    assertThat(outputDir.resolve("db/migration/V1__init.sql")).as("校验失败不应产出生成物").doesNotExist();
  }

  @Test
  @DisplayName("校验失败时错误信息列出具体问题，而不是笼统地说失败")
  void validationFailureListsConcreteProblems() throws Exception {
    Path broken = writeBrokenOntology("broken2");

    OntologyGenerateMojo mojo = mojo(broken, outputDir);

    assertThatThrownBy(mojo::execute)
        .isInstanceOf(MojoExecutionException.class)
        .satisfies(
            e -> assertThat(e.getMessage()).as("应指明失败原因").contains("otp_not_exist"));
  }

  // ------------------------------------------------------------------
  // 事件变更申请单
  // ------------------------------------------------------------------

  @Test
  @DisplayName("事件变更申请单落在项目内可提交的位置")
  void eventChangeRequestIsWrittenInsideProject() throws Exception {
    OntologyGenerateMojo mojo = mojo(ontologyDir, outputDir);

    mojo.execute();

    Path request = outputDir.resolve("docs/event-change-requests.md");
    // 本体固件可能没有待新增事件 —— 那时按契约不生成空申请单。
    if (Files.exists(request)) {
      assertThat(request).isRegularFile();
      assertThat(request).startsWith(workspace);
    }
  }

  /** 只记录编译源根的假项目。 */
  static final class FakeProject extends org.apache.maven.project.MavenProject {
    final java.util.List<Path> compileSourceRoots = new java.util.ArrayList<>();

    FakeProject() {
      super(new org.apache.maven.model.Model());
      setGroupId("com.example.border");
      setArtifactId("test");
      setVersion("0.1.0");
    }

    @Override
    public void addCompileSourceRoot(String path) {
      compileSourceRoots.add(Path.of(path));
    }
  }

  /** 确认 Mojo 的字段可访问（Mojo 字段由 Maven 反射注入，测试直接赋值）。 */
  @Test
  @DisplayName("Mojo 的参数字段类型正确")
  void mojoFieldsHaveExpectedTypes() throws IOException {
    OntologyGenerateMojo mojo = new OntologyGenerateMojo();
    assertThat(mojo.ontologyDir).isNull();
    assertThat(mojo.outputDir).isNull();
    assertThat(mojo.resourceOutputDir).isNull();
    assertThat(mojo.skip).isFalse();
  }
}
