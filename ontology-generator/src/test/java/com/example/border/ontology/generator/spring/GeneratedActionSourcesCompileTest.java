package com.example.border.ontology.generator.spring;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.action.ActionGenerator;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 生成物的编译期验证：Spring 层与 Action 层的生成物合起来必须能被 javac 解析。
 *
 * <p><b>为什么需要这条</b>：Action 层的生成物（执行器、控制器）引用 Spring 层生成的实体与
 * Mapper，只做文本断言无法发现「生成的代码引用了不存在的方法签名」这类问题。本测试用
 * <b>真实 javac</b> 编译真正生成的源码，把这类问题挡在构建期。
 *
 * <p><b>为什么不能用「临时脚本」验证</b>：手工跑一次 javac 只证明「当时能编译」，
 * 不证明「以后每次生成都能编译」。这条测试把它固化进日常构建。
 *
 * <p>编译器的可用性检查、classpath 与 processorpath 的组装、以及「处理器路径组装是否真的
 * 生效」的反向自检，全部由 {@link GeneratedSourceCompiler} 负责 —— 它有 4 道防空跑的闸，
 * 不存在「编译失败被静默吞掉」的可能。
 */
class GeneratedActionSourcesCompileTest {

  @TempDir Path outputRoot;

  @Test
  @DisplayName("Spring 层与 Action 层的生成物合起来能被 javac 编译")
  void generatedSourcesCompileTogether() throws Exception {
    Path ontologyDir = fixtureDir();
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    GeneratorContext ctx =
        new GeneratorContext(
            ontology,
            ontologyDir,
            outputRoot,
            ontology.version(),
            GeneratorContext.computeContentHash(ontologyDir));

    new SpringGenerator().generate(ctx);
    new ActionGenerator().generate(ctx);

    List<Path> sources;
    try (var stream = Files.walk(outputRoot.resolve("generated"))) {
      sources =
          stream.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().toList();
    }
    assertThat(sources).as("应生成出待编译的源码").isNotEmpty();

    GeneratedSourceCompiler.Result result =
        GeneratedSourceCompiler.compile(sources, outputRoot.resolve("classes"));

    assertThat(result.success())
        .as("生成物必须能被编译器解析；编译诊断如下：\n%s", result.diagnosticsText())
        .isTrue();
    assertThat(result.hasErrors())
        .as("编译诊断中不得含 error；完整诊断：\n%s", result.diagnosticsText())
        .isFalse();
  }

  @Test
  @DisplayName("Action 层生成物产出事务段类（带 @Transactional），执行入口本身不带事务注解")
  void transactionBoundaryLivesInTransactionSection() throws Exception {
    Path ontologyDir = fixtureDir();
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    GeneratorContext ctx =
        new GeneratorContext(
            ontology,
            ontologyDir,
            outputRoot,
            ontology.version(),
            GeneratorContext.computeContentHash(ontologyDir));

    new ActionGenerator().generate(ctx);

    // Action 生成物落在 generated/<包路径>/action/ 下（与 Spring 层同构）。
    Path actionDir =
        outputRoot.resolve("generated").resolve(SpringGenerator.BASE_PACKAGE.replace('.', '/')).resolve("action");
    assertThat(actionDir).as("应生成 action 包目录，实际路径：%s", actionDir).isDirectory();

    List<Path> actionSources;
    try (var stream = Files.walk(actionDir)) {
      actionSources =
          stream.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().toList();
    }
    assertThat(actionSources).as("应生成 Action 层的源码").isNotEmpty();

    // 每个 Action 产出「执行器 + 事务段」两个类。
    assertThat(actionSources)
        .as("应含执行器与事务段两类文件，实际：%s", actionSources)
        .anyMatch(p -> p.getFileName().toString().endsWith("Executor.java"))
        .anyMatch(p -> p.getFileName().toString().endsWith("Transaction.java"));

    // 事务边界在事务段类上，不在执行入口上 —— 校验失败时事务连开都没开。
    String executorSource =
        actionSources.stream()
            .filter(p -> p.getFileName().toString().endsWith("Executor.java"))
            .findFirst()
            .map(
                p -> {
                  try {
                    return Files.readString(p);
                  } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                  }
                })
            .orElse("");
    assertThat(executorSource).as("执行入口本身不应带事务注解").doesNotContain("@Transactional");

    // 事务段类带事务注解。
    String transactionSource =
        actionSources.stream()
            .filter(p -> p.getFileName().toString().endsWith("Transaction.java"))
            .findFirst()
            .map(
                p -> {
                  try {
                    return Files.readString(p);
                  } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                  }
                })
            .orElse("");
    assertThat(transactionSource).as("事务段类应带 @Transactional").contains("@Transactional");
  }

  /** 测试本体目录（Action 契约测试用的那套）。 */
  private Path fixtureDir() throws Exception {
    Path resources =
        Path.of(
                GeneratedActionSourcesCompileTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    return resources.resolve("action-ontology").toAbsolutePath().normalize();
  }
}
