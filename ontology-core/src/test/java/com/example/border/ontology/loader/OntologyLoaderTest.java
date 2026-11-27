package com.example.border.ontology.loader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.EffectDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 本体加载器的验证测试。
 *
 * <p>四类场景：合法本体加载、未知字段带行号报错、{@code ValueExpr} 来源分派、上下文来源取值。
 */
class OntologyLoaderTest {

  private static Path validOntologyDir;
  private static Path unknownFieldOntologyDir;

  @BeforeAll
  static void locateFixtures() throws URISyntaxException {
    Path resources =
        Path.of(
                OntologyLoaderTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    validOntologyDir = resources.resolve("ontology/valid");
    unknownFieldOntologyDir = resources.resolve("ontology/unknown-field");
  }

  private static OntologyLoader loader() {
    return new OntologyLoader();
  }

  /** 解析测试资源目录下的 fixture 路径。 */
  private static Path fixture(String name) {
    try {
      Path resources =
          Path.of(
                  OntologyLoaderTest.class
                      .getProtectionDomain()
                      .getCodeSource()
                      .getLocation()
                      .toURI())
              .toAbsolutePath()
              .normalize();
      return resources.resolve(name).toAbsolutePath().normalize();
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  @DisplayName("加载合法本体目录，得到 7 个对象类型 / 7 个关系 / 10 个动作 / 5 个角色")
  void loadsValidOntology() {
    var ontology = loader().load(validOntologyDir);

    assertThat(ontology.id()).isEqualTo("otp-border-inspection");
    assertThat(ontology.version()).isEqualTo("1.0.0");
    assertThat(ontology.domain()).isEqualTo("港口边检");

    assertThat(ontology.objectTypes()).hasSize(7);
    assertThat(ontology.objectTypes().keySet())
        .containsExactlyInAnyOrder(
            "otp_control_order",
            "otp_vessel",
            "otp_inspection_task",
            "otp_ward",
            "otp_person",
            "otp_terminal",
            "otp_disposal_task");

    assertThat(ontology.linkTypes()).hasSize(7);
    assertThat(ontology.actionTypes()).hasSize(10);
    assertThat(ontology.roles()).hasSize(5);

    assertThat(ontology.sharedProperties()).containsKey("tenant_id");
    assertThat(ontology.functions()).hasSize(2);

    // 角色构成：4 个映射 IAM 的角色 + 1 个内部系统身份
    assertThat(ontology.roles())
        .filteredOn(r -> r.internal())
        .extracting("id")
        .containsExactly("system");
    assertThat(ontology.roles())
        .filteredOn(r -> !r.internal())
        .allSatisfy(r -> assertThat(r.iamRole()).isNotBlank());

    // 冻结参考随本体一并加载
    assertThat(ontology.mdm()).isNotNull();
    assertThat(ontology.mdm().objectTypes()).isNotEmpty();
    assertThat(ontology.events()).isNotNull();
    assertThat(ontology.events().frozen()).isNotEmpty();
    assertThat(ontology.iam()).isNotNull();
    assertThat(ontology.iam().iamRoles()).hasSize(4);
  }

  @Test
  @DisplayName("未知字段 dispalyName 触发 LoadException，消息含字段名、文件绝对路径与行号")
  void rejectsUnknownFieldWithLocation() {
    Path expectedFile =
        unknownFieldOntologyDir.resolve("object-types/control-order.yaml").toAbsolutePath().normalize();

    assertThatThrownBy(() -> loader().load(unknownFieldOntologyDir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("dispalyName")
        .hasMessageContaining(expectedFile.toString())
        .hasMessageContaining(":5 -");

    LoadException exception =
        org.junit.jupiter.api.Assertions.assertThrows(
            LoadException.class, () -> loader().load(unknownFieldOntologyDir));
    assertThat(exception.file()).isEqualTo(expectedFile.toString());
    assertThat(exception.line()).isEqualTo(5);
    assertThat(exception.getMessage())
        .isEqualTo(expectedFile + ":5 - 字段 dispalyName 不被识别");
  }

  @Test
  @DisplayName("{from: request.result} 解析为 REQUEST + path=result，{const: DONE} 解析为 CONST + literal=DONE")
  void resolvesValueExpressions() {
    var ontology = loader().load(validOntologyDir);
    ActionTypeDef submit = ontology.actionTypes().get("submitInspectionResult");

    EffectDef effects = submit.effects();
    assertThat(effects).isNotNull();

    ValueExpr status = effects.update().set().get("status");
    assertThat(status.source()).isEqualTo(ValueSource.CONST);
    assertThat(status.literal()).isEqualTo("DONE");
    assertThat(status.path()).isNull();

    ValueExpr result = effects.update().set().get("verification_result");
    assertThat(result.source()).isEqualTo(ValueSource.REQUEST);
    assertThat(result.path()).isEqualTo("result");
    assertThat(result.literal()).isNull();

    ValueExpr targetOrder = ontology.actionTypes().get("assignInspectionTask").effects().update().set().get("order_code");
    assertThat(targetOrder.source()).isEqualTo(ValueSource.TARGET);
    assertThat(targetOrder.path()).isEqualTo("order_code");

    ValueExpr fnSla = ontology.actionTypes().get("assignInspectionTask").effects().update().set().get("sla");
    assertThat(fnSla.source()).isEqualTo(ValueSource.FN);
    assertThat(fnSla.path()).isEqualTo("computeTaskSla");
  }

  @Test
  @DisplayName("effects.update.set 中 {from: context.userId} 解析为 CONTEXT + path=userId")
  void resolvesContextValueExpression() {
    var ontology = loader().load(validOntologyDir);
    ActionTypeDef assign = ontology.actionTypes().get("assignInspectionTask");

    ValueExpr operator = assign.effects().update().set().get("operator");
    assertThat(operator).isNotNull();
    assertThat(operator.source()).isEqualTo(ValueSource.CONTEXT);
    assertThat(operator.path()).isEqualTo("userId");
    assertThat(operator.literal()).isNull();
  }

  // ---------- 函数参数绑定 ----------

  @Test
  @DisplayName("FN 的 params 解析为「参数名 → 嵌套值表达式」，缺省为空 Map")
  void resolvesFunctionParams() {
    var ontology = loader().load(fixture("ontology/fn-params"));
    ActionTypeDef create = ontology.actionTypes().get("createInspectionTask");

    ValueExpr sla = create.effects().update().set().get("sla");
    assertThat(sla.source()).isEqualTo(ValueSource.FN);
    assertThat(sla.path()).isEqualTo("computeSla");
    assertThat(sla.params()).containsOnlyKeys("taskState", "windowMinutes", "nested");

    // 参数值是嵌套的值表达式
    ValueExpr taskState = sla.params().get("taskState");
    assertThat(taskState.source()).isEqualTo(ValueSource.TARGET);
    assertThat(taskState.path()).isEqualTo("status");

    ValueExpr windowMinutes = sla.params().get("windowMinutes");
    assertThat(windowMinutes.source()).isEqualTo(ValueSource.CONST);
    assertThat(windowMinutes.literal()).isEqualTo(120);

    // 嵌套的函数调用：参数里可以再放一个 fn. 表达式
    ValueExpr nested = sla.params().get("nested");
    assertThat(nested.source()).isEqualTo(ValueSource.FN);
    assertThat(nested.path()).isEqualTo("identity");
    assertThat(nested.params().get("value").source()).isEqualTo(ValueSource.TARGET);

    // 没有 params 的表达式，params 是空 Map 而非 null
    ValueExpr status = create.effects().update().set().get("status");
    assertThat(status.params()).isNotNull().isEmpty();
  }

  @Test
  @DisplayName("非 FN 来源声明 params 时报错 —— 不静默忽略")
  void rejectsParamsOnNonFnSource() {
    Path dir = fixture("ontology/fn-params-non-fn-source");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("params 只允许在 fn. 来源的值表达式上声明");
  }

  @Test
  @DisplayName("params 的值做严格键校验 —— 未知键报错")
  void rejectsUnknownKeyInsideParams() {
    Path dir = fixture("ontology/fn-params-unknown-key");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("oops 不被识别");
  }

  @Test
  @DisplayName("params 保持 YAML 声明顺序")
  void preservesParamOrder() {
    var ontology = loader().load(fixture("ontology/fn-params"));
    ValueExpr sla =
        ontology.actionTypes().get("createInspectionTask").effects().update().set().get("sla");

    assertThat(sla.params().keySet()).containsExactly("taskState", "windowMinutes", "nested");
  }

  @Test
  @DisplayName("params 缺省时是空 Map 而非 null —— 构造器归一化")
  void normalizesMissingParamsToEmptyMap() {
    ValueExpr expr = new ValueExpr(ValueSource.CONST, null, "DONE", null, null);

    assertThat(expr.params()).isNotNull().isEmpty();
  }

  @Test
  @DisplayName("params 里的值是嵌套的值表达式时，嵌套层同样做严格键校验")
  void rejectsUnknownKeyInsideNestedParam() {
    Path dir = fixture("ontology/fn-params-nested-unknown-key");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("oops 不被识别");
  }

  @Test
  @DisplayName("params 不是映射时报错")
  void rejectsNonMapParams() {
    Path dir = fixture("ontology/fn-params-not-a-map");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("params 必须是映射");
  }

  @Test
  @DisplayName("outcome 分支的待办、审批与事件被完整解析")
  void parsesOutcomeBranches() {
    var ontology = loader().load(validOntologyDir);
    ActionTypeDef submit = ontology.actionTypes().get("submitInspectionResult");

    assertThat(submit.outcome().field()).isEqualTo("request.result");
    assertThat(submit.outcome().outcomes()).hasSize(2);

    OutcomeBranch hit = submit.outcome().outcomes().get(0);
    assertThat(hit.when().operator()).isEqualTo("equals");
    assertThat(hit.when().value()).isEqualTo("HIT");
    assertThat(hit.pendingActions()).extracting("action").containsExactly("createDisposalTask");
    assertThat(hit.requiredApproval()).extracting("action").containsExactly("closeControlOrder");
    assertThat(hit.events()).extracting("type").containsExactly("otp.task.completed", "disposal.task.created");
    assertThat(hit.events().get(0).payload().get("taskId").source()).isEqualTo(ValueSource.TARGET);

    OutcomeBranch miss = submit.outcome().outcomes().get(1);
    assertThat(miss.when().value()).isEqualTo("MISS");
    assertThat(miss.pendingActions()).isEmpty();
  }

  @Test
  @DisplayName("对象类型的生命周期、扩展标记与共享属性被正确解析")
  void parsesObjectTypeDetails() {
    var ontology = loader().load(validOntologyDir);

    ObjectTypeDef order = ontology.objectTypes().get("otp_control_order");
    assertThat(order.name()).isEqualTo("布控指令");
    assertThat(order.identityKeys()).containsExactly("order_code", "vessel_id");
    assertThat(order.extension()).isFalse();
    assertThat(order.lifecycle().stateField()).isEqualTo("status");
    assertThat(order.lifecycle().initial()).isEqualTo("ACTIVE");
    assertThat(order.lifecycle().transitions()).hasSize(4);

    ObjectTypeDef disposal = ontology.objectTypes().get("otp_disposal_task");
    assertThat(disposal.extension()).isTrue();
    assertThat(disposal.extensionRef()).isEqualTo("docs/mdm-extension-request.md");

    ObjectTypeDef task = ontology.objectTypes().get("otp_inspection_task");
    assertThat(task.properties())
        .filteredOn(p -> "status".equals(p.name()))
        .singleElement()
        .satisfies(p -> assertThat(p.enumValues()).contains("PENDING", "DONE"));
  }

  // ---------- 严格性的边界 ----------

  @Test
  @DisplayName("枚举值不合法时按类型枚举报错并带行号")
  void rejectsIllegalPropertyType() {
    Path dir = fixture("ontology/invalid-property-type");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("属性类型非法")
        .hasMessageContaining(dir.resolve("object-types/control-order.yaml").toString());
  }

  @Test
  @DisplayName("关系基数不合法时按基数枚举报错")
  void rejectsIllegalCardinality() {
    Path dir = fixture("ontology/invalid-cardinality");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("关系基数非法");
  }

  @Test
  @DisplayName("本体主文件缺失时抛 LoadException")
  void rejectsMissingDescriptor() {
    Path missing = Path.of("no-such-ontology").toAbsolutePath().normalize();

    assertThatThrownBy(() -> loader().load(missing)).isInstanceOf(LoadException.class);
  }

  // ---------- 游离文件：声明改了、文件没删 ----------

  @Test
  @DisplayName("本体目录里有未被 ontology.yaml 声明的文件时报错 —— 它永远不会被加载")
  void rejectsUndeclaredFilesInOntologyDir() throws Exception {
    // 复制一份合法本体，再塞进去一个「没被声明」的文件。
    Path dir = Files.createTempDirectory("stray-ontology-");
    copyTree(validOntologyDir, dir);
    Files.writeString(
        dir.resolve("object-types/stray.yaml"),
        "id: otp_stray\nname: 游离\ndomain: 港口边检\nidentityKeys: [x]\nproperties: []\n",
        StandardCharsets.UTF_8);

    try {
      LoadException exception =
          org.junit.jupiter.api.Assertions.assertThrows(
              LoadException.class, () -> loader().load(dir));

      // 错误信息必须点名这个文件，并说清它为什么是问题。
      assertThat(exception.getMessage()).contains("object-types/stray.yaml");
      assertThat(exception.getMessage()).contains("未被 ontology.yaml 声明");
      assertThat(exception.file()).contains("stray.yaml");
    } finally {
      deleteTree(dir);
    }
  }

  @Test
  @DisplayName("删除游离文件后本体恢复可加载 —— 闸门不会误伤")
  void loadsWhenNoUndeclaredFiles() {
    // valid fixture 本身就是「目录里每个文件都被声明」的干净状态。
    assertThat(loader().load(validOntologyDir).objectTypes()).isNotEmpty();
  }

  @Test
  @DisplayName("冻结参考目录与文档目录豁免游离文件检查")
  void exemptsReferenceAndDocsDirectories() throws Exception {
    Path dir = Files.createTempDirectory("exempt-ontology-");
    copyTree(validOntologyDir, dir);
    // _reference/ 下的文件由约定管理，docs/ 下是说明文档 —— 都不要求被声明。
    Files.createDirectories(dir.resolve("docs"));
    Files.writeString(dir.resolve("docs/note.md"), "说明", StandardCharsets.UTF_8);

    try {
      assertThat(loader().load(dir).objectTypes()).isNotEmpty();
    } finally {
      deleteTree(dir);
    }
  }

  /** 递归复制目录。 */
  private static void copyTree(Path source, Path target) throws Exception {
    try (var stream = Files.walk(source)) {
      for (Path path : stream.toList()) {
        Path destination = target.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(destination);
        } else {
          Files.createDirectories(destination.getParent());
          Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  /** 递归删除目录。 */
  private static void deleteTree(Path dir) throws Exception {
    if (!Files.exists(dir)) return;
    try (var stream = Files.walk(dir)) {
      for (Path path : stream.toList().reversed()) {
        Files.deleteIfExists(path);
      }
    }
  }

  @Test
  @DisplayName("YAML 语法错误被翻译成带行号的 LoadException —— 而不是把 SnakeYAML 的异常抛给调用方")
  void translatesYamlSyntaxErrorIntoLoadException() {
    Path dir = fixture("ontology/malformed-yaml");
    Path file = dir.resolve("object-types/broken.yaml");

    LoadException exception =
        org.junit.jupiter.api.Assertions.assertThrows(
            LoadException.class, () -> loader().load(dir));

    // 错误信息要指向具体的行 —— 用户才能在编辑器里找到问题。
    assertThat(exception.file()).isEqualTo(file.toString());
    assertThat(exception.line()).isGreaterThan(0);
    assertThat(exception.getMessage()).contains("YAML 语法错误");
    assertThat(exception.getMessage()).contains(file.toString());
  }

  @Test
  @DisplayName("YAML 语法错误的 LoadException 保留原始异常作为 cause —— 排查时能看到 SnakeYAML 的细节")
  void keepsSnakeYamlExceptionAsCause() {
    Path dir = fixture("ontology/malformed-yaml");

    LoadException exception =
        org.junit.jupiter.api.Assertions.assertThrows(
            LoadException.class, () -> loader().load(dir));

    assertThat(exception.getCause()).isInstanceOf(org.yaml.snakeyaml.error.MarkedYAMLException.class);
  }

  // ---------- 发现 1：description 必须是合法的对象类型顶层字段 ----------

  @Test
  @DisplayName("对象类型顶层的 description 是合法注释字段，不报未知字段错误")
  void acceptsTopLevelDescriptionOnObjectType() {
    // fixture 里的 otp_control_order 带有一段折叠块 description（设计文档 §5.2 样例）。
    var ontology = loader().load(validOntologyDir);

    ObjectTypeDef order = ontology.objectTypes().get("otp_control_order");
    assertThat(order).isNotNull();
    assertThat(order.id()).isEqualTo("otp_control_order");
    assertThat(order.properties()).isNotEmpty();
  }

  // ---------- 发现 2：不静默丢弃定义 ----------

  @Test
  @DisplayName("顶层既无列表键又无 id 时报错，并列出期望键名与实际顶层键")
  void rejectsFileWithoutExpectedListKey() {
    Path dir = fixture("ontology/missing-list-key");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("objectTypes")
        .hasMessageContaining("objectType");
    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining(dir.resolve("object-types/control-order.yaml").toString());
  }

  @Test
  @DisplayName("ontology.yaml 未声明某要素且对应子目录不存在时报错，而不是静默返回 0 个定义")
  void rejectsMissingSubDirectory() {
    Path dir = fixture("ontology/missing-directory");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("actionTypes")
        .hasMessageContaining("action-types/");
  }

  @Test
  @DisplayName("roles 不是标量时直接报错，声明的内容不得被静默丢弃")
  void rejectsNonScalarRolesReference() {
    Path dir = fixture("ontology/roles-not-scalar");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("roles 必须是文件名");
  }

  @Test
  @DisplayName("同名共享属性跨文件重复时报错，而不是静默覆盖")
  void rejectsDuplicateSharedProperty() {
    Path dir = fixture("ontology/duplicate-shared-property");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("id 重复")
        .hasMessageContaining("tenant_id");
  }

  // ---------- 发现 3：冻结参考必须被严格解析 ----------

  @Test
  @DisplayName("冻结参考中的拼写错误（identityKey）被检出，而不是被静默读成空身份键")
  void rejectsTypoInFrozenReference() {
    Path dir = fixture("ontology/reference-typo");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("identityKey 不被识别")
        .hasMessageContaining(dir.resolve("_reference/mdm-object-types.yaml").toString());
  }

  @Test
  @DisplayName("冻结参考目录缺失时加载失败，而不是把 mdm/events/iam 静默置 null")
  void rejectsMissingFrozenReference() {
    Path dir = fixture("ontology/nested/missing-reference");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("_reference");
  }

  @Test
  @DisplayName("冻结参考的 domainProduct 被暴露，供跨域事件校验读取")
  void exposesDomainProduct() {
    var ontology = loader().load(validOntologyDir);

    assertThat(ontology.mdm().domainProduct()).isEqualTo("BORDER");
    assertThat(ontology.events().domainProduct()).isEqualTo("BORDER");
  }

  @Test
  @DisplayName("冻结参考的 payloadSchema / internalIdentities / description 不再被丢弃")
  void keepsFrozenReferenceDetails() {
    var ontology = loader().load(validOntologyDir);

    assertThat(ontology.events().frozen())
        .allSatisfy(e -> assertThat(e.payloadSchema()).isNotBlank());
    assertThat(ontology.iam().internalIdentities()).isNotEmpty();
    assertThat(ontology.iam().internalIdentities().get(0).id()).isEqualTo("system");
    assertThat(ontology.iam().iamRoles())
        .allSatisfy(r -> assertThat(r.description()).isNotBlank());
  }

  // ---------- 发现 4：顺序必须稳定 ----------

  @Test
  @DisplayName("对象类型 / 关系 / 动作的迭代顺序与 YAML 声明顺序一致")
  void preservesDeclarationOrder() {
    var ontology = loader().load(validOntologyDir);

    // ontology.yaml 中 objectTypes 的声明顺序
    assertThat(ontology.objectTypes().keySet())
        .containsExactly(
            "otp_control_order",
            "otp_vessel",
            "otp_inspection_task",
            "otp_ward",
            "otp_person",
            "otp_terminal",
            "otp_disposal_task");

    // relations.yaml 中 links 的声明顺序
    assertThat(ontology.linkTypes().keySet())
        .containsExactly(
            "BELONGS_TO_WARD",
            "MATCHES_VESSEL",
            "GENERATES_TASK",
            "DERIVED_FROM_ORDER",
            "ASSIGNED_TO",
            "AT_BERTH",
            "HAS_ORDER");

    // ontology.yaml 中 actionTypes 的声明顺序：
    // inspection-task-actions.yaml → disposal-task-actions.yaml → control-order-actions.yaml
    assertThat(ontology.actionTypes().keySet())
        .containsExactly(
            "createInspectionTask",
            "assignInspectionTask",
            "submitInspectionResult",
            "createDisposalTask",
            "startDisposalTask",
            "completeDisposalTask",
            "closeDisposalTask",
            "closeControlOrder",
            "markOrderDisposed",
            "suspendControlOrder");
  }

  @Test
  @DisplayName("effects.set / permissions 等映射保持 YAML 声明顺序")
  void preservesMapOrderInsideDefinitions() {
    var ontology = loader().load(validOntologyDir);

    ActionTypeDef assign = ontology.actionTypes().get("assignInspectionTask");
    assertThat(assign.effects().update().set().keySet())
        .containsExactly(
            "status", "assignee_id", "operator", "order_code", "sla");

    assertThat(ontology.linkTypes().get("BELONGS_TO_WARD").permissions().keySet())
        .containsExactly("read", "write");
    assertThat(ontology.linkTypes().get("BELONGS_TO_WARD").permissions().get("read"))
        .containsExactly("duty_officer", "inspector", "commander", "admin");
  }

  @Test
  @DisplayName("连续两次加载得到完全相同的迭代顺序")
  void producesStableOrderAcrossLoads() {
    var first = loader().load(validOntologyDir);
    var second = loader().load(validOntologyDir);

    assertThat(List.copyOf(first.objectTypes().keySet()))
        .containsExactlyElementsOf(second.objectTypes().keySet());
    assertThat(List.copyOf(first.linkTypes().keySet()))
        .containsExactlyElementsOf(second.linkTypes().keySet());
    assertThat(List.copyOf(first.actionTypes().keySet()))
        .containsExactlyElementsOf(second.actionTypes().keySet());
  }

  // ---------- 发现 5：关键语义字段必须真正必填 ----------

  @Test
  @DisplayName("Action 缺少 riskLevel 时报错 —— R3 审批闸门不允许被静默丢失")
  void rejectsMissingRiskLevel() {
    Path dir = fixture("ontology/missing-risk-level");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("缺少必填字段 riskLevel");
  }

  @Test
  @DisplayName("关系缺少 cardinality 时报错")
  void rejectsMissingCardinality() {
    Path dir = fixture("ontology/missing-cardinality");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("缺少必填字段 cardinality");
  }

  @Test
  @DisplayName("属性缺少 type 时报错")
  void rejectsMissingPropertyType() {
    Path dir = fixture("ontology/missing-property-type");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("缺少必填字段 type");
  }

  @Test
  @DisplayName("结构段的可空性有明确的判定方法，不让下游猜")
  void exposesNullabilityPredicates() {
    var ontology = loader().load(validOntologyDir);

    ObjectTypeDef order = ontology.objectTypes().get("otp_control_order");
    assertThat(order.hasLifecycle()).isTrue();
    assertThat(ontology.objectTypes().get("otp_person").hasLifecycle()).isFalse();

    ActionTypeDef submit = ontology.actionTypes().get("submitInspectionResult");
    assertThat(submit.hasRequest()).isTrue();
    assertThat(submit.hasAuthorization()).isTrue();
    assertThat(submit.hasEffects()).isTrue();
    assertThat(submit.hasOutcome()).isTrue();
    assertThat(submit.riskLevel()).isEqualTo("R2");
  }

  // ---------- 发现 6：溯源 ----------

  @Test
  @DisplayName("每个定义都能查到自己的源 YAML 文件")
  void exposesSourceFileForEachDefinition() {
    var ontology = loader().load(validOntologyDir);

    assertThat(ontology.objectTypes().get("otp_vessel").sourceFile())
        .isEqualTo("object-types/vessel.yaml");
    assertThat(ontology.linkTypes().get("HAS_ORDER").sourceFile())
        .isEqualTo("link-types/relations.yaml");
    assertThat(ontology.actionTypes().get("submitInspectionResult").sourceFile())
        .isEqualTo("action-types/inspection-task-actions.yaml");
    assertThat(ontology.actionTypes().get("closeControlOrder").sourceFile())
        .isEqualTo("action-types/control-order-actions.yaml");
    assertThat(ontology.functions().get("computeTaskSla").sourceFile())
        .isEqualTo("functions/functions.yaml");
    assertThat(ontology.sharedProperties().get("tenant_id").sourceFile())
        .isEqualTo("properties/shared.yaml");
    assertThat(ontology.roles().get(0).sourceFile()).isEqualTo("roles.yaml");

    // 属性继承其所属对象类型的源文件
    assertThat(ontology.objectTypes().get("otp_vessel").properties().get(0).sourceFile())
        .isEqualTo("object-types/vessel.yaml");
  }

  @Test
  @DisplayName("来源索引可以按定义 id 反查源文件")
  void exposesSourceIndex() {
    var ontology = loader().load(validOntologyDir);

    assertThat(ontology.sources().sourceOf("otp_vessel"))
        .isEqualTo(
            validOntologyDir.resolve("object-types/vessel.yaml").toAbsolutePath().normalize());
    assertThat(ontology.sources().sourceOf("HAS_ORDER"))
        .isEqualTo(
            validOntologyDir.resolve("link-types/relations.yaml").toAbsolutePath().normalize());
    assertThat(ontology.sources().sourceOf("no-such-definition")).isNull();
  }

  // ---------- Minor 7 / 8 / 12 / 13 / 14 ----------

  @Test
  @DisplayName("LinkEffect 缺少 target 时报错，而不是静默成 null")
  void rejectsLinkEffectWithoutTarget() {
    Path dir = fixture("ontology/link-missing-target");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("缺少必填字段 target");
  }

  @Test
  @DisplayName("标量保留原始类型：default: 1 是 Integer，const: 1 也是 Integer")
  void keepsScalarTypesConsistent() {
    var ontology = loader().load(validOntologyDir);

    ObjectTypeDef task = ontology.objectTypes().get("otp_inspection_task");
    assertThat(task.properties())
        .filteredOn(p -> "object_version".equals(p.name()))
        .isEmpty();

    // shared.yaml 里的 object_version default: 1
    assertThat(ontology.sharedProperties().get("object_version").defaultValue())
        .isEqualTo(1);
    assertThat(ontology.sharedProperties().get("object_version").defaultValue())
        .isInstanceOf(Integer.class);
  }

  @Test
  @DisplayName("default 与 const 走同一条强类型通道：Integer / Boolean / Double 都不被字符串化")
  void keepsDefaultAndConstTypesIdentical() {
    Path dir = fixture("ontology/scalar-types");
    var ontology = loader().load(dir);

    assertThat(ontology.sharedProperties().get("retry_limit").defaultValue())
        .isEqualTo(120)
        .isInstanceOf(Integer.class);
    assertThat(ontology.sharedProperties().get("enabled").defaultValue())
        .isEqualTo(true)
        .isInstanceOf(Boolean.class);
    assertThat(ontology.sharedProperties().get("ratio").defaultValue())
        .isEqualTo(1.5)
        .isInstanceOf(Double.class);

    var set = ontology.actionTypes().get("createInspectionTask").effects().update().set();
    assertThat(set.get("retry_limit").literal()).isEqualTo(120).isInstanceOf(Integer.class);
    assertThat(set.get("enabled").literal()).isEqualTo(true).isInstanceOf(Boolean.class);
    assertThat(set.get("ratio").literal()).isEqualTo(1.5).isInstanceOf(Double.class);
  }

  @Test
  @DisplayName("audit.logFields 与顶层 auditLogFields 同时出现时报错")
  void rejectsDualAuditChannels() {
    Path dir = fixture("ontology/dual-audit");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("auditLogFields");
  }

  @Test
  @DisplayName("ontology.yaml 引用的路径越出本体目录时报错")
  void rejectsPathEscape() {
    Path dir = fixture("ontology/path-escape");

    assertThatThrownBy(() -> loader().load(dir))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("越出本体目录");
  }

  @Test
  @DisplayName("多行折叠块值的未知字段，报错行号是键所在行而非值所在行")
  void reportsKeyLineForMultilineUnknownField() {
    Path dir = fixture("ontology/unknown-field-multiline");
    Path file = dir.resolve("object-types/control-order.yaml");

    LoadException exception =
        org.junit.jupiter.api.Assertions.assertThrows(
            LoadException.class, () -> loader().load(dir));

    // dispalyName 在第 7 行；折叠块的值从第 8 行开始。
    assertThat(exception.line()).isEqualTo(7);
    assertThat(exception.getMessage())
        .isEqualTo(file.toString() + ":7 - 字段 dispalyName 不被识别");
  }

  @Test
  @DisplayName("嵌套层级内的未知字段分别被定位")
  void rejectsNestedUnknownFields() {
    // lifecycle 内
    assertThatThrownBy(() -> loader().load(fixture("ontology/nested-unknown-field/lifecycle")))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("transiitons 不被识别");

    // effects.update 内
    assertThatThrownBy(() -> loader().load(fixture("ontology/nested-unknown-field/effects")))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("sett 不被识别");

    // outcome 分支的 then 内
    assertThatThrownBy(() -> loader().load(fixture("ontology/nested-unknown-field/outcome")))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("eventz 不被识别");

    // request.properties 项内
    assertThatThrownBy(() -> loader().load(fixture("ontology/nested-unknown-field/request")))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("typoField 不被识别");

    // roles.yaml 内
    assertThatThrownBy(() -> loader().load(fixture("ontology/nested-unknown-field/roles-file")))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("permissionz 不被识别");
  }
}
