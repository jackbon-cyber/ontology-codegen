package com.example.border.ontology.generator.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.loader.LoadException;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 关系标注 → 外键值的<b>解析规则</b>契约测试。
 *
 * <p>外键的被引用列恒为目标表的主键 {@code id}（与实体侧 {@code @JoinColumn} 的默认语义一致），
 * 而种子是人写的 —— 人只能标注业务身份键（如 {@code at_berth: T01}）。
 * 因此生成器必须<b>在目标对象类型的记录中按其 {@code identityKeys} 匹配</b>，
 * 再把匹配到的记录的<b>物理主键 {@code id}</b> 写入外键列。
 *
 * <p>匹配规则（每条各有一个分支）：
 *
 * <ul>
 *   <li>目标对象有<b>恰好一个</b> identityKey ⇒ 标量值按该键匹配；
 *   <li>目标对象有<b>多个</b> identityKeys ⇒ 映射值按全部键的组合匹配；
 *   <li>目标对象<b>没有</b> identityKeys ⇒ 无法按业务键匹配 ⇒ 报错；
 *   <li>匹配不到 ⇒ 报错（SHALL NOT 静默写入悬空外键值）；
 *   <li>匹配到多条 ⇒ 报错（关系标注有歧义，SHALL NOT 静默取第一条）；
 *   <li>目标对象类型在种子中<b>完全没有记录</b> ⇒ 报错。
 * </ul>
 */
class RelationAnnotationResolutionTest {

  private static Path ontologyDir;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                RelationAnnotationResolutionTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("relation-ontology").toAbsolutePath().normalize();
  }

  private GeneratorContext context() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    return new GeneratorContext(
        ontology,
        ontologyDir,
        ontologyDir,
        ontology.version(),
        GeneratorContext.computeContentHash(ontologyDir));
  }

  /** 渲染一份临时种子文件，返回其 JSON 文本。 */
  private String render(String yaml) throws IOException {
    Path file = Files.createTempDirectory("relation-case").resolve("seed.yaml");
    Files.writeString(file, yaml, StandardCharsets.UTF_8);
    return new SeedGenerator().render(context(), file);
  }

  @Test
  @DisplayName("单身份键目标：标量标注按该键匹配到目标记录的主键 id")
  void singleIdentityKeyResolvesToTargetPrimaryKey() throws IOException {
    String json =
        render(
            "tenant: default\n"
                + "objects:\n"
                + "  otp_terminal:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FAV, terminal_code: T01}\n"
                + "  otp_vessel:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, at_berth: T01}\n");

    assertThat(json).contains("\"at_berth_id\": \"01ARZ3NDEKTSV4RRFFQ69G5FAV\"");
    // 标注值本身不得落到外键列上。
    assertThat(json).doesNotContain("\"at_berth_id\": \"T01\"");
  }

  @Test
  @DisplayName("多身份键目标：映射标注按全部身份键的组合匹配到目标记录的主键 id")
  void multipleIdentityKeysResolveByKeyCombination() throws IOException {
    String json =
        render(
            "tenant: default\n"
                + "objects:\n"
                + "  otp_control_order:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FC0, order_code: ORD-1, vessel_id: V1}\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FC1, order_code: ORD-2, vessel_id: V1}\n"
                + "  otp_vessel:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1,"
                + " has_order: {order_code: ORD-2, vessel_id: V1}}\n");

    // 必须命中组合完全一致的那条（ORD-2），而不是同 vessel_id 的第一条。
    assertThat(json).contains("\"has_order_id\": \"01ARZ3NDEKTSV4RRFFQ69G5FC1\"");
    assertThat(json).doesNotContain("\"has_order_id\": \"01ARZ3NDEKTSV4RRFFQ69G5FC0\"");
  }

  @Test
  @DisplayName("匹配不到目标记录时报错 —— 不静默写入悬空外键值")
  void unmatchedRelationAnnotationIsRejected() throws IOException {
    assertThatThrownBy(
            () ->
                render(
                    "tenant: default\n"
                        + "objects:\n"
                        + "  otp_terminal:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FAV, terminal_code: T01}\n"
                        + "  otp_vessel:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, at_berth: T99}\n"))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("at_berth")
        .hasMessageContaining("T99")
        .hasMessageContaining("otp_terminal")
        .hasMessageContaining("匹配不到");
  }

  @Test
  @DisplayName("匹配到多条目标记录时报错 —— 关系标注有歧义，不静默取第一条")
  void ambiguousRelationAnnotationIsRejected() throws IOException {
    assertThatThrownBy(
            () ->
                render(
                    "tenant: default\n"
                        + "objects:\n"
                        + "  otp_terminal:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FAV, terminal_code: T01}\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FAW, terminal_code: T01}\n"
                        + "  otp_vessel:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, at_berth: T01}\n"))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("at_berth")
        .hasMessageContaining("T01")
        .hasMessageContaining("otp_terminal")
        .hasMessageContaining("多条");
  }

  @Test
  @DisplayName("目标对象没有 identityKeys 时报错 —— 无法按业务键匹配")
  void targetWithoutIdentityKeysIsRejected() throws IOException {
    assertThatThrownBy(
            () ->
                render(
                    "tenant: default\n"
                        + "objects:\n"
                        + "  otp_anchor:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FD0, anchor_name: A1}\n"
                        + "  otp_vessel:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, moored_at: A1}\n"))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("moored_at")
        .hasMessageContaining("otp_anchor")
        .hasMessageContaining("身份键");
  }

  @Test
  @DisplayName("目标对象类型在种子中完全没有记录时报错")
  void targetWithoutAnyRecordIsRejected() throws IOException {
    assertThatThrownBy(
            () ->
                render(
                    "tenant: default\n"
                        + "objects:\n"
                        + "  otp_vessel:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, at_berth: T01}\n"))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("at_berth")
        .hasMessageContaining("otp_terminal")
        .hasMessageContaining("没有记录");
  }
}
