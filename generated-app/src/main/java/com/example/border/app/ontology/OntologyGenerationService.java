package com.example.border.app.ontology;

import com.example.border.ontology.generator.Generator;
import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.action.ActionGenerator;
import com.example.border.ontology.generator.manifest.ManifestGenerator;
import com.example.border.ontology.generator.migration.MigrationGenerator;
import com.example.border.ontology.generator.openapi.OpenApiGenerator;
import com.example.border.ontology.generator.seed.SeedGenerator;
import com.example.border.ontology.generator.spring.SpringGenerator;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 本体代码生成器 —— 在运行时把本体投影成代码。
 *
 * <h2>它做了什么</h2>
 *
 * <p>调与构建期<b>完全相同</b>的生成器（{@link MigrationGenerator} /
 * {@link SpringGenerator} / {@link ActionGenerator} / {@link OpenApiGenerator} /
 * {@link SeedGenerator} / {@link ManifestGenerator}），
 * 只是不再经过 Maven —— 直接调 {@link Generator#generate} 接口。
 *
 * <p>所以「界面里生成」与「命令行里构建」产出的代码是<b>同一份</b>。
 * 两处用同一套生成器，是这个能力能成立的前提。
 *
 * <h2>它不能做什么</h2>
 *
 * <p><b>生成的代码不会自动生效。</b>Java 代码必须编译。
 * 界面在生成后会明确告诉使用者：「还需执行 {@code mvn package} 并重启服务」。
 *
 * <p>不在这里跑 Maven：Maven 运行时进 jar 会让产物膨胀几百 MB，
 * 而且「构建」与「运行」本就该是分开的两件事。
 */
@Service
public class OntologyGenerationService {

  private static final Logger LOG = LoggerFactory.getLogger(OntologyGenerationService.class);

  /** 生成物输出根目录。 */
  private final Path outputRoot;

  private final OntologyWorkbench workbench;

  public OntologyGenerationService(
      OntologyWorkbench workbench,
      @Value("${app.ontology.output-dir:../generated-app/target/generated-sources}")
          String outputDir) {
    this.workbench = workbench;
    this.outputRoot = Path.of(outputDir).toAbsolutePath().normalize();
  }

  /** 生成物输出根目录。 */
  public Path outputRoot() {
    return outputRoot;
  }

  /**
   * 执行一次生成。
   *
   * @return 生成结果 —— 生成了哪些文件
   * @throws OntologyGenerationException 生成失败时抛出
   */
  public GenerationResult generate() {
    Ontology ontology = workbench.load();
    List<String> generated = new ArrayList<>();

    GeneratorContext context;
    try {
      context =
          new GeneratorContext(
              ontology,
              workbench.workspaceRoot(),
              outputRoot,
              ontology.version(),
              GeneratorContext.computeContentHash(workbench.workspaceRoot()));
    } catch (IOException e) {
      throw new OntologyGenerationException("本体内容哈希计算失败: " + e.getMessage(), e);
    }

    List<Generator> generators =
        List.of(
            new MigrationGenerator(),
            new SpringGenerator(),
            new ActionGenerator(),
            new OpenApiGenerator(),
            new SeedGenerator(),
            new ManifestGenerator());

    for (Generator generator : generators) {
      try {
        generator.generate(context);
        LOG.info("生成器 {} 完成", generator.name());
      } catch (IOException | RuntimeException e) {
        throw new OntologyGenerationException(
            "生成器 " + generator.name() + " 失败: " + e.getMessage(), e);
      }
    }

    generated.addAll(listGeneratedFiles());
    return new GenerationResult(generated, outputRoot.toString());
  }

  /** 列出生成根目录下的全部文件（相对路径）。 */
  private List<String> listGeneratedFiles() {
    Path generatedRoot = outputRoot.resolve("generated");
    if (!Files.isDirectory(generatedRoot)) {
      return List.of();
    }
    try (var stream = Files.walk(generatedRoot)) {
      List<String> result = new ArrayList<>();
      stream
          .filter(Files::isRegularFile)
          .map(p -> generatedRoot.relativize(p).toString().replace('\\', '/'))
          .sorted()
          .forEach(result::add);
      return result;
    } catch (IOException e) {
      LOG.warn("列举生成文件失败", e);
      return List.of();
    }
  }

  /**
   * 生成结果。
   *
   * @param files 生成的文件（相对生成根的路径）
   * @param outputRoot 生成物输出目录
   */
  public record GenerationResult(List<String> files, String outputRoot) {

    public GenerationResult {
      files = files == null ? List.of() : List.copyOf(files);
    }

    /** 生成的文件数。 */
    public int fileCount() {
      return files.size();
    }
  }
}
