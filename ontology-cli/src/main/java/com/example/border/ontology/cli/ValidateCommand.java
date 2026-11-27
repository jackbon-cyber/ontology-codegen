package com.example.border.ontology.cli;

import com.example.border.ontology.cli.GenerationKernel.ValidationOutcome;
import com.example.border.ontology.validator.ValidationError;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * 校验本体定义。
 *
 * <p><b>不产出任何文件</b> —— 纯检查，可安全地在 CI 里反复执行。
 */
@Command(
    name = "validate",
    mixinStandardHelpOptions = true,
    description = "校验本体定义，不产出任何文件")
public final class ValidateCommand implements Callable<Integer> {

  /** 本体目录。 */
  @Option(
      names = {"-d", "--ontology-dir"},
      required = true,
      paramLabel = "<dir>",
      description = "本体目录（需含 ontology.yaml）")
  private Path ontologyDir;

  @Override
  public Integer call() throws Exception {
    if (!GenerationKernel.isValidOntologyDir(ontologyDir)) {
      GenerationKernel.print(
          "❌ 本体目录无效: " + ontologyDir + "（需为目录且含 ontology.yaml）");
      return OntologyCli.EXIT_EXECUTION_ERROR;
    }

    ValidationOutcome outcome = new GenerationKernel(ontologyDir, ontologyDir).validate();

    for (String warning : outcome.warnings()) {
      GenerationKernel.print("⚠️  [警告] " + warning);
    }

    if (!outcome.isValid()) {
      GenerationKernel.print("❌ 校验未通过，共 " + outcome.errors().size() + " 项问题：");
      for (ValidationError error : outcome.errors()) {
        GenerationKernel.print("   - " + GenerationKernel.describe(error));
      }
      return OntologyCli.EXIT_VALIDATION_FAILED;
    }

    GenerationKernel.print(
        "✅ 校验通过 | 本体 id="
            + outcome.ontology().id()
            + " version="
            + outcome.ontology().version()
            + " 对象类型="
            + outcome.ontology().objectTypes().size()
            + " 动作="
            + outcome.ontology().actionTypes().size()
            + " 关系="
            + outcome.ontology().linkTypes().size());
    return 0;
  }
}
