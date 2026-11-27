package com.example.border.ontology.cli;

import com.example.border.ontology.cli.GenerationKernel.ValidationOutcome;
import com.example.border.ontology.validator.ValidationError;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * 校验本体并投影出应用代码。
 *
 * <p>校验未通过时<b>不生成任何代码</b> —— 半成品生成物会被后续编译当作有效输入，
 * 错误现场因此被推迟到与本体改动毫无关系的地方。
 */
@Command(
    name = "generate",
    mixinStandardHelpOptions = true,
    description = "校验本体并投影出应用代码")
public final class GenerateCommand implements Callable<Integer> {

  /** 本体目录。 */
  @Option(
      names = {"-d", "--ontology-dir"},
      required = true,
      paramLabel = "<dir>",
      description = "本体目录（需含 ontology.yaml）")
  private Path ontologyDir;

  /** 生成物输出根目录。 */
  @Option(
      names = {"-o", "--output-dir"},
      required = true,
      paramLabel = "<dir>",
      description = "生成物输出根目录")
  private Path outputDir;

  @Override
  public Integer call() throws Exception {
    if (!GenerationKernel.isValidOntologyDir(ontologyDir)) {
      GenerationKernel.print(
          "❌ 本体目录无效: " + ontologyDir + "（需为目录且含 ontology.yaml）");
      return OntologyCli.EXIT_EXECUTION_ERROR;
    }

    GenerationKernel kernel = new GenerationKernel(ontologyDir, outputDir);
    ValidationOutcome outcome = kernel.validate();

    for (String warning : outcome.warnings()) {
      GenerationKernel.print("⚠️  [警告] " + warning);
    }

    if (!outcome.isValid()) {
      GenerationKernel.print(
          "❌ 校验未通过，共 " + outcome.errors().size() + " 项问题，未生成任何代码：");
      for (ValidationError error : outcome.errors()) {
        GenerationKernel.print("   - " + GenerationKernel.describe(error));
      }
      return OntologyCli.EXIT_VALIDATION_FAILED;
    }

    kernel.generate(outcome.ontology());

    Path root = outputDir.toAbsolutePath().normalize();
    GenerationKernel.print("✅ 生成完成，输出目录: " + root);
    GenerationKernel.print("   源码: " + root.resolve("generated"));
    GenerationKernel.print("   清单: " + root.resolve("generation-manifest.json"));
    return 0;
  }
}
