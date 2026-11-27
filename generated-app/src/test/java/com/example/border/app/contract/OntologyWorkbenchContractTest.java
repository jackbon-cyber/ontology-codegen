package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 契约测试：本体工作台。
 *
 * <h2>这个平台的价值全在「本体可被看见、可被改对」上</h2>
 *
 * <p>本体此前只能用文本编辑器改 —— 改完要跑构建才知道对不对。
 * 本测试守住三条底线：
 *
 * <ol>
 *   <li><b>读得到</b>：本体要素能通过接口浏览出来（树 + 章节内容）；
 *   <li><b>改得对</b>：保存前校验，校验不过原文件不动（错误带行号）；
 *   <li><b>改不了不该改的</b>：非 admin 写被拒；冻结参考区只读。
 * </ol>
 *
 * <h2>为什么「保存前校验」是硬要求</h2>
 *
 * <p>本体是整个应用的唯一真源。界面把它写坏了，损害的不是一条记录，
 * 而是<b>整个应用的行为</b>（实体结构变了、动作契约变了、权限变了）。
 * 所以「先校验、后落盘」不是锦上添花 —— 它是让界面敢用的前提。
 */
@SpringBootTest
@AutoConfigureMockMvc
class OntologyWorkbenchContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "ontology_workbench");
  }

  @Autowired private MockMvc mockMvc;

  /** 本体目录 —— 从测试运行目录反推（测试跑在 generated-app/ 下）。 */
  private static Path ontologyDir() {
    return Path.of("..", "ontology").toAbsolutePath().normalize();
  }

  // ------------------------------------------------------------------
  // 读得到
  // ------------------------------------------------------------------

  @Test
  @DisplayName("本体树能列出所有要素分组 —— 本体要能被看见")
  void ontologyTreeIsListable() throws Exception {
    mockMvc
        .perform(get("/api/v1/ontology/tree"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.exists").value(true))
        .andExpect(jsonPath("$.groups").isArray());

    // 对象类型与动作类型必须在树里 —— 这两类是界面的主菜。
    String tree =
        mockMvc
            .perform(get("/api/v1/ontology/tree"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(tree).contains("object-types");
    assertThat(tree).contains("action-types");
    assertThat(tree).contains("vessel.yaml");
    assertThat(tree).contains("submit-inspection-result.yaml");
  }

  @Test
  @DisplayName("本体概览能报出要素计数 —— 让人知道本体有多大规模")
  void ontologyOverviewReportsCounts() throws Exception {
    mockMvc
        .perform(get("/api/v1/ontology/overview"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.objectTypeCount").value(7))
        .andExpect(jsonPath("$.actionTypeCount").value(10))
        .andExpect(jsonPath("$.roleCount").value(5))
        .andExpect(jsonPath("$.version").value("1.0.0"));
  }

  @Test
  @DisplayName("能读出一个章节的原始 YAML —— 界面要展示原文")
  void sectionContentIsReadable() throws Exception {
    mockMvc
        .perform(get("/api/v1/ontology/sections/object-types/vessel.yaml"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.path").value("object-types/vessel.yaml"))
        .andExpect(jsonPath("$.editable").value(true))
        .andExpect(jsonPath("$.content").value(org.hamcrest.Matchers.containsString("otp_vessel")));
  }

  @Test
  @DisplayName("冻结参考区能读但标记为不可编辑 —— 它是外部契约的快照")
  void referenceIsReadableButNotEditable() throws Exception {
    mockMvc
        .perform(get("/api/v1/ontology/sections/_reference/event-catalog.yaml"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.editable").value(false));
  }

  // ------------------------------------------------------------------
  // 路径安全
  // ------------------------------------------------------------------

  @Test
  @DisplayName("路径穿越被拒绝 —— 界面传来的路径不可信")
  void pathTraversalIsRejected() throws Exception {
    // 试图读到本体目录之外的文件。
    mockMvc
        .perform(get("/api/v1/ontology/sections/..%2F..%2Fpom.xml"))
        .andExpect(status().is4xxClientError());
  }

  // ------------------------------------------------------------------
  // 改得对
  // ------------------------------------------------------------------

  @Test
  @DisplayName("本体校验通过 —— 仓库里的本体本身是好的")
  void ontologyValidatesClean() throws Exception {
    mockMvc
        .perform(post("/api/v1/ontology/validate"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.valid").value(true));
  }

  @Test
  @DisplayName("写坏了的本体被拒 —— 原文件不动，且错误能定位到行")
  void invalidContentIsRejectedAndFileUnchanged() throws Exception {
    Path target = ontologyDir().resolve("object-types/vessel.yaml");
    String original = Files.readString(target, StandardCharsets.UTF_8);

    // 造一个非法本体：identityKeys 指向一个不存在的属性。
    String broken = original.replace("identityKeys: [vessel_id]", "identityKeys: [not_a_property]");

    mockMvc
        .perform(
            put("/api/v1/ontology/sections/object-types/vessel.yaml")
                .header("X-Role", "admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"content\":"
                        + toJson(broken)
                        + "}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.errorCode").value("ONTOLOGY_INVALID"));

    // 关键断言：原文件没被动过。
    assertThat(Files.readString(target, StandardCharsets.UTF_8)).isEqualTo(original);
  }

  @Test
  @DisplayName("YAML 语法写坏了被拒 —— 返回 422 带行号，而不是 500")
  void malformedYamlIsRejectedWithLineNumber() throws Exception {
    Path target = ontologyDir().resolve("object-types/vessel.yaml");
    String original = Files.readString(target, StandardCharsets.UTF_8);

    // 括号不闭合 —— SnakeYAML 在解析阶段就会炸。
    String malformed = original.replace("identityKeys: [vessel_id]", "identityKeys: [vessel_id");

    mockMvc
        .perform(
            put("/api/v1/ontology/sections/object-types/vessel.yaml")
                .header("X-Role", "admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":" + toJson(malformed) + "}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.errorCode").value("ONTOLOGY_INVALID"))
        .andExpect(jsonPath("$.errors[0].file").value("object-types/vessel.yaml"))
        .andExpect(jsonPath("$.errors[0].line").isNumber());

    // 原文件没被动过。
    assertThat(Files.readString(target, StandardCharsets.UTF_8)).isEqualTo(original);
  }

  @Test
  @DisplayName("改了字能存进去 —— 保存往返一致，且文件里其余部分原样保留")
  void validContentIsPersisted() throws Exception {
    Path target = ontologyDir().resolve("object-types/vessel.yaml");
    String original = Files.readString(target, StandardCharsets.UTF_8);

    try {
      // 改一个描述文字 —— 不动结构，只改内容。
      String changed = original.replace("边检对象船舶。", "边检对象船舶（测试改动）。");
      assertThat(changed).isNotEqualTo(original);

      mockMvc
          .perform(
              put("/api/v1/ontology/sections/object-types/vessel.yaml")
                  .header("X-Role", "admin")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"content\":" + toJson(changed) + "}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.path").value("object-types/vessel.yaml"));

      // 读回 —— 内容与写入的一致。
      mockMvc
          .perform(get("/api/v1/ontology/sections/object-types/vessel.yaml"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.content").value(org.hamcrest.Matchers.containsString("（测试改动）")));

      // 关键断言：文件里的注释与格式原样保留 —— 没有被重新序列化。
      String after = Files.readString(target, StandardCharsets.UTF_8);
      assertThat(after).contains("# 主数据：船舶信息来自 MDM");
      assertThat(after).contains("  - {name: vessel_id, type: string, required: true");
    } finally {
      // 还原 —— 测试不应改动仓库里的本体。
      Files.writeString(target, original, StandardCharsets.UTF_8);
    }
  }

  // ------------------------------------------------------------------
  // 改不了不该改的
  // ------------------------------------------------------------------

  @Test
  @DisplayName("非 admin 不能写本体 —— 本体是平台级资产")
  void nonAdminCannotWriteOntology() throws Exception {
    mockMvc
        .perform(
            put("/api/v1/ontology/sections/object-types/vessel.yaml")
                .header("X-Role", "inspector")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"id: hacked\\n\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));
  }

  @Test
  @DisplayName("冻结参考区不可写 —— 改它等于改外部契约，要走评审")
  void referenceIsNotWritable() throws Exception {
    mockMvc
        .perform(
            put("/api/v1/ontology/sections/_reference/event-catalog.yaml")
                .header("X-Role", "admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"frozen: []\\n\"}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));
  }

  @Test
  @DisplayName("非 admin 不能触发生成 —— 生成会改整个应用的代码")
  void nonAdminCannotGenerate() throws Exception {
    mockMvc
        .perform(post("/api/v1/ontology/generate").header("X-Role", "duty_officer"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 把一段文本转成 JSON 字符串字面量。 */
  private static String toJson(String raw) {
    StringBuilder sb = new StringBuilder("\"");
    for (char c : raw.toCharArray()) {
      switch (c) {
        case '"' -> sb.append("\\\"");
        case '\\' -> sb.append("\\\\");
        case '\n' -> sb.append("\\n");
        case '\r' -> sb.append("\\r");
        case '\t' -> sb.append("\\t");
        default -> {
          if (c < 0x20) {
            sb.append(String.format("\\u%04x", (int) c));
          } else {
            sb.append(c);
          }
        }
      }
    }
    return sb.append('"').toString();
  }
}
