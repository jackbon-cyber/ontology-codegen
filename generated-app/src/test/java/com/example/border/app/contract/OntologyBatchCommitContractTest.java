package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * 契约测试：本体工作台的<b>批量提交</b>。
 *
 * <h2>它守住什么</h2>
 *
 * <p><b>本体平台必须能新增要素</b> —— 不能只会改已有文件。
 * 而新增一个要素天然是多文件改动（新文件 + 声明 + 权限），
 * 单文件保存会陷入鸡生蛋死锁。本测试守住这条链路的三个底线：
 *
 * <ol>
 *   <li><b>能新增</b>：三处改动一次提交 → 全部落盘，运行时可调用；
 *   <li><b>原子性</b>：批次里只要有一处不合法 → <b>一处都不落盘</b>；
 *   <li><b>能删除</b>：删文件 + 删声明一起提交 → 删干净，不留悬空引用。
 * </ol>
 *
 * <p><b>为什么原子性是硬要求</b>：批次写到一半失败会留下
 * 「新文件写了、声明没加」的半成品本体 —— 那正是校验器最不允许、
 * 也最难手工排查的状态。宁可什么都不改，让人重试。
 */
@SpringBootTest
@AutoConfigureMockMvc
class OntologyBatchCommitContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "ontology_batch_commit");
  }

  @Autowired private MockMvc mockMvc;

  /** 本体目录 —— 从测试运行目录反推（测试跑在 generated-app/ 下）。 */
  private static Path ontologyDir() {
    return Path.of("..", "ontology").toAbsolutePath().normalize();
  }

  /** 探针动作的 YAML —— 自成一体，不被任何生命周期转换引用，删它不会留悬空引用。 */
  private static final String PROBE_ACTION_YAML =
      """
      id: probeBatchAction
      name: 批量提交探针动作
      target: otp_control_order
      targetKey: order_code
      riskLevel: R1
      summary: >
        用于验证批量提交能否新增一个动作。
      request:
        properties:
          - {name: order_code, type: string, required: true, description: 布控指令编号}
      authorization:
        allow: [duty_officer]
        deny: []
        requireApproval: false
      effects:
        update:
          object: otp_control_order
          set:
            status: {const: ACTIVE}
        create: []
        links: []
      outcome:
        field: request.order_code
        outcomes:
          - when: {exists: true}
            then:
              pendingActions: []
              requiredApproval: []
              events:
                - {type: otp.workflow.changed,
                   payload: {orderCode: {from: request.order_code}, status: {const: ACTIVE}}}
      audit:
        logFields: [order_code]
      """;

  // ------------------------------------------------------------------
  // 能新增
  // ------------------------------------------------------------------

  @Test
  @DisplayName("批量提交能新增一个动作 —— 声明、文件、权限三处一次落盘")
  void batchCommitCreatesAction() throws Exception {
    Path actionFile = ontologyDir().resolve("action-types/probe-batch-action.yaml");
    Path descriptorFile = ontologyDir().resolve("ontology.yaml");
    Path rolesFile = ontologyDir().resolve("roles.yaml");

    String descriptorOriginal = Files.readString(descriptorFile, StandardCharsets.UTF_8);
    String rolesOriginal = Files.readString(rolesFile, StandardCharsets.UTF_8);
    assertThat(Files.exists(actionFile)).isFalse();

    try {
      String descriptorChanged =
          insertLineAfter(descriptorOriginal, "  - mark-order-disposed.yaml", "  - probe-batch-action.yaml");
      String rolesChanged =
          insertLineAfter(
              rolesOriginal,
              "    permissions: [read:*, execute:createInspectionTask, execute:assignInspectionTask,",
              "                   execute:probeBatchAction,");

      List<Map<String, String>> changes = new ArrayList<>();
      changes.add(change("action-types/probe-batch-action.yaml", "CREATE", PROBE_ACTION_YAML));
      changes.add(change("ontology.yaml", "UPDATE", descriptorChanged));
      changes.add(change("roles.yaml", "UPDATE", rolesChanged));

      mockMvc
          .perform(
              post("/api/v1/ontology/changes")
                  .header("X-Role", "admin")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(batchPayload(changes)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.changedFiles").isArray())
          .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("3 处改动")));

      // 三处都落盘了。
      assertThat(Files.exists(actionFile)).isTrue();
      assertThat(Files.readString(descriptorFile, StandardCharsets.UTF_8))
          .contains("probe-batch-action.yaml");
      assertThat(Files.readString(rolesFile, StandardCharsets.UTF_8))
          .contains("execute:probeBatchAction");
    } finally {
      restore(descriptorFile, descriptorOriginal);
      restore(rolesFile, rolesOriginal);
      Files.deleteIfExists(actionFile);
    }
  }

  @Test
  @DisplayName("新增的动作能被热加载接管 —— 不只是文件落了盘")
  void newlyAddedActionBecomesCallableAfterReload() throws Exception {
    Path actionFile = ontologyDir().resolve("action-types/probe-batch-action.yaml");
    Path descriptorFile = ontologyDir().resolve("ontology.yaml");
    Path rolesFile = ontologyDir().resolve("roles.yaml");

    String descriptorOriginal = Files.readString(descriptorFile, StandardCharsets.UTF_8);
    String rolesOriginal = Files.readString(rolesFile, StandardCharsets.UTF_8);

    try {
      String descriptorChanged =
          insertLineAfter(descriptorOriginal, "  - mark-order-disposed.yaml", "  - probe-batch-action.yaml");
      String rolesChanged =
          insertLineAfter(
              rolesOriginal,
              "    permissions: [read:*, execute:createInspectionTask, execute:assignInspectionTask,",
              "                   execute:probeBatchAction,");

      List<Map<String, String>> changes = new ArrayList<>();
      changes.add(change("action-types/probe-batch-action.yaml", "CREATE", PROBE_ACTION_YAML));
      changes.add(change("ontology.yaml", "UPDATE", descriptorChanged));
      changes.add(change("roles.yaml", "UPDATE", rolesChanged));

      mockMvc
          .perform(
              post("/api/v1/ontology/changes")
                  .header("X-Role", "admin")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(batchPayload(changes)))
          .andExpect(status().isOk());

      // 热加载 —— 新动作应当被解释器接管。
      mockMvc
          .perform(post("/api/v1/ontology/reload").header("X-Role", "admin"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.addedActions").value(org.hamcrest.Matchers.hasItem("probeBatchAction")));

      // 运行时状态里应当能看到它。
      mockMvc
          .perform(get("/api/v1/ontology/runtime-status"))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath("$.interpretedActions")
                  .value(org.hamcrest.Matchers.hasItem("probeBatchAction")));
    } finally {
      // 还原本体后重载 —— 否则运行时留着已删除的动作。
      restore(descriptorFile, descriptorOriginal);
      restore(rolesFile, rolesOriginal);
      Files.deleteIfExists(actionFile);
      mockMvc.perform(post("/api/v1/ontology/reload").header("X-Role", "admin"));
    }
  }

  // ------------------------------------------------------------------
  // 原子性
  // ------------------------------------------------------------------

  @Test
  @DisplayName("批次里有一处不合法 → 一处都不落盘 —— 不留半成品本体")
  void invalidBatchIsRejectedAtomically() throws Exception {
    Path descriptorFile = ontologyDir().resolve("ontology.yaml");
    Path rolesFile = ontologyDir().resolve("roles.yaml");
    Path actionFile = ontologyDir().resolve("action-types/probe-batch-action.yaml");

    String descriptorOriginal = Files.readString(descriptorFile, StandardCharsets.UTF_8);
    String rolesOriginal = Files.readString(rolesFile, StandardCharsets.UTF_8);

    try {
      // 这次**故意不给 roles.yaml 加执行权** —— 校验器应当拒绝。
      String descriptorChanged =
          insertLineAfter(descriptorOriginal, "  - mark-order-disposed.yaml", "  - probe-batch-action.yaml");

      List<Map<String, String>> changes = new ArrayList<>();
      changes.add(change("action-types/probe-batch-action.yaml", "CREATE", PROBE_ACTION_YAML));
      changes.add(change("ontology.yaml", "UPDATE", descriptorChanged));
      changes.add(change("roles.yaml", "UPDATE", rolesOriginal));

      mockMvc
          .perform(
              post("/api/v1/ontology/changes")
                  .header("X-Role", "admin")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(batchPayload(changes)))
          .andExpect(status().isUnprocessableEntity())
          .andExpect(jsonPath("$.errorCode").value("ONTOLOGY_INVALID"));

      // 关键断言：三处都没被动过。
      assertThat(Files.exists(actionFile)).isFalse();
      assertThat(Files.readString(descriptorFile, StandardCharsets.UTF_8)).isEqualTo(descriptorOriginal);
      assertThat(Files.readString(rolesFile, StandardCharsets.UTF_8)).isEqualTo(rolesOriginal);
    } finally {
      restore(descriptorFile, descriptorOriginal);
      restore(rolesFile, rolesOriginal);
      Files.deleteIfExists(actionFile);
    }
  }

  // ------------------------------------------------------------------
  // 能删除
  // ------------------------------------------------------------------

  @Test
  @DisplayName("批量提交能删除一个动作 —— 文件与声明一起清干净")
  void batchCommitDeletesAction() throws Exception {
    Path actionFile = ontologyDir().resolve("action-types/probe-batch-action.yaml");
    Path descriptorFile = ontologyDir().resolve("ontology.yaml");
    Path rolesFile = ontologyDir().resolve("roles.yaml");

    String descriptorOriginal = Files.readString(descriptorFile, StandardCharsets.UTF_8);
    String rolesOriginal = Files.readString(rolesFile, StandardCharsets.UTF_8);

    try {
      // 先造出这个动作。
      Files.createDirectories(actionFile.getParent());
      Files.writeString(actionFile, PROBE_ACTION_YAML, StandardCharsets.UTF_8);
      String descriptorChanged =
          insertLineAfter(descriptorOriginal, "  - mark-order-disposed.yaml", "  - probe-batch-action.yaml");
      String rolesChanged =
          insertLineAfter(
              rolesOriginal,
              "    permissions: [read:*, execute:createInspectionTask, execute:assignInspectionTask,",
              "                   execute:probeBatchAction,");
      Files.writeString(descriptorFile, descriptorChanged, StandardCharsets.UTF_8);
      Files.writeString(rolesFile, rolesChanged, StandardCharsets.UTF_8);

      // 一次提交：删文件 + 删声明 + 删权限。
      String descriptorBack = removeLine(descriptorChanged, "  - probe-batch-action.yaml");
      String rolesBack =
          removeLine(rolesChanged, "                   execute:probeBatchAction,");

      List<Map<String, String>> changes = new ArrayList<>();
      changes.add(change("action-types/probe-batch-action.yaml", "DELETE", null));
      changes.add(change("ontology.yaml", "UPDATE", descriptorBack));
      changes.add(change("roles.yaml", "UPDATE", rolesBack));

      mockMvc
          .perform(
              post("/api/v1/ontology/changes")
                  .header("X-Role", "admin")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(batchPayload(changes)))
          .andExpect(status().isOk());

      assertThat(Files.exists(actionFile)).isFalse();
      assertThat(Files.readString(descriptorFile, StandardCharsets.UTF_8))
          .doesNotContain("probe-batch-action.yaml");
    } finally {
      restore(descriptorFile, descriptorOriginal);
      restore(rolesFile, rolesOriginal);
      Files.deleteIfExists(actionFile);
    }
  }

  // ------------------------------------------------------------------
  // 权限与边界
  // ------------------------------------------------------------------

  @Test
  @DisplayName("非 admin 不能批量提交 —— 本体是平台级资产")
  void nonAdminCannotCommitBatch() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/ontology/changes")
                .header("X-Role", "inspector")
                .contentType(MediaType.APPLICATION_JSON)
                .content(batchPayload(List.of(change("ontology.yaml", "UPDATE", "id: x\n")))))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));
  }

  @Test
  @DisplayName("空批次被拒 —— 没有要提交的东西就是错误请求")
  void emptyBatchIsRejected() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/ontology/changes")
                .header("X-Role", "admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"changes\":[]}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("冻结参考区不能批量提交 —— 改它等于改外部契约")
  void referenceCannotBeCommitted() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/ontology/changes")
                .header("X-Role", "admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    batchPayload(
                        List.of(change("_reference/event-catalog.yaml", "UPDATE", "frozen: []\n")))))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"));
  }

  @Test
  @DisplayName("路径穿越在批量提交里同样被拒 —— 候选路径不可信")
  void pathTraversalIsRejectedInBatch() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/ontology/changes")
                .header("X-Role", "admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    batchPayload(List.of(change("../pom.xml", "UPDATE", "hacked\n")))))
        .andExpect(status().is4xxClientError());
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 构造一处改动。 */
  private static Map<String, String> change(String path, String operation, String content) {
    Map<String, String> item = new LinkedHashMap<>();
    item.put("path", path);
    item.put("operation", operation);
    item.put("content", content);
    return item;
  }

  /**
   * 在指定行之后插入一行。
   *
   * <p><b>为什么要这么绕</b>：本体文件在 Windows 上是 CRLF、在 Linux 上是 LF。
   * 直接用 {@code replace(锚点, 锚点 + "\n" + 新行)} 会插入一个与文件其余部分
   * 不一致的换行符 —— 本地能过、CI 上炸。这里按文件<b>实际</b>的换行符来插。
   *
   * @param text 原文本
   * @param anchor 锚点行内容（不含换行符）
   * @param newLine 要插入的行内容
   * @return 插入后的文本
   */
  private static String insertLineAfter(String text, String anchor, String newLine) {
    String separator = detectSeparator(text);
    String needle = anchor + separator;
    int index = text.indexOf(needle);
    if (index < 0) {
      // 锚点在文件最后一行，没有尾随换行符。
      return text + separator + newLine;
    }
    int insertAt = index + needle.length();
    return text.substring(0, insertAt) + newLine + separator + text.substring(insertAt);
  }

  /**
   * 删掉一整行（含其后的换行符）。
   *
   * @param text 原文本
   * @param lineContent 要删除的行内容（不含换行符）
   * @return 删除后的文本
   */
  private static String removeLine(String text, String lineContent) {
    String separator = detectSeparator(text);
    String needle = lineContent + separator;
    int index = text.indexOf(needle);
    if (index >= 0) {
      return text.substring(0, index) + text.substring(index + needle.length());
    }
    // 最后一行的情形 —— 它后面没有换行符。
    int lastIndex = text.lastIndexOf(lineContent);
    if (lastIndex >= 0) {
      return text.substring(0, lastIndex) + text.substring(lastIndex + lineContent.length());
    }
    return text;
  }

  /** 探测文本使用的换行符。 */
  private static String detectSeparator(String text) {
    return text.contains("\r\n") ? "\r\n" : "\n";
  }

  /** 把改动清单拼成请求体。 */
  private static String batchPayload(List<Map<String, String>> changes) {
    StringBuilder sb = new StringBuilder("{\"changes\":[");
    for (int i = 0; i < changes.size(); i++) {
      if (i > 0) {
        sb.append(',');
      }
      Map<String, String> item = changes.get(i);
      sb.append("{\"path\":").append(toJson(item.get("path")));
      sb.append(",\"operation\":").append(toJson(item.get("operation")));
      sb.append(",\"content\":").append(toJson(item.get("content")));
      sb.append('}');
    }
    return sb.append("]}").toString();
  }

  /** 还原文件。 */
  private static void restore(Path file, String original) throws Exception {
    Files.writeString(file, original, StandardCharsets.UTF_8);
  }

  /** 把一段文本转成 JSON 字符串字面量。 */
  private static String toJson(String raw) {
    if (raw == null) {
      return "null";
    }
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
