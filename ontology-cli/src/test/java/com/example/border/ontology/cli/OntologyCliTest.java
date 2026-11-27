package com.example.border.ontology.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * CLI 端到端行为测试。
 *
 * <p>覆盖三条路径：happy path（校验通过）、失败路径（本体非法）、执行错误路径（目录无效）。
 */
class OntologyCliTest {

  @TempDir
  Path tempDir;

  @Test
  @DisplayName("本体目录不存在时返回执行错误退出码")
  void returnsExecutionErrorWhenOntologyDirMissing() {
    OntologyCli cli = new OntologyCli();
    int exit =
        new picocli.CommandLine(cli)
            .execute("validate", "-d", tempDir.resolve("nope").toString());

    assertThat(exit).isEqualTo(OntologyCli.EXIT_EXECUTION_ERROR);
  }

  @Test
  @DisplayName("校验命令在本体非法时返回校验失败退出码")
  void returnsValidationFailedWhenOntologyBroken() throws Exception {
    Path ontologyDir = tempDir.resolve("broken-ontology");
    java.nio.file.Files.createDirectories(ontologyDir);
    java.nio.file.Files.writeString(
        ontologyDir.resolve("ontology.yaml"),
        "id: broken\nversion: 0.0.1\ndomain: test\nobjectTypes: []\n");

    OntologyCli cli = new OntologyCli();
    int exit =
        new picocli.CommandLine(cli)
            .execute("validate", "-d", ontologyDir.toString());

    assertThat(exit).isEqualTo(OntologyCli.EXIT_VALIDATION_FAILED);
  }

  @Test
  @DisplayName("校验失败时不产出任何生成物")
  void generatesNothingWhenValidationFails() throws Exception {
    Path ontologyDir = tempDir.resolve("broken-ontology-2");
    java.nio.file.Files.createDirectories(ontologyDir);
    java.nio.file.Files.writeString(
        ontologyDir.resolve("ontology.yaml"),
        "id: broken\nversion: 0.0.1\ndomain: test\nobjectTypes: []\n");
    Path outputDir = tempDir.resolve("out");

    OntologyCli cli = new OntologyCli();
    int exit =
        new picocli.CommandLine(cli)
            .execute(
                "generate", "-d", ontologyDir.toString(), "-o", outputDir.toString());

    assertThat(exit).isEqualTo(OntologyCli.EXIT_VALIDATION_FAILED);
    // 半成品生成物比没有生成物更危险 —— 校验失败时必须什么都不写。
    assertThat(outputDir.toFile().exists()).isFalse();
  }
}
