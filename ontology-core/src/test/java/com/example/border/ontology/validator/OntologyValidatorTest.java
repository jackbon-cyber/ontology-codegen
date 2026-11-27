package com.example.border.ontology.validator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.ontology.loader.LoadException;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.OntologySources;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 本体校验器的验证测试。
 *
 * <p>每个 fixture 是一个**独立本体目录**（{@code invalid/<场景>/}），含最小的 {@code ontology.yaml} 与
 * 各要素文件。冻结参考由 {@code invalid/_reference/} 提供 —— 加载器在本体目录下找不到 {@code _reference/}
 * 时会回落到同级目录，因此一份副本即可覆盖全部 fixture。
 *
 * <p>校验期与加载期的边界：未知字段由加载器抛出 {@link LoadException}（带文件与行号），
 * 校验器只处理「语义级」错误（引用完整性、基数、状态机、权限）。
 */
class OntologyValidatorTest {

  /** 用于模拟「类在 classpath 上但链接期失败」的类全限定名。 */
  private static final String LINKAGE_BROKEN_CLASS = "com.example.border.ontology.fn.EnvBroken";

  private static Path resources;

  @BeforeAll
  static void locateResources() throws URISyntaxException {
    resources =
        Path.of(
                OntologyValidatorTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
  }

  /** 解析 {@code invalid/<name>/} fixture 目录。 */
  private static Path fixture(String name) {
    return resources.resolve("invalid").resolve(name).toAbsolutePath().normalize();
  }

  private static Ontology load(String name) {
    return new OntologyLoader().load(fixture(name));
  }

  private static ValidationResult validate(String name) {
    Path dir = fixture(name);
    return new OntologyValidator().validate(load(name), dir);
  }

  /** 取出与给定 itemId 匹配的第一条错误。 */
  private static ValidationError errorFor(ValidationResult result, String itemId) {
    List<ValidationError> matched =
        result.errors().stream().filter(e -> itemId.equals(e.itemId())).toList();
    assertThat(matched)
        .as("itemId=%s 的错误，实际错误集为 %s", itemId, result.errors())
        .hasSize(1);
    return matched.get(0);
  }

  // ---------- 合法本体：零错误 ----------

  @Test
  @DisplayName("最小合法本体零错误")
  void acceptsMinimalValidOntology() {
    ValidationResult result = validate("baseline-valid");

    assertThat(result.isValid()).isTrue();
    assertThat(result.errors()).isEmpty();
  }

  @Test
  @DisplayName("完整的合法本体（7 对象 / 7 关系 / 10 动作 / 5 角色）零错误")
  void acceptsFullValidOntology() throws URISyntaxException {
    Path dir =
        resources.resolve("ontology/valid").toAbsolutePath().normalize();
    Ontology ontology = new OntologyLoader().load(dir);

    ValidationResult result = new OntologyValidator().validate(ontology, dir);

    assertThat(result.errors()).as("错误集: %s", result.describeAll()).isEmpty();
    assertThat(result.isValid()).isTrue();
  }

  // ---------- 加载期：未知字段 ----------

  @Test
  @DisplayName("未知字段 dispalyName 在加载期被拒绝，带文件与行号")
  void rejectsUnknownFieldAtLoadTime() {
    Path dir = fixture("unknown-field");
    Path file = dir.resolve("object-types/vessel.yaml");

    assertThatThrownBy(() -> new OntologyLoader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("dispalyName")
        .hasMessageContaining(file.toString())
        .hasMessageContaining(":4 -");

    LoadException exception =
        org.junit.jupiter.api.Assertions.assertThrows(
            LoadException.class, () -> new OntologyLoader().load(dir));
    assertThat(exception.file()).isEqualTo(file.toString());
    assertThat(exception.line()).isEqualTo(4);
  }

  // ---------- 校验期：引用完整性 ----------

  @Test
  @DisplayName("Action 的 target 指向未声明的对象类型时报错，含 id、文件与行号")
  void reportsDanglingActionTarget() {
    ValidationResult result = validate("dangling-target");

    assertThat(result.isValid()).isFalse();
    ValidationError error = errorFor(result, "createTask");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.line()).isEqualTo(4);
    assertThat(error.reason()).contains("otp_not_exists");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("Action 的 targetKey 不是目标对象的身份键时报错")
  void reportsInvalidTargetKey() {
    ValidationResult result = validate("invalid-target-key");

    ValidationError error = errorFor(result, "openTask");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.line()).isEqualTo(5);
    assertThat(error.reason()).contains("order_code");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("effects.update.set 引用目标对象上不存在的属性时报错")
  void reportsUnknownPropertyInEffects() {
    ValidationResult result = validate("unknown-effect-property");

    ValidationError error = errorFor(result, "touchVessel");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.line()).isEqualTo(11);
    assertThat(error.reason()).contains("verificaton_result");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("effects.links 引用未声明的关系时报错")
  void reportsUnknownLinkInEffects() {
    ValidationResult result = validate("unknown-effect-link");

    ValidationError error = errorFor(result, "touchVessel");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.line()).isEqualTo(10);
    assertThat(error.reason()).contains("NO_SUCH_LINK");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("pendingActions 引用未声明的 Action 时报错")
  void reportsUnknownPendingAction() {
    ValidationResult result = validate("unknown-pending-action");

    ValidationError error = errorFor(result, "touchVessel");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.line()).isEqualTo(12);
    assertThat(error.reason()).contains("noSuchAction");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("多分支 Action 的第二个分支 pendingActions 出错时，行号指向第二个分支")
  void locatesUnknownPendingActionInOffendingBranch() {
    // fixture 的两个分支都有 `pendingActions[].action:` 键 ——
    // 按 Action 作用域定位会命中第一个（FIRST）分支的行号，那里引用的是合法 Action。
    // 正确行为是定位到第二个（SECOND）分支里那个真正未声明的 Action。
    ValidationResult result = validate("multi-branch-pending-action");

    ValidationError error = errorFor(result, "touchVessel");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    // SECOND 分支的 `action: noSuchAction` 在第 21 行（FIRST 分支的合法 action 在第 12 行）。
    assertThat(error.line()).as("行号应定位到第二个分支的 action 键").isEqualTo(21);
    assertThat(error.reason()).contains("noSuchAction");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 函数引用完整性 ----------

  @Test
  @DisplayName("fn. 来源引用未声明的函数时报错")
  void reportsUnknownFunctionReference() {
    ValidationResult result = validate("unknown-function-reference");

    ValidationError error = errorFor(result, "touchVessel");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.reason()).contains("noSuchFunction");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("函数实参名不在该函数的 inputs 里时报错")
  void reportsUnknownFunctionParam() {
    ValidationResult result = validate("unknown-function-param");

    ValidationError error = errorFor(result, "touchVessel");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.reason()).contains("typoParam");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("函数的必填入参未传值时报错")
  void reportsMissingRequiredFunctionParam() {
    ValidationResult result = validate("missing-function-param");

    ValidationError error = errorFor(result, "touchVessel");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.reason()).contains("taskState");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 多条 transition 引用同一个 Action ----------
  @Test
  @DisplayName("只有一条 transition 引用未声明的 Action 时，定位到那一条 transition")
  void locatesUndeclaredActionInSoleTransition() {
    // fixture 里只有第 12 行那一条 transition 引用了 noSuchAction —— 候选唯一，可以定位。
    ValidationResult result = validate("duplicate-transition-action-solo");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    assertThat(error.line()).as("行号应定位到唯一那条 transition 的 action 键").isEqualTo(12);
    assertThat(error.reason()).contains("noSuchAction");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 多个 effects 段下的同名键 ----------

  @Test
  @DisplayName("effects.update.set 与 effects.create[].set 有同名键时，行号指向出错的那一段")
  void locatesUnknownEffectPropertyInOffendingEffectsSection() {
    // fixture 的 update.set 里有 bogus_property、create[0].set 里有 other_bogus ——
    // 两个 set 段都是「同名键空间」，按 Action 作用域定位 keyOnly(属性名) 会命中第一段。
    ValidationResult result = validate("multi-effects-section");

    List<ValidationError> matched =
        result.errors().stream().filter(e -> "touchVessel".equals(e.itemId())).toList();
    assertThat(matched).as("错误集: %s", result.describeAll()).hasSize(4);

    // update.set 的 bogus_property 在第 10 行；create[0].set 的 other_bogus 在第 14 行。
    ValidationError updateError =
        matched.stream().filter(e -> e.reason().contains("bogus_property")).findFirst().orElseThrow();
    ValidationError createError =
        matched.stream().filter(e -> e.reason().contains("other_bogus")).findFirst().orElseThrow();

    assertThat(updateError.line()).as("update.set 的属性名键").isEqualTo(10);
    assertThat(createError.line()).as("create[0].set 的属性名键").isEqualTo(14);
  }
  @Test
  @DisplayName("effects.create 的 object 未声明时，行号指向 create 段而不是 update 段")
  void locatesUnknownEffectObjectInOffendingEffectsSection() {
    ValidationResult result = validate("multi-effects-section");

    ValidationError error =
        result.errors().stream()
            .filter(e -> "touchVessel".equals(e.itemId()))
            .filter(e -> e.reason().contains("otp_ghost"))
            .findFirst()
            .orElseThrow();
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    // create[1] 的 `object: otp_ghost` 在第 15 行（create[0] 的 object 在第 12 行）。
    assertThat(error.line()).as("行号应定位到 create 段的 object 键").isEqualTo(15);
    assertThat(error.reason()).contains("otp_ghost");
  }

  @Test
  @DisplayName("effects.links 的 link 未声明时，定位到 links 段里的那一处")
  void locatesUnknownLinkInEffectsLinksSection() {
    ValidationResult result = validate("multi-effects-section");

    ValidationError error =
        result.errors().stream()
            .filter(e -> "touchVessel".equals(e.itemId()))
            .filter(e -> e.reason().contains("NO_SUCH_LINK"))
            .findFirst()
            .orElseThrow();
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    // effects.links[0] 的 `link: NO_SUCH_LINK` 在第 19 行。
    assertThat(error.line()).as("行号应定位到 links 段的 link 键").isEqualTo(19);
    assertThat(error.reason()).contains("NO_SUCH_LINK");
  }

  // ---------- 校验期：Function 类存在性 ----------

  @Test
  @DisplayName("implementation.ref 指向不存在的 Java 类时报错")
  void reportsMissingFunctionClass() {
    ValidationResult result = validate("missing-function-class");

    ValidationError error = errorFor(result, "missingFn");
    assertThat(error.file()).isEqualTo("functions/functions.yaml");
    assertThat(error.line()).isEqualTo(8);
    assertThat(error.reason()).contains("com.example.border.fn.NotThere");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("implementation.ref 指向自有命名空间内但类名拼错时同样报错，不降级为警告")
  void reportsMissingFunctionClassInGeneratedNamespace() {
    ValidationResult result = validate("missing-function-class-in-generated-namespace");

    ValidationError error = errorFor(result, "typoFn");
    assertThat(error.file()).isEqualTo("functions/functions.yaml");
    assertThat(error.line()).isEqualTo(8);
    assertThat(error.reason()).contains("com.example.border.ontology.fn.ComputeTaskSlaFuction");
    assertThat(error.suggestion()).isNotBlank();
    assertThat(result.warnings()).isEmpty();
  }

  @Test
  @DisplayName("指向真实存在的实现类的 Function 通过校验，不产生警告")
  void acceptsFunctionWithExistingImplementation() {
    ValidationResult result = validate("function-with-existing-class");

    assertThat(result.errors()).as("错误集: %s", result.describeAll()).isEmpty();
    assertThat(result.warnings()).isEmpty();
  }

  // ---------- 校验期：基数与 inverse ----------

  @Test
  @DisplayName("many_to_many 缺少 joinTable 时报错")
  void reportsManyToManyWithoutJoinTable() {
    ValidationResult result = validate("many-to-many-no-jointable");

    ValidationError error = errorFor(result, "OWNS_VESSEL");
    assertThat(error.file()).isEqualTo("link-types/relations.yaml");
    assertThat(error.line()).isEqualTo(6);
    assertThat(error.reason()).contains("joinTable");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("自造的白名单外 inverse 报错")
  void reportsInventedInverse() {
    ValidationResult result = validate("invented-inverse");

    ValidationError error = errorFor(result, "OWNS_VESSEL");
    assertThat(error.file()).isEqualTo("link-types/relations.yaml");
    assertThat(error.line()).isEqualTo(7);
    assertThat(error.reason()).contains("COVERS_ORDER");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 校验期：状态机 ----------

  @Test
  @DisplayName("有 status 属性却没有 lifecycle 时报错")
  void reportsStatusWithoutLifecycle() {
    ValidationResult result = validate("status-without-lifecycle");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    // status 写在 flow-mapping 的值位置上（- {name: status, ...}），行号必须能定位到第 7 行。
    assertThat(error.line()).isEqualTo(7);
    assertThat(error.reason()).contains("lifecycle");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("status 枚举中不可达的状态值报错")
  void reportsUnreachableState() {
    ValidationResult result = validate("unreachable-state");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    assertThat(error.line()).isEqualTo(7);
    assertThat(error.reason()).contains("ARCHIVED");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("transition 的 to 不在 status 枚举内时报错")
  void reportsStatusNotInEnum() {
    ValidationResult result = validate("status-not-in-enum");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    assertThat(error.line()).isEqualTo(13);
    assertThat(error.reason()).contains("CLOSED");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("externalStates 里的状态值不在 status 枚举内时报错")
  void reportsExternalStateNotInEnum() {
    ValidationResult result = validate("external-state-not-in-enum");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    assertThat(error.line()).isEqualTo(13);
    assertThat(error.reason()).contains("ARCHIVED");
    assertThat(error.reason()).contains("不是合法状态值");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 校验期：权限 ----------

  @Test
  @DisplayName("authorization.allow 含未声明角色 supervisor 时报错")
  void reportsUnknownRole() {
    ValidationResult result = validate("unknown-role");

    ValidationError error = errorFor(result, "approveThing");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.line()).isEqualTo(7);
    assertThat(error.reason()).contains("supervisor");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("关系 permissions 引用未声明角色时报错")
  void reportsUnknownRoleInLinkPermissions() {
    ValidationResult result = validate("unknown-role-in-link");

    ValidationError error = errorFor(result, "OWNS_VESSEL");
    assertThat(error.file()).isEqualTo("link-types/relations.yaml");
    assertThat(error.line()).isEqualTo(8);
    assertThat(error.reason()).contains("ghost");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("对象 permissions.write 的角色未在 roles.yaml 持有 write 权限时报错")
  void reportsWritePermissionNotGrantedToRole() {
    ValidationResult result = validate("write-permission-not-granted");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    assertThat(error.reason()).contains("inspector").contains("write:otp_vessel");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("对象 permissions.write 引用未声明角色时报错")
  void reportsUnknownRoleInObjectPermissions() {
    ValidationResult result = validate("unknown-role-in-object");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    assertThat(error.reason()).contains("ghost");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 正例：不应误报 ----------

  @Test
  @DisplayName("many_to_many 声明了 joinTable 时不报错")
  void acceptsManyToManyWithJoinTable() {
    ValidationResult result = validate("many-to-many-with-jointable");

    assertThat(result.errors()).as("错误集: %s", result.describeAll()).isEmpty();
  }

  @Test
  @DisplayName("外部置入的状态（externalStates）不算不可达")
  void acceptsExternalState() {
    ValidationResult result = validate("external-state");

    assertThat(result.errors()).as("错误集: %s", result.describeAll()).isEmpty();
  }

  // ---------- 其他错误分支 ----------

  @Test
  @DisplayName("关系的 target 指向未声明的对象类型时报错")
  void reportsUnknownLinkTargetObject() {
    ValidationResult result = validate("unknown-link-target-object");

    ValidationError error = errorFor(result, "OWNS_VESSEL");
    assertThat(error.file()).isEqualTo("link-types/relations.yaml");
    assertThat(error.line()).isEqualTo(5);
    assertThat(error.reason()).contains("otp_ghost");
  }

  @Test
  @DisplayName("transition 引用未声明的 Action 时报错")
  void reportsUndeclaredTransitionAction() {
    ValidationResult result = validate("transition-action-undeclared");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    assertThat(error.line()).isEqualTo(12);
    assertThat(error.reason()).contains("noSuchAction");
  }

  // ---------- 分支级 / 路径级行号定位 ----------

  @Test
  @DisplayName("多条 transition 引用同一个未声明的 Action 时放弃定位，不取第一条冒充精确位置")
  void abandonsLocationWhenMultipleTransitionsShareUndeclaredAction() {
    // fixture 的两条 transition 都引用 noSuchAction —— 究竟是哪一条出错<b>无从判定</b>
    // （语义上两者等价），因此必须放弃定位（哨兵行号 0），而不是取第一条 transition 的行号。
    ValidationResult result = validate("multi-transition-same-action");

    List<ValidationError> matched =
        result.errors().stream().filter(e -> "otp_vessel".equals(e.itemId())).toList();
    // 同一个未声明的 Action 只报一次 —— 报两条等于把同一个问题说成两个问题。
    assertThat(matched).as("错误集: %s", result.describeAll()).hasSize(1);
    assertThat(matched).allSatisfy(e -> assertThat(e.reason()).contains("noSuchAction"));
    // 放弃定位 ⇒ 哨兵行号 0 + reason 说明无法定位。
    assertThat(matched).allSatisfy(e -> assertThat(e.line()).isEqualTo(ValidationError.UNKNOWN_LINE));
    assertThat(matched).allSatisfy(e -> assertThat(e.reason()).contains("无法定位到具体行"));
  }

  @Test
  @DisplayName("第二条 transition 的 to 不在枚举内时，行号指向第二条 transition")
  void locatesTransitionToInOffendingTransition() {
    // fixture 的第一条 transition 合法、第二条非法 ——
    // 按对象作用域定位 keyAndValue("to", …) 会命中第一条的 to 键，那是「精确但错误」的定位。
    ValidationResult result = validate("multi-transition-to-not-in-enum");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    // 第二条 transition 的 `to: CLOSED` 在第 13 行（第一条的 to 键在第 12 行）。
    assertThat(error.line()).as("行号应定位到第二条 transition 的 to 键").isEqualTo(13);
    assertThat(error.reason()).contains("CLOSED");
  }

  @Test
  @DisplayName("effects.update.set 与 effects.create[].set 的同名属性分别定位到各自那一处")
  void locatesEffectSetPropertyInCorrectEffectBlock() {
    // fixture 的 update.set 与 create[0].set 都写了同名属性 verificaton_result ——
    // 按 Action 作用域定位 keyOnly(property) 只会命中第一处（update.set）。
    // 两处都非法，故两条错误必须分别落到各自的那一行。
    ValidationResult result = validate("effects-update-and-create-same-property");

    List<ValidationError> matched =
        result.errors().stream().filter(e -> "touchVessel".equals(e.itemId())).toList();
    assertThat(matched).as("错误集: %s", result.describeAll()).hasSize(2);
    assertThat(matched).allSatisfy(e -> assertThat(e.reason()).contains("verificaton_result"));
    // update.set 的属性键在第 11 行，create[0].set 的属性键在第 15 行。
    assertThat(matched)
        .extracting(ValidationError::line)
        .containsExactlyInAnyOrder(11, 15);
  }

  @Test
  @DisplayName("lifecycle.initial 不在 status 枚举内时报错")
  void reportsInitialNotInEnum() {
    ValidationResult result = validate("initial-not-in-enum");

    ValidationError error = errorFor(result, "otp_vessel");
    assertThat(error.file()).isEqualTo("object-types/vessel.yaml");
    assertThat(error.line()).isEqualTo(10);
    assertThat(error.reason()).contains("UNKNOWN");
  }

  @Test
  @DisplayName("inverse 的方向与本关系不相反时报错")
  void reportsInverseWithWrongDirection() {
    ValidationResult result = validate("inverse-wrong-direction");

    ValidationError error = errorFor(result, "OWNS_VESSEL");
    assertThat(error.file()).isEqualTo("link-types/relations.yaml");
    assertThat(error.line()).isEqualTo(7);
    assertThat(error.reason()).contains("COVERS_ORDER");
  }

  // ---------- 校验期：权限完备性 ----------

  @Test
  @DisplayName("角色声明了冻结参考中不存在的 iamRole 时报错")
  void reportsUnknownIamRole() {
    ValidationResult result = validate("iam-role-missing");

    ValidationError error = errorFor(result, "warden");
    assertThat(error.file()).isEqualTo("roles.yaml");
    assertThat(error.line()).isEqualTo(8);
    assertThat(error.reason()).contains("warden");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("内部身份误声明 iamRole 时报错")
  void reportsInternalRoleWithIamRole() {
    ValidationResult result = validate("internal-role-with-iam-role");

    ValidationError error = errorFor(result, "system");
    assertThat(error.file()).isEqualTo("roles.yaml");
    assertThat(error.line()).isEqualTo(9);
    assertThat(error.reason()).contains("iamRole");
    assertThat(error.suggestion()).isNotBlank();
  }

  // ---------- 校验期：报告聚合 ----------
  @Test
  @DisplayName("三处错误一次性报告，不在首个失败处中断")
  void aggregatesAllErrors() {
    ValidationResult result = validate("multiple-errors");

    assertThat(result.isValid()).isFalse();
    assertThat(result.errors()).hasSize(3);
    assertThat(result.errors())
        .extracting(ValidationError::itemId)
        .containsExactlyInAnyOrder("createTask", "approveThing", "OWNS_VESSEL");
    assertThat(result.errors())
        .allSatisfy(
            e -> {
              assertThat(e.file()).isNotBlank();
              assertThat(e.line()).isGreaterThan(0);
              assertThat(e.reason()).isNotBlank();
              assertThat(e.suggestion()).isNotBlank();
            });
  }

  // ---------- 校验期：检查段隔离 ----------

  @Test
  @DisplayName("检查段内部异常被记为失败项，file 为已登记的哨兵常量 ValidationError.INTERNAL_FILE")
  void recordsInternalFailureWithRegisteredSentinel() {
    // 构造一个会让 linkTypes 检查段在 whitelisted() 上抛 NPE 的本体（mdm 冻结参考为 null）：
    // 这模拟「校验器内部某项检查崩溃、无法归属到具体源文件」。
    Ontology broken =
        new Ontology(
            "otp",
            "1.0.0",
            "port-border-inspection",
            Map.of(
                "otp_person",
                    new ObjectTypeDef(
                        "otp_person", "person", null, "port-border-inspection", List.of("person_id"),
                        List.of(), null, Map.of(), false, null, "object-types/person.yaml"),
                "otp_vessel",
                    new ObjectTypeDef(
                        "otp_vessel", "vessel", null, "port-border-inspection", List.of("vessel_id"),
                        List.of(), null, Map.of(), false, null, "object-types/vessel.yaml")),
            Map.of(),
            Map.of(
                "OWNS_VESSEL",
                    new LinkTypeDef(
                        "OWNS_VESSEL", "owns vessel", null, "otp_person", "otp_vessel",
                        "many_to_one", "OWNED_BY", null, Map.of(), "link-types/relations.yaml"),
                "OWNED_BY",
                    new LinkTypeDef(
                        "OWNED_BY", "owned by", null, "otp_vessel", "otp_person",
                        "many_to_one", null, null, Map.of(), "link-types/relations.yaml")),
            Map.of(
                "createTask",
                    new ActionTypeDef(
                        "createTask", "create task", "otp_not_exists", null, "R1", null, null,
                        List.of(), null, null, null, List.of(), "action-types/actions.yaml")),
            Map.of(),
            List.of(),
            null, // mdm 冻结参考缺失 —— checkLinkTypes 的 whitelisted() 会在此抛 NPE
            null,
            null,
            new OntologySources(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()));

    ValidationResult result = new OntologyValidator().validate(broken, null);

    List<ValidationError> internal =
        result.errors().stream().filter(e -> ValidationError.INTERNAL_FILE.equals(e.file())).toList();
    assertThat(internal).as("内部异常应产出一条失败项: %s", result.describeAll()).hasSize(1);
    assertThat(internal.get(0).itemId()).isEqualTo("linkTypes");
    assertThat(internal.get(0).line()).isEqualTo(ValidationError.UNKNOWN_LINE);
    assertThat(internal.get(0).hasLine()).isFalse();
    assertThat(internal.get(0).reason()).contains("NullPointerException");

    // 其余检查段照常完成：actionTypes 段仍然报出了它自己的问题。
    assertThat(result.errors()).extracting(ValidationError::itemId).contains("createTask");
  }

  // ---------- 行号定位 ----------

  @Test
  @DisplayName("每条错误的行号都能定位到 YAML 中的具体位置")
  void locatesErrorLines() {
    ValidationResult result = validate("multiple-errors");

    ValidationError dangling = errorFor(result, "createTask");
    assertThat(dangling.file()).isEqualTo("action-types/actions.yaml");
    assertThat(dangling.line()).isEqualTo(4);

    ValidationError link = errorFor(result, "OWNS_VESSEL");
    assertThat(link.file()).isEqualTo("link-types/relations.yaml");
    assertThat(link.line()).isEqualTo(5);
  }

  @Test
  @DisplayName("行号未知时 describe 输出「（行号未知）」而不是 file:0")
  void describesUnknownLineWithoutFakeZero() {
    ValidationError unknown = new ValidationError("x", "a/b.yaml", 0, "原因", "建议");

    assertThat(unknown.hasLine()).isFalse();
    assertThat(unknown.describe()).contains("a/b.yaml:（行号未知）");
    assertThat(unknown.describe()).doesNotContain("a/b.yaml:0");
  }

  // ---------- 校验期：角色权限的一致性 ----------

  @Test
  @DisplayName("要求审批的动作没有任何角色持有审批权时报错 —— 审批通道在结构上不可达")
  void reportsUnreachableApprovalChannel() {
    ValidationResult result = validate("approval-unreachable");

    assertThat(result.isValid()).isFalse();
    ValidationError error = errorFor(result, "openTask");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.reason()).contains("approve:openTask");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("allow 里的角色未持有对应的 execute 权限时报错")
  void reportsMissingExecutePermission() {
    ValidationResult result = validate("execute-permission-missing");

    assertThat(result.isValid()).isFalse();
    ValidationError error = errorFor(result, "openTask");
    assertThat(error.file()).isEqualTo("action-types/actions.yaml");
    assertThat(error.reason()).contains("duty_officer");
    assertThat(error.reason()).contains("execute:openTask");
    assertThat(error.suggestion()).isNotBlank();
  }

  @Test
  @DisplayName("持有通配权限的角色不受 execute 一致性检查约束")
  void wildcardRoleExemptsFromExecuteCheck() {
    // baseline-valid 里 admin 的权限是 ["*"]，动作的 allow 里只有 admin ——
    // 不应报「admin 未持有 execute:openTask」。
    ValidationResult result = validate("baseline-valid");

    assertThat(result.errors()).as("错误集: %s", result.describeAll()).isEmpty();
  }

  // ---------- 校验器可复用性 ----------

  @Test
  @DisplayName("同一个校验器实例连续校验两个本体，第二次不残留第一次的结果")
  void isReusableAcrossValidations() {
    OntologyValidator validator = new OntologyValidator();

    ValidationResult first = validator.validate(load("missing-function-class"), fixture("missing-function-class"));
    ValidationResult second = validator.validate(load("baseline-valid"), fixture("baseline-valid"));

    assertThat(first.errors()).isNotEmpty();
    assertThat(second.errors()).as("错误集: %s", second.describeAll()).isEmpty();
  }

  // ---------- 类可用性探测：区分「不存在」与「链接失败」 ----------

  @Test
  @DisplayName("类确实不存在时判为 NOT_FOUND")
  void detectsMissingClass() {
    ClassAvailability.Status status =
        ClassAvailability.probe("com.example.border.ontology.fn.NoSuchClassAnywhere");

    assertThat(status).isEqualTo(ClassAvailability.Status.NOT_FOUND);
  }

  @Test
  @DisplayName("类可加载时判为 LOADABLE")
  void detectsLoadableClass() {
    ClassAvailability.Status status =
        ClassAvailability.probe("com.example.border.ontology.fn.ComputeTaskSlaFunction");

    assertThat(status).isEqualTo(ClassAvailability.Status.LOADABLE);
  }

  @Test
  @DisplayName("类在 classpath 上但链接失败时判为 LINKAGE_FAILED，而不是「类不存在」")
  void detectsLinkageFailureDistinctlyFromMissingClass() {
    // 用一个「有该类但链接期失败」的类加载器模拟环境问题：
    // 类本身在 classpath 上，但链接期依赖解析失败（缺依赖 / 版本不符）。
    ClassAvailability.Status status =
        ClassAvailability.probe(LINKAGE_BROKEN_CLASS, linkageBrokenClassLoader());

    assertThat(status).isEqualTo(ClassAvailability.Status.LINKAGE_FAILED);
  }

  @Test
  @DisplayName("类不存在与类链接失败在探测结果上是两个不同的状态")
  void distinguishesMissingFromLinkageFailure() {
    ClassAvailability.Status missing =
        ClassAvailability.probe("com.example.border.ontology.fn.NoSuchClassAnywhere");
    ClassAvailability.Status broken =
        ClassAvailability.probe(LINKAGE_BROKEN_CLASS, linkageBrokenClassLoader());

    assertThat(missing).isNotEqualTo(broken);
    assertThat(missing).isEqualTo(ClassAvailability.Status.NOT_FOUND);
    assertThat(broken).isEqualTo(ClassAvailability.Status.LINKAGE_FAILED);
  }

  /**
   * 构造一个「类在 classpath 上但链接期失败」的类加载器。
   *
   * <p>用于模拟环境问题（缺依赖 / 版本不符）—— 与「类名拼错」在现象上都表现为「加载不了」，
   * 但判定结果必须不同。
   */
  private static ClassLoader linkageBrokenClassLoader() {
    return new ClassLoader(OntologyValidatorTest.class.getClassLoader()) {
      @Override
      protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (LINKAGE_BROKEN_CLASS.equals(name)) {
          throw new NoClassDefFoundError("com/example/missing/Dependency");
        }
        return super.loadClass(name, resolve);
      }
    };
  }
}
