package com.example.border.ontology.reference;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

/**
 * 冻结参考提取的验证测试。
 *
 * <p>这三份参考是从既有平台文档人工提取的，提取出错会让后续所有一致性校验失效。
 * 本测试钉住它们的结构与关键值，使提取错误在构建期暴露，而不是在评审时靠肉眼发现。
 */
class ReferenceExtractionTest {

  private static Map<String, Object> mdm;
  private static Map<String, Object> events;
  private static Map<String, Object> iam;

  @BeforeAll
  static void loadReferences() throws IOException {
    Path root = Path.of("..").toAbsolutePath().normalize().resolve("ontology");
    mdm = load(root.resolve("_reference/mdm-object-types.yaml"));
    events = load(root.resolve("_reference/event-catalog.yaml"));
    iam = load(root.resolve("_reference/iam-roles.yaml"));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> load(Path file) throws IOException {
    try (InputStream in = Files.newInputStream(file)) {
      return (Map<String, Object>) new Yaml().load(in);
    }
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> listOf(Map<String, Object> root, String key) {
    return (List<Map<String, Object>>) root.get(key);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> byId(List<Map<String, Object>> rows, String id) {
    return rows.stream()
        .filter(r -> id.equals(r.get("id")))
        .findFirst()
        .orElseThrow(() -> new AssertionError("未找到 id=" + id));
  }

  // ---------- MDM 对象类型表 ----------

  @Test
  @DisplayName("MDM 参考至少含 13 类原定义，且扩展类已标记")
  void mdmContainsOriginalTypesAndMarkedExtension() {
    List<Map<String, Object>> types = listOf(mdm, "objectTypes");

    // §9.2 原 13 类 —— 少于 13 说明提取缺失
    assertThat(types).hasSizeGreaterThanOrEqualTo(14);

    Map<String, Object> disposal = byId(types, "otp_disposal_task");
    assertThat(disposal.get("extension")).isEqualTo(true);
    assertThat((String) disposal.get("extensionRef")).isNotBlank();
  }
  @Test
  @DisplayName("otp_control_order 的身份键是 order_code + vessel_id 复合键")
  void controlOrderIdentityKeysAreComposite() {
    Map<String, Object> order = byId(listOf(mdm, "objectTypes"), "otp_control_order");
    assertThat(order.get("identityKeys")).isEqualTo(List.of("order_code", "vessel_id"));
  }

  @Test
  @DisplayName("otp_inspection_task 的身份键是 task_code")
  void inspectionTaskIdentityKey() {
    Map<String, Object> task = byId(listOf(mdm, "objectTypes"), "otp_inspection_task");
    assertThat(task.get("identityKeys")).isEqualTo(List.of("task_code"));
  }

  @Test
  @DisplayName("每个对象类型的 identityKeys 非空，且域均为港口边检")
  void everyObjectTypeHasIdentityKeysAndDomain() {
    for (Map<String, Object> t : listOf(mdm, "objectTypes")) {
      assertThat((List<?>) t.get("identityKeys")).as("%s 的 identityKeys", t.get("id")).isNotEmpty();
      assertThat((String) t.get("domain")).as("%s 的 domain", t.get("id")).isEqualTo("港口边检");
    }
  }

  // ---------- 事件目录 ----------

  @Test
  @DisplayName("冻结区恰 10 类，与源文档 §23.3.7 一致")
  void frozenCatalogHasExactlyTenEvents() {
    assertThat(listOf(events, "frozen")).hasSize(10);
  }

  @Test
  @DisplayName("每条冻结事件有且仅有一个生产方，且至少一个消费者")
  void frozenEventsSatisfyOrphanCheck() {
    for (Map<String, Object> e : listOf(events, "frozen")) {
      assertThat((String) e.get("producer")).as("%s 的 producer", e.get("eventType")).isNotBlank();
      assertThat((List<?>) e.get("consumers"))
          .as("%s 的 consumers", e.get("eventType"))
          .isNotEmpty();
    }
  }

  @Test
  @DisplayName("待新增申请区每条都有理由、生产方与至少一个消费者")
  void pendingAdditionEventsAreComplete() {
    List<Map<String, Object>> pending = listOf(events, "pendingAddition");
    assertThat(pending).isNotEmpty();

    for (Map<String, Object> e : pending) {
      assertThat((String) e.get("eventType")).isNotBlank();
      assertThat((String) e.get("reason")).as("%s 的 reason", e.get("eventType")).isNotBlank();
      assertThat((String) e.get("proposedProducer"))
          .as("%s 的 proposedProducer", e.get("eventType"))
          .isNotBlank();
      assertThat((List<?>) e.get("proposedConsumers"))
          .as("%s 的 proposedConsumers", e.get("eventType"))
          .isNotEmpty();
    }
  }

  @Test
  @DisplayName("待申请区不含他域事件 —— risk.model.alert.closed 由 RISK 产出")
  void pendingAdditionDoesNotClaimOtherDomainEvent() {
    for (Map<String, Object> e : listOf(events, "pendingAddition")) {
      assertThat(e.get("eventType")).isNotEqualTo("risk.model.alert.closed");
    }
  }

  // ---------- IAM 角色 ----------

  @Test
  @DisplayName("IAM 恰四角色，与源文档 §10.3 一致")
  void iamHasExactlyFourRoles() {
    List<Map<String, Object>> roles = listOf(iam, "iamRoles");
    assertThat(roles).hasSize(4);
    assertThat(roles.stream().map(r -> r.get("id")).toList())
        .containsExactlyInAnyOrder("duty_officer", "inspector", "commander", "admin");
  }

  @Test
  @DisplayName("数据范围默认按 otp_ward 过滤")
  void dataScopeDefaultsToWard() {
    assertThat(iam.get("dataScopeDefault")).isEqualTo("otp_ward");
  }

  @Test
  @DisplayName("内部身份单列，不占 IAM 角色码")
  void internalIdentitiesAreSeparate() {
    List<Map<String, Object>> internal = listOf(iam, "internalIdentities");
    assertThat(internal).isNotEmpty();

    List<String> iamCodes = listOf(iam, "iamRoles").stream().map(r -> (String) r.get("id")).toList();
    for (Map<String, Object> i : internal) {
      assertThat(iamCodes).doesNotContain((String) i.get("id"));
    }
  }

  // ---------- 变更单 ----------

  @Test
  @DisplayName("MDM 扩展变更单存在且含扩展类与身份键")
  void mdmExtensionRequestExists() throws IOException {
    Path root = Path.of("..").toAbsolutePath().normalize();
    Path request = root.resolve("docs/mdm-extension-request.md");
    assertThat(request).exists();

    String content = Files.readString(request);
    assertThat(content).contains("otp_disposal_task");
    assertThat(content).contains("task_code");
  }
}
