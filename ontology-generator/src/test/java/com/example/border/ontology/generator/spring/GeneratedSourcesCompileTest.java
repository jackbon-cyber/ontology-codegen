package com.example.border.ontology.generator.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * I-5：生成物的<b>编译期验证</b>。
 *
 * <p>openspec 的验收条款是「单元测试生成后源码<b>可被编译器解析</b>」。
 * 本测试用真实的 javac + 真实的 Lombok / MapStruct 注解处理器编译<b>真正生成的</b>源码，
 * 把这条从「手工跑过一次」变成「每次构建都跑」的断言。
 *
 * <p>它守护的具体后果：MapStruct 上马后，若消费方（{@code generated-app}）没有配置注解处理器，
 * 实现类不会生成、Mapper 不会有 bean ⇒ Controller 注入失败 ⇒ 整个应用编译期就崩。
 * 没有这条断言，这个缺口在 Task 9 落地前是<b>无保护</b>的。
 */
class GeneratedSourcesCompileTest {

  /** 生成的 mapper 上必须带的严格策略声明 —— 「未映射目标属性 = 编译错误」。 */
  private static final String ERROR_POLICY = "unmappedTargetPolicy = ReportingPolicy.ERROR";

  private static Path ontologyDir;

  @TempDir Path outputRoot;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                GeneratedSourcesCompileTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("ontology").toAbsolutePath().normalize();
  }

  @BeforeEach
  void clearOverrides() {
    System.clearProperty(GeneratedSourceCompiler.PROCESSOR_PATH_PROPERTY);
    System.clearProperty(GeneratedSourceCompiler.CLASSPATH_PROPERTY);
    System.clearProperty(GeneratedSourceCompiler.NOWARN_PROPERTY);
  }

  private void generate() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    GeneratorContext ctx =
        new GeneratorContext(
            ontology,
            ontologyDir,
            outputRoot,
            ontology.version(),
            GeneratorContext.computeContentHash(ontologyDir));
    new SpringGenerator().generate(ctx);
  }

  /** 生成物落盘目录下的全部 {@code .java}。 */
  private List<Path> generatedSources() throws IOException {
    try (var stream = Files.walk(outputRoot.resolve("generated"))) {
      return stream
          .filter(p -> p.getFileName().toString().endsWith(".java"))
          .sorted()
          .toList();
    }
  }

  @Test
  @DisplayName("I-5：生成的全部源码可被 javac 解析，且编译诊断中无 error")
  void allGeneratedSourcesCompileWithoutErrors() throws IOException {
    generate();
    List<Path> sources = generatedSources();
    assertThat(sources).as("生成物应非空，否则编译期验证会空跑").isNotEmpty();

    Path classes = outputRoot.resolve("classes");
    GeneratedSourceCompiler.Result result = GeneratedSourceCompiler.compile(sources, classes);

    assertThat(result.success())
        .as("生成的源码必须能被编译器解析；编译器诊断如下：\n%s", result.diagnosticsText())
        .isTrue();
    assertThat(result.hasErrors())
        .as("编译诊断中不得含 error；完整诊断：\n%s", result.diagnosticsText())
        .isFalse();
  }

  @Test
  @DisplayName("I-5：MapStruct 注解处理器生效 —— 生成物中产出 *MapperImpl.class")
  void mapStructProcessorProducesMapperImplementations() throws IOException {
    generate();
    List<Path> sources = generatedSources();
    Path classes = outputRoot.resolve("classes");

    GeneratedSourceCompiler.Result result = GeneratedSourceCompiler.compile(sources, classes);
    assertThat(result.success())
        .as("编译失败，诊断如下：\n%s", result.diagnosticsText())
        .isTrue();

    List<String> mapperImpls =
        GeneratedSourceCompiler.listClassFiles(classes, "MapperImpl.class");
    assertThat(mapperImpls)
        .as("MapStruct 处理器未生效：编译产物中没有任何 *MapperImpl.class —— "
            + "消费方未配置注解处理器时，Mapper 将没有 bean。完整诊断：\n%s",
            result.diagnosticsText())
        .isNotEmpty();
    assertThat(mapperImpls)
        .as("每个 mapper 接口都应有对应实现类")
        .hasSizeGreaterThanOrEqualTo(4);
    assertThat(mapperImpls).contains("com/example/border/app/mapper/ControlOrderMapperImpl.class");
  }

  @Test
  @DisplayName("I-5：生成的 Mapper 实现类可被加载，且双向映射方法真实生效")
  void generatedMapperImplementationMapsBothDirections() throws Exception {
    generate();
    Path classes = outputRoot.resolve("classes");
    GeneratedSourceCompiler.Result result =
        GeneratedSourceCompiler.compile(generatedSources(), classes);
    assertThat(result.success())
        .as("编译失败，诊断如下：\n%s", result.diagnosticsText())
        .isTrue();

    ClassLoader loader = GeneratedSourceCompiler.newLoader(classes);
    Class<?> mapperImpl =
        GeneratedSourceCompiler.load(loader, "com.example.border.app.mapper.ControlOrderMapperImpl");
    Class<?> entityClass =
        GeneratedSourceCompiler.load(loader, "com.example.border.app.entity.ControlOrderEntity");
    Class<?> dtoClass =
        GeneratedSourceCompiler.load(loader, "com.example.border.app.dto.ControlOrderDto");

    // 方法存在 ⇒ 双向映射签名在编译期成立。
    assertThat(mapperImpl.getMethod("toDto", entityClass)).isNotNull();
    assertThat(mapperImpl.getMethod("toEntity", dtoClass)).isNotNull();
    assertThat(mapperImpl.getMethod("update", dtoClass, entityClass)).isNotNull();

    // 真实映射：实体 → DTO，字段值必须真的被搬过去。
    Object mapper = mapperImpl.getDeclaredConstructor().newInstance();
    Object entity = entityClass.getDeclaredConstructor().newInstance();
    entityClass.getMethod("setOrderCode", String.class).invoke(entity, "CO-001");
    entityClass.getMethod("setTenantId", String.class).invoke(entity, "T-77");

    Object dto = mapperImpl.getMethod("toDto", entityClass).invoke(mapper, entity);
    assertThat(dtoClass.getMethod("getOrderCode").invoke(dto)).isEqualTo("CO-001");
    assertThat(dtoClass.getMethod("getTenantId").invoke(dto)).isEqualTo("T-77");
  }

  @Test
  @DisplayName("I-5：自检 —— 去掉注解处理器后不再产出 MapperImpl.class（证明断言不是空跑）")
  void withoutProcessorNoMapperImplIsProduced() throws IOException {
    generate();
    Path emptyProcessorPath = outputRoot.resolve("no-processors");
    Files.createDirectories(emptyProcessorPath);
    System.setProperty(
        GeneratedSourceCompiler.PROCESSOR_PATH_PROPERTY, emptyProcessorPath.toString());

    Path classes = outputRoot.resolve("classes");
    // 刻意把 -processorpath 指向空目录 —— 模拟「消费方没配注解处理器」的场景。
    GeneratedSourceCompiler.compile(generatedSources(), classes);

    List<String> mapperImpls =
        GeneratedSourceCompiler.listClassFiles(classes, "MapperImpl.class");
    assertThat(mapperImpls)
        .as("没有 MapStruct 处理器时不应产出任何 MapperImpl —— 若此处有产物，说明处理器路径组装是假的")
        .isEmpty();
  }

  @Test
  @DisplayName("I-5：自检 —— 空 classpath 必须导致编译失败（证明 classpath 真的参与了编译）")
  void emptyClasspathCausesCompilationFailure() throws IOException {
    generate();
    Path emptyClasspath = outputRoot.resolve("no-classpath");
    Files.createDirectories(emptyClasspath);
    System.setProperty(
        GeneratedSourceCompiler.CLASSPATH_PROPERTY, emptyClasspath.toString());

    Path classes = outputRoot.resolve("classes");
    GeneratedSourceCompiler.Result result =
        GeneratedSourceCompiler.compile(generatedSources(), classes);

    assertThat(result.success())
        .as("空 classpath 下必然编译失败；若通过，说明 classpath 未真正生效")
        .isFalse();
    assertThat(result.hasErrors())
        .as("失败时诊断中必须含 error；完整诊断：\n%s", result.diagnosticsText())
        .isTrue();
  }

  @Test
  @DisplayName("I-5：运行环境缺少 javac 时明确失败，不允许静默通过")
  void missingCompilerFailsLoudly() {
    // 直接把 null 喂给守卫方法 —— 锁住「不静默跳过」的实现约定。
    assertThatThrownBy(() -> GeneratedSourceCompiler.requireCompiler(null))
        .isInstanceOf(AssertionError.class)
        .hasMessageContaining("javac")
        .hasMessageContaining("不允许被静默跳过");
  }

  // ------------------------------------------------------------------
  // I-5 补充：「未映射目标属性」必须是编译期错误（不是被 -nowarn 吞掉的 warning）
  // ------------------------------------------------------------------

  /**
   * 把生成物复制一份到独立目录 —— 之后在副本上做「故意漏项」的篡改。
   *
   * <p>不改原生成物：这样同一次测试里既能编译「篡改版」，也能编译「原版」做对照。
   */
  private List<Path> copyGeneratedTo(Path destRoot) throws IOException {
    Path srcRoot = outputRoot.resolve("generated");
    List<Path> result = new ArrayList<>();
    try (var stream = Files.walk(srcRoot)) {
      for (Path p : stream.filter(f -> f.getFileName().toString().endsWith(".java")).toList()) {
        Path target = destRoot.resolve(srcRoot.relativize(p).toString());
        Files.createDirectories(target.getParent());
        Files.copy(p, target);
        result.add(target);
      }
    }
    return result;
  }

  /**
   * 篡改 {@code ControlOrderMapper}：把 {@code belongsToWard} 的忽略注解删掉。
   *
   * <p>效果：该 mapper 的目标侧（实体）有 {@code belongsToWard} 字段，而源侧（DTO）没有 ⇒
   * 出现一个<b>未映射的目标属性</b>。这正是「实体加了字段 / DTO 没跟上 / 忽略清单漏项」
   * 的真实场景。
   */
  private Path mutilateMapperIgnoringOneTarget(Path destRoot) throws IOException {
    List<Path> sources = copyGeneratedTo(destRoot);
    Path mapper =
        destRoot.resolve("com/example/border/app/mapper/ControlOrderMapper.java");
    assertThat(mapper).as("篡改目标文件必须存在").exists();

    String content = Files.readString(mapper, StandardCharsets.UTF_8);
    String needle = "    @Mapping(target = \"belongsToWard\", ignore = true)\n";
    assertThat(content).as("忽略清单里应当原本就有 belongsToWard").contains(needle);
    Files.writeString(
        mapper, content.replace(needle, ""), StandardCharsets.UTF_8);
    return mapper;
  }

  @Test
  @DisplayName("I-5：忽略清单漏项时编译期验证必须失败（unmappedTargetPolicy = ERROR 生效）")
  void unmappedTargetPropertyMustBreakTheBuild() throws IOException {
    generate();
    Path mutilated = outputRoot.resolve("mutilated-error");
    mutilateMapperIgnoringOneTarget(mutilated);

    Path classes = outputRoot.resolve("classes-mutilated");
    GeneratedSourceCompiler.Result result =
        GeneratedSourceCompiler.compile(
            generatedJavaFilesUnder(mutilated), classes);

    assertThat(result.success())
        .as(
            "忽略清单漏项（实体有 belongsToWard、DTO 没有）必须导致编译失败 —— "
                + "否则「实体与 mapper 不一致」这条回归防线形同虚设。完整诊断：\n%s",
            result.diagnosticsText())
        .isFalse();
    assertThat(result.hasErrors()).as("失败诊断中必须含 error").isTrue();
    assertThat(result.diagnosticsText())
        .as("诊断中必须点名未映射的目标属性")
        .contains("belongsToWard")
        .containsIgnoringCase("unmapped");
  }

  @Test
  @DisplayName("I-5 自检：把 unmappedTargetPolicy 降回 WARN，同一份漏项源码就编译通过 —— 证明上一条断言是被该策略挡住的")
  void loweringPolicyToWarnMakesTheSameLeakCompileAgain() throws IOException {
    generate();
    Path mutilated = outputRoot.resolve("mutilated-warn");
    Path mapper = mutilateMapperIgnoringOneTarget(mutilated);

    // 只把策略从 ERROR 降回 WARN（其余完全相同）⇒ 若上一条测试的红是本策略造成的，
    // 这里就必然变绿。这条测试让「漏项 → 编译失败」不再是一个空断言。
    String content = Files.readString(mapper, StandardCharsets.UTF_8);
    assertThat(content).as("生成的 mapper 应带 unmappedTargetPolicy = ERROR").contains(ERROR_POLICY);
    Files.writeString(
        mapper,
        content.replace(ERROR_POLICY, "unmappedTargetPolicy = ReportingPolicy.WARN"),
        StandardCharsets.UTF_8);

    Path classes = outputRoot.resolve("classes-mutilated-warn");
    GeneratedSourceCompiler.Result result =
        GeneratedSourceCompiler.compile(generatedJavaFilesUnder(mutilated), classes);

    assertThat(result.success())
        .as(
            "策略降为 WARN 后，同一份漏项源码应当只产生 warning 而编译通过 —— "
                + "若这里仍失败，说明上一条测试的红另有原因，断言无效。完整诊断：\n%s",
            result.diagnosticsText())
        .isTrue();
  }

  @Test
  @DisplayName("I-5：未映射目标属性的 error 独立于 -nowarn（去掉 -nowarn 仍然失败）")
  void unmappedTargetErrorSurvivesWithoutNowarn() throws IOException {
    generate();
    Path mutilated = outputRoot.resolve("mutilated-nownarn");
    mutilateMapperIgnoringOneTarget(mutilated);

    // 刻意关掉 -nowarn —— 若 error 依赖于 warning 被压制才能显形，这条会绿。
    System.setProperty(GeneratedSourceCompiler.NOWARN_PROPERTY, "false");

    Path classes = outputRoot.resolve("classes-mutilated-nownarn");
    GeneratedSourceCompiler.Result result =
        GeneratedSourceCompiler.compile(generatedJavaFilesUnder(mutilated), classes);

    assertThat(result.success())
        .as(
            "去掉 -nowarn 后漏项仍必须编译失败 —— -nowarn 只压制 warning，压制不了 error。"
                + "完整诊断：\n%s",
            result.diagnosticsText())
        .isFalse();
    assertThat(result.diagnosticsText()).contains("belongsToWard");
  }

  @Test
  @DisplayName("I-5：带 -nowarn（默认）时漏项同样失败 —— -nowarn 不会把 error 吞掉")
  void unmappedTargetErrorSurvivesWithNowarn() throws IOException {
    generate();
    Path mutilated = outputRoot.resolve("mutilated-nowarn");
    mutilateMapperIgnoringOneTarget(mutilated);

    Path classes = outputRoot.resolve("classes-mutilated-nowarn");
    GeneratedSourceCompiler.Result result =
        GeneratedSourceCompiler.compile(generatedJavaFilesUnder(mutilated), classes);

    assertThat(result.success())
        .as(
            "默认带 -nowarn 时漏项也必须失败 —— 证明 error 不是靠「warning 没被压制」才显形的。"
                + "完整诊断：\n%s",
            result.diagnosticsText())
        .isFalse();
  }

  /** 指定目录下全部 {@code .java}。 */
  private List<Path> generatedJavaFilesUnder(Path root) throws IOException {
    try (var stream = Files.walk(root)) {
      return stream
          .filter(p -> p.getFileName().toString().endsWith(".java"))
          .sorted()
          .toList();
    }
  }
}
