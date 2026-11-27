package com.example.border.ontology.generator.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.generator.spring.RelationPlan;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.Ontology;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Task 6 侧的<b>编译期</b>复用证明。
 *
 * <p>本测试类位于 {@code com.example.border.ontology.generator.migration} 包 ——
 * 与 Task 6 未来的实现同包。它<b>直接调用</b> {@link RelationPlan} 的 public 成员，
 * 因此只要这些成员的可见性再次被收窄，本类就<b>编译不过</b>：
 * 这是一条比反射断言更强的守护（反射断言要等到运行时才发现）。
 *
 * <p>它同时固化 Task 6 依赖的语义：外键归属判定只能来自 {@code RelationPlan}，
 * 不得在本包内重写一套。
 */
class RelationPlanReuseContractTest {

  private static Path ontologyDir;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                RelationPlanReuseContractTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("ontology").toAbsolutePath().normalize();
  }

  @Test
  @DisplayName("Task 6 可跨包复用 RelationPlan 判定外键归属，无需自行重写")
  void task6CanReuseRelationPlanAcrossPackages() throws Exception {
    Ontology ontology = new OntologyLoader().load(ontologyDir);

    RelationPlan plan = RelationPlan.of(ontology);
    List<LinkTypeDef> owners = plan.foreignKeyOwners();

    assertThat(owners).as("本体里应当有持外键的关系").isNotEmpty();
    for (LinkTypeDef link : owners) {
      assertThat(plan.foreignKeyTable(link))
          .as("外键所在表名必须由 RelationPlan 给出（恒为 source 表）")
          .isNotBlank();
      assertThat(plan.foreignKeyColumn(link))
          .as("外键列名必须由 RelationPlan 给出（同一关系只有一个外键列）")
          .endsWith("_id");
    }
  }
}
