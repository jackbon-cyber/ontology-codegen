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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 种子插入顺序 —— 由<b>实际填充的外键</b>决定，而非 schema 上存在的外键。
 *
 * <p><b>这个测试要回答的问题</b>：本体里存在<b>互为 inverse 的两条 many_to_one</b>
 * （{@code MATCHES_VESSEL} 与 {@code HAS_ORDER}）—— 生成器给它们各建一个外键列，
 * 外键图因此<b>有环</b>。按 schema 拓扑排序时环会让排序退化，
 * 插入顺序<b>无法同时满足两侧约束</b>。
 *
 * <p><b>正确的判据</b>：未被种子填充的外键列恒为 {@code null}，
 * 而外键约束对 {@code null} 不生效 —— <b>没有值的约束不构成依赖</b>。
 * 只看实际填了值的边，图就无环，拓扑序也就存在。
 *
 * <p><b>真的成环怎么办</b>：种子在<b>两个方向上都填了值</b> ——
 * 那是「同一条边存了两遍」，数据自相矛盾，任何插入顺序都救不了。
 * 此时明确报错，不静默取任意顺序。
 */
class SeedInsertionOrderTest {

  private static Path ontologyDir;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                SeedInsertionOrderTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("inverse-ontology").toAbsolutePath().normalize();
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
    Path file = Files.createTempDirectory("insertion-order-case").resolve("seed.yaml");
    Files.writeString(file, yaml, StandardCharsets.UTF_8);
    return new SeedGenerator().render(context(), file);
  }

  /** 从渲染结果里取出 objects 的键顺序 —— 即插入顺序。 */
  private List<String> objectOrder(String json) {
    int start = json.indexOf("\"objects\"");
    int end = json.indexOf('}', json.lastIndexOf(']'));
    String body = json.substring(start, end);
    return java.util.regex.Pattern.compile("\"(otp_[a-z_]+)\":")
        .matcher(body)
        .results()
        .map(result -> result.group(1))
        .toList();
  }

  @Test
  @DisplayName("只标一个方向时按依赖排序 —— 被引用的表排在引用方之前")
  void ordersByFilledForeignKeys() throws IOException {
    String json =
        render(
            "tenant: default\n"
                + "objects:\n"
                + "  otp_terminal:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FAV, terminal_code: T01}\n"
                + "  otp_vessel:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, at_berth: T01}\n"
                + "  otp_control_order:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FC0, order_code: ORD-1, vessel_id: V1,"
                + " matches_vessel: V1}\n");

    List<String> order = objectOrder(json);
    assertThat(order).contains("otp_terminal", "otp_vessel", "otp_control_order");
    // 被引用的表必须在引用方之前 —— 否则插入时会违反外键约束。
    assertThat(order.indexOf("otp_terminal")).isLessThan(order.indexOf("otp_vessel"));
    assertThat(order.indexOf("otp_vessel")).isLessThan(order.indexOf("otp_control_order"));
  }

  @Test
  @DisplayName("只标一个方向时不再成环 —— 外键图按实际填充的边看是无环的")
  void singleDirectionDoesNotFormCycle() throws IOException {
    // 不抛异常即通过 —— 按 schema 排序时这条数据必然无解。
    String json =
        render(
            "tenant: default\n"
                + "objects:\n"
                + "  otp_terminal:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FAV, terminal_code: T01}\n"
                + "  otp_vessel:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, at_berth: T01}\n"
                + "  otp_control_order:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FC0, order_code: ORD-1, vessel_id: V1,"
                + " matches_vessel: V1}\n");

    // 外键值确实写进去了 —— 不是「跳过了标注来回避环」。
    assertThat(json).contains("\"matches_vessel_id\": \"01ARZ3NDEKTSV4RRFFQ69G5FB0\"");
    assertThat(json).contains("\"at_berth_id\": \"01ARZ3NDEKTSV4RRFFQ69G5FAV\"");
  }

  @Test
  @DisplayName("两个方向都标注时报错 —— 同一条边存了两遍，数据自相矛盾")
  void bothDirectionsAnnotatedIsRejected() {
    assertThatThrownBy(
            () ->
                render(
                    "tenant: default\n"
                        + "objects:\n"
                        + "  otp_vessel:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1,"
                        + " has_order: {order_code: ORD-1, vessel_id: V1}}\n"
                        + "  otp_control_order:\n"
                        + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FC0, order_code: ORD-1, vessel_id: V1,"
                        + " matches_vessel: V1}\n"))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("环")
        .hasMessageContaining("otp_vessel")
        .hasMessageContaining("otp_control_order");
  }

  @Test
  @DisplayName("未填值的外键列不构成依赖 —— 空的外键列不参与排序")
  void unfilledForeignKeysDoNotConstrainOrder() throws IOException {
    // 只有 at_berth 被填值：vessel 依赖 terminal，而 control_order 不依赖任何人
    // （它的 matches_vessel 没标）。
    String json =
        render(
            "tenant: default\n"
                + "objects:\n"
                + "  otp_terminal:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FAV, terminal_code: T01}\n"
                + "  otp_vessel:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FB0, vessel_id: V1, at_berth: T01}\n"
                + "  otp_control_order:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FC0, order_code: ORD-1, vessel_id: V1}\n");

    List<String> order = objectOrder(json);
    assertThat(order.indexOf("otp_terminal")).isLessThan(order.indexOf("otp_vessel"));
    // 未标注的边不写外键列 —— 库里是 null，外键约束不生效。
    assertThat(json).doesNotContain("matches_vessel_id");
  }
}
