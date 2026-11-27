package com.example.border.ontology.generator.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.RelationPlan;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 外键归属的<b>落地表</b>守护 —— 与 {@code RelationPlanReuseContractTest} 互补。
 *
 * <p>前者证明「外键归属判定来自 {@link RelationPlan}」（编译期契约），
 * 本类证明「DDL 里外键真的落在 RelationPlan 说的那张表、那个列上」（运行期事实）。
 *
 * <p>本体的 {@code one_to_many} 语义为 source 多、target 一 ⇒ 外键落 <b>source 表</b>。
 * 这条若漂移，产出的就是「外键列建在 target 表、却无任何实体属性持有它」的悬空约束。
 */
class ForeignKeyPlacementTest {

  private static Path ontologyDir;

  @TempDir Path outputRoot;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                ForeignKeyPlacementTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("ontology").toAbsolutePath().normalize();
  }

  @Test
  @DisplayName("one_to_many 的外键落在 source 表（多的一侧），不是 target 表")
  void oneToManyForeignKeyLandsOnSourceTable() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    GeneratorContext ctx =
        new GeneratorContext(
            ontology,
            ontologyDir,
            outputRoot,
            ontology.version(),
            GeneratorContext.computeContentHash(ontologyDir));
    new MigrationGenerator().generate(ctx);

    String sql =
        Files.readString(
            outputRoot.resolve("db/migration/V1__init.sql"), StandardCharsets.UTF_8);

    // GENERATES_TASK: otp_control_order（source，多）→ otp_inspection_task（target，一）。
    assertThat(sql)
        .as("one_to_many 的外键必须落在 source 表 otp_control_order")
        .contains(
            "ALTER TABLE otp_control_order ADD CONSTRAINT IF NOT EXISTS "
                + "fk_otp_control_order_generates_task FOREIGN KEY (generates_task_id) "
                + "REFERENCES otp_inspection_task (id)");

    // target 表里不得有指向 source 的外键列。
    assertThat(sql).doesNotContain("ALTER TABLE otp_inspection_task ADD CONSTRAINT");
  }

  @Test
  @DisplayName("DDL 的外键落表与 RelationPlan 的判定逐条一致")
  void ddlPlacementMatchesRelationPlan() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    GeneratorContext ctx =
        new GeneratorContext(
            ontology,
            ontologyDir,
            outputRoot,
            ontology.version(),
            GeneratorContext.computeContentHash(ontologyDir));
    new MigrationGenerator().generate(ctx);

    String sql =
        Files.readString(
            outputRoot.resolve("db/migration/V1__init.sql"), StandardCharsets.UTF_8);

    RelationPlan plan = RelationPlan.of(ontology);
    for (LinkTypeDef link : plan.foreignKeyOwners()) {
      String table = plan.foreignKeyTable(link);
      String column = plan.foreignKeyColumn(link);

      // 外键列必须真实存在于外键表 —— 建表语句里要有它。
      assertThat(sql).as("表 %s 必须含外键列 %s", table, column).contains(column);
      // 外键约束必须挂在 RelationPlan 说的那张表上。
      assertThat(sql)
          .as("外键约束必须落在 %s 表上", table)
          .contains("ALTER TABLE " + table + " ADD CONSTRAINT");
    }
  }
}
