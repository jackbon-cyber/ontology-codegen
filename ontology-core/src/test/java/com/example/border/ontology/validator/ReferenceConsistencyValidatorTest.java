package com.example.border.ontology.validator;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 一致性校验器的验证测试。
 *
 * <p>本类校验的是**本体 vs 冻结参考**的一致性（MDM 对象类型表 / 关系白名单 / 事件目录），
 * 与 {@link OntologyValidatorTest} 覆盖的「本体内部」一致性互补而不重复。
 *
 * <p>每个 fixture 是 {@code consistency/<场景>/} 下的独立本体目录，共享同一份冻结参考
 * {@code consistency/_reference/}（加载器在本体目录下找不到 {@code _reference/} 时回落到同级目录）。
 *
 * <p><b>单向性</b>：白名单中存在而本体未声明的关系**不构成失败** ——
 * 冻结参考是源文档 §9.2 的全量提取，本体只需声明闭环所需的那几条。
 */
class ReferenceConsistencyValidatorTest {

  private static Path resources;

  @BeforeAll
  static void locateResources() throws URISyntaxException {
    resources =
        Path.of(
                ReferenceConsistencyValidatorTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
  }

  /** 解析 {@code consistency/<name>/} fixture 目录。 */
  private static Path fixture(String name) {
    return resources.resolve("consistency").resolve(name).toAbsolutePath().normalize();
  }

  private static Ontology load(String name) {
    return new OntologyLoader().load(fixture(name));
  }

  private static ValidationResult validate(String name) {
    Path dir = fixture(name);
    return new ReferenceConsistencyValidator().validate(load(name), dir);
  }

  /** 取出与给定 itemId 匹配的第一条错误。 */
  private static ValidationError errorFor(ValidationResult result, String itemId) {
    List<ValidationError> matched =
        result.errors().stream().filter(e -> itemId.equals(e.itemId())).toList();
    assertThat(matched)
        .as("itemId=%s 的错误，实际错误集为 %s", itemId, result.describeAll())
        .hasSize(1);
    return matched.get(0);
  }

  // ---------- 场景 1：Object Type id 不在 MDM 表 ----------

  @Test
  @DisplayName("Object Type id 不在 MDM 冻结参考中时报错，提示需走 MDM 扩展变更单")
  void reportsObjectTypeNotInMdmTable() {
    ValidationResult result = validate("inconsistent");

    ValidationError error = errorFor(result, "otp_foo");
    assertThat(error.file()).isEqualTo("object-types/foo.yaml");
    // 行号锚点 = keyAndValue("id", "otp_foo") → foo.yaml 第 1 行 `id: otp_foo` 的键所在行。
    assertThat(error.line()).as("行号应定位到 foo.yaml 第 1 行的 id 键").isEqualTo(1);
    assertThat(error.reason()).contains("otp_foo");
    assertThat(error.reason()).contains("需走 MDM 扩展变更单");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 场景 2：identityKeys 与 MDM 表不一致 ----------

  @Test
  @DisplayName("identityKeys 与 MDM 冻结参考不一致时报错，reason 含两边的实际值")
  void reportsIdentityKeysMismatch() {
    ValidationResult result = validate("inconsistent");

    ValidationError error = errorFor(result, "otp_control_order");
    assertThat(error.file()).isEqualTo("object-types/order.yaml");
    // 行号锚点 = keyOnly("identityKeys") → order.yaml 第 4 行 `identityKeys: [order_code]` 的键所在行。
    assertThat(error.line()).as("行号应定位到 order.yaml 第 4 行的 identityKeys 键").isEqualTo(4);
    assertThat(error.reason()).contains("identityKeys");
    // 本体声明 [order_code]，MDM 表为 [order_code, vessel_id] —— 两个实际值都要出现在 reason 里。
    assertThat(error.reason()).contains("order_code");
    assertThat(error.reason()).contains("vessel_id");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 场景 3：Link 三元组不在白名单内 ----------

  @Test
  @DisplayName("Link 的 target 与白名单不符时报错，reason 含白名单中的正确 target")
  void reportsLinkTargetNotInWhitelist() {
    ValidationResult result = validate("inconsistent");

    ValidationError error = errorFor(result, "BELONGS_TO_WARD");
    assertThat(error.file()).isEqualTo("link-types/relations.yaml");
    // 行号锚点 = keyAndValue("target", "otp_person") → relations.yaml 第 5 行 `target: otp_person` 的键所在行。
    assertThat(error.line()).as("行号应定位到 relations.yaml 第 5 行的 target 键").isEqualTo(5);
    assertThat(error.reason()).contains("otp_person");
    assertThat(error.reason()).contains("otp_ward");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 场景 4：产出事件既不在 frozen 也不在 pendingAddition ----------

  @Test
  @DisplayName("产出事件不在冻结目录也不在待新增申请区时报错")
  void reportsUnregisteredEvent() {
    ValidationResult result = validate("inconsistent");

    ValidationError error = errorFor(result, "emitUnknownEvent");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    // 行号锚点 = keyAndValue("type", "border.unknown.thing") → actions.yaml 第 17 行事件 type 键所在行。
    assertThat(error.line()).as("行号应定位到 actions.yaml 第 17 行的事件 type 键").isEqualTo(17);
    assertThat(error.reason()).contains("border.unknown.thing");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 场景 5：他域 producer 的事件 ----------

  @Test
  @DisplayName("产出他域事件时报错，reason 说明该事件由 RISK 域产出")
  void reportsForeignDomainEvent() {
    ValidationResult result = validate("inconsistent");

    ValidationError error = errorFor(result, "emitForeignEvent");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    // 行号锚点 = keyAndValue("type", "risk.model.alert.closed") → actions.yaml 第 35 行事件 type 键所在行。
    assertThat(error.line()).as("行号应定位到 actions.yaml 第 35 行的事件 type 键").isEqualTo(35);
    assertThat(error.reason()).contains("risk.model.alert.closed");
    assertThat(error.reason()).contains("由 RISK 域产出");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 场景 6：扩展类的变更单文件不存在 ----------

  @Test
  @DisplayName("扩展类的 extensionRef 指向的文件不存在时报错")
  void reportsExtensionRefFileMissing() {
    ValidationResult result = validate("inconsistent");

    ValidationError error = errorFor(result, "otp_disposal_task");
    assertThat(error.file()).isEqualTo("object-types/disposal.yaml");
    // 行号锚点 = keyAndValue("extensionRef", ref) → disposal.yaml 第 6 行 extensionRef 键所在行。
    assertThat(error.line()).as("行号应定位到 disposal.yaml 第 6 行的 extensionRef 键").isEqualTo(6);
    assertThat(error.reason()).contains("docs/missing-extension-request.md");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 场景 7：与冻结参考完全一致的本体零错误 ----------

  @Test
  @DisplayName("与冻结参考一致的本体零错误；白名单中未被本体声明的关系不构成失败")
  void acceptsConsistentOntology() {
    ValidationResult result = validate("consistent");

    assertThat(result.errors()).as("错误集: %s", result.describeAll()).isEmpty();
    assertThat(result.isValid()).isTrue();
  }

  @Test
  @DisplayName("产出事件在待新增申请区中不报错，但产生一条告警")
  void warnsOnPendingAdditionEvent() {
    ValidationResult result = validate("consistent");

    assertThat(result.errors()).as("错误集: %s", result.describeAll()).isEmpty();
    assertThat(result.warnings()).anySatisfy(w -> assertThat(w).contains("otp.task.created"));
  }

  // ---------- 场景 8：事件变更申请单 ----------

  @Test
  @DisplayName("产出事件在待新增申请区中时生成变更申请单，内容含类型、理由、生产方与消费者")
  void generatesEventChangeRequest(@TempDir Path tempDir) throws IOException {
    Ontology ontology = load("consistent");
    Path output = tempDir.resolve("docs").resolve("event-change-requests.md");

    boolean generated = new EventChangeRequestGenerator().generate(ontology, output);

    assertThat(generated).isTrue();
    assertThat(output).exists();
    String content = Files.readString(output, StandardCharsets.UTF_8);
    assertThat(content).contains("otp.task.created");
    assertThat(content).contains("查验任务创建需独立事件以支撑工作台待办触发。");
    assertThat(content).contains("BORDER");
    assertThat(content).contains("BORDER轻量统计");
  }

  @Test
  @DisplayName("没有产出待新增申请区的事件时不生成申请单，返回 false")
  void skipsEventChangeRequestWhenNoPendingEvent() {
    Ontology ontology = load("branch-missing");
    Path output = fixture("branch-missing").resolve("docs").resolve("event-change-requests.md");

    boolean generated = new EventChangeRequestGenerator().generate(ontology, output);

    assertThat(generated).isFalse();
    assertThat(output).doesNotExist();
  }

  // ---------- 分支级行号定位：多个分支产出同一个事件类型 ----------

  @Test
  @DisplayName("MISS 分支的事件未登记时，行号指向 MISS 分支而不是 HIT 分支")
  void locatesUnregisteredEventInOffendingBranch() {
    // fixture 的两个分支产出<b>完全相同</b>的事件类型 border.unknown.thing ——
    // 按 Action 作用域定位 keyAndValue("type", …) 会命中第一个（HIT）分支的行号，
    // 那是「精确但错误」的定位（指向一个本身没问题的分支）。
    ValidationResult result = validate("branch-shared-event-type");

    List<ValidationError> matched =
        result.errors().stream().filter(e -> "submitResult".equals(e.itemId())).toList();
    assertThat(matched)
        .as("错误集: %s", result.describeAll())
        .hasSize(2); // HIT 分支与 MISS 分支各有一个未登记事件
    assertThat(matched).allSatisfy(e -> assertThat(e.file()).isEqualTo("action-types/actions.yaml"));

    // HIT 分支的事件 type 键在第 20 行，MISS 分支的事件 type 键在第 27 行。
    assertThat(matched)
        .extracting(ValidationError::line)
        .containsExactlyInAnyOrder(20, 27);
  }

  @Test
  @DisplayName("MISS 分支的跨域事件行号指向 MISS 分支，而不是 HIT 分支")
  void locatesForeignDomainEventInOffendingBranch() {
    ValidationResult result = validate("branch-shared-event-type");

    List<ValidationError> matched =
        result.errors().stream().filter(e -> "submitForeign".equals(e.itemId())).toList();
    assertThat(matched)
        .as("错误集: %s", result.describeAll())
        .hasSize(2);
    assertThat(matched).allSatisfy(e -> assertThat(e.reason()).contains("由 RISK 域产出"));

    // HIT 分支的跨域事件 type 键在第 44 行，MISS 分支的在第 51 行。
    assertThat(matched)
        .extracting(ValidationError::line)
        .containsExactlyInAnyOrder(44, 51);
  }

  // ---------- 分支覆盖 ----------

  @Test
  @DisplayName("outcome.field 指向枚举字段但分支未覆盖全部取值时报错")
  void reportsUncoveredEnumValue() {
    ValidationResult result = validate("branch-missing");

    ValidationError error = errorFor(result, "submitResult");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    // 行号锚点 = valueOnly("MISS") → actions.yaml 第 8 行枚举 `[HIT, MISS]` 中 MISS 取值所在行。
    assertThat(error.line()).as("行号应定位到 actions.yaml 第 8 行的枚举取值 MISS").isEqualTo(8);
    assertThat(error.reason()).contains("MISS");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("分支的 events 为空时报错")
  void reportsEmptyBranchEvents() {
    ValidationResult result = validate("branch-empty-events");

    ValidationError error = errorFor(result, "submitResult");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    // 行号锚点 = 分支内 keyOnly("events") → actions.yaml 第 26 行 `events: []`（MISS 分支，即出问题的那一个分支）的键所在行。
    assertThat(error.line()).as("行号应定位到 actions.yaml 第 26 行 MISS 分支的 events 键").isEqualTo(26);
    assertThat(error.reason()).contains("events");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 错误分组：INTERNAL_FILE 哨兵必须先识别 ----------

  @Test
  @DisplayName("按文件分组时，校验器内部的哨兵值单独成组，不混入真实文件")
  void groupsInternalErrorsSeparately() {
    ValidationResult result =
        new ValidationResult(
            List.of(
                new ValidationError(
                    "otp_foo",
                    "object-types/foo.yaml",
                    3,
                    "对象类型 otp_foo 不在 MDM 冻结参考的对象类型表中",
                    "走 MDM 扩展变更单"),
                new ValidationError(
                    "objectTypes",
                    ValidationError.INTERNAL_FILE,
                    ValidationError.UNKNOWN_LINE,
                    "校验 objectTypes 时发生内部异常",
                    "反馈缺陷")));

    Map<String, List<ValidationError>> grouped = ReferenceConsistencyValidator.errorsByFile(result);

    assertThat(grouped).containsOnlyKeys("object-types/foo.yaml", ValidationError.INTERNAL_FILE);
    assertThat(grouped.get("object-types/foo.yaml")).hasSize(1);
    assertThat(grouped.get(ValidationError.INTERNAL_FILE)).hasSize(1);
    assertThat(grouped.get(ValidationError.INTERNAL_FILE).get(0).hasLine()).isFalse();
  }

  // ---------- 校验器可复用性 ----------

  @Test
  @DisplayName("同一个校验器实例连续校验两个本体，第二次不残留第一次的结果")
  void isReusableAcrossValidations() {
    ReferenceConsistencyValidator validator = new ReferenceConsistencyValidator();

    ValidationResult first = validator.validate(load("inconsistent"), fixture("inconsistent"));
    ValidationResult second = validator.validate(load("consistent"), fixture("consistent"));

    assertThat(first.errors()).isNotEmpty();
    assertThat(second.errors()).as("错误集: %s", second.describeAll()).isEmpty();
  }
}
