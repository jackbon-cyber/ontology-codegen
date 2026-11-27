package com.example.border.ontology.semantic;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 语义目录 —— 本体快照到「智能体看得懂的语义视图」的投影。
 *
 * <p><b>这个测试要回答的问题</b>：智能体需要的四个答案
 * （有哪些实体、实体之间有什么关系、有哪些规则、能执行什么动作）
 * 能不能从本体里<b>一份</b>投影出来？
 *
 * <p><b>为什么用真实本体</b>：夹具是为「校验器的某条规则」设计的，
 * 可能恰好缺字段、用例不完整。真实本体是线上要跑的那份。
 */
class SemanticCatalogTest {

  /** 真实本体目录。 */
  private static final Path REAL_ONTOLOGY = Path.of("..", "ontology").toAbsolutePath().normalize();

  private static SemanticCatalog catalog() {
    Ontology ontology = new OntologyLoader().load(REAL_ONTOLOGY);
    return SemanticCatalog.project(ontology);
  }

  // ==================================================================
  // 1. 有哪些实体
  // ==================================================================

  @Test
  @DisplayName("目录带出全部对象类型，且每个都带身份键与属性")
  void projectsAllObjectTypes() {
    SemanticCatalog catalog = catalog();

    assertThat(catalog.objectTypes()).isNotEmpty();
    assertThat(catalog.objectType("otp_vessel")).isNotNull();
    assertThat(catalog.objectType("otp_vessel").name()).isEqualTo("船舶");
    assertThat(catalog.objectType("otp_vessel").identityKeys()).containsExactly("vessel_id");
    assertThat(catalog.objectType("otp_vessel").properties())
        .anySatisfy(
            property -> {
              assertThat(property.name()).isEqualTo("vessel_type");
              assertThat(property.enumValues()).contains("CONTAINER");
              assertThat(property.description()).isNotBlank();
            });
  }

  @Test
  @DisplayName("对象类型的描述被保留 —— 智能体据此知道「这个实体是干什么的」")
  void keepsObjectTypeDescription() {
    SemanticCatalog catalog = catalog();

    assertThat(catalog.objectType("otp_vessel").description()).isNotBlank();
    assertThat(catalog.objectType("otp_inspection_task").description()).isNotBlank();
    assertThat(catalog.objectType("otp_disposal_task").description()).isNotBlank();
  }

  @Test
  @DisplayName("状态机被投影出来 —— 「哪些动作能把对象推到哪个状态」")
  void projectsLifecycleTransitions() {
    SemanticCatalog catalog = catalog();

    SemanticCatalog.Lifecycle lifecycle = catalog.objectType("otp_inspection_task").lifecycle();
    assertThat(lifecycle).isNotNull();
    assertThat(lifecycle.stateField()).isEqualTo("status");
    assertThat(lifecycle.initial()).isEqualTo("PENDING");
    assertThat(lifecycle.transitions())
        .anySatisfy(
            transition -> {
              assertThat(transition.from()).isEqualTo("PENDING");
              assertThat(transition.to()).isEqualTo("IN_PROGRESS");
              assertThat(transition.action()).isEqualTo("assignInspectionTask");
            });
  }

  // ==================================================================
  // 2. 实体之间有什么关系
  // ==================================================================

  @Test
  @DisplayName("目录带出全部关系类型，含方向、基数与描述")
  void projectsAllLinkTypes() {
    SemanticCatalog catalog = catalog();

    assertThat(catalog.linkTypes()).isNotEmpty();
    SemanticCatalog.LinkType link = catalog.linkType("MATCHES_VESSEL");
    assertThat(link).isNotNull();
    assertThat(link.source()).isEqualTo("otp_control_order");
    assertThat(link.target()).isEqualTo("otp_vessel");
    assertThat(link.cardinality()).isEqualTo("many_to_one");
    assertThat(link.inverse()).isEqualTo("HAS_ORDER");
    assertThat(link.description()).isNotBlank();
    assertThat(link.readableBy()).contains("duty_officer");
  }

  @Test
  @DisplayName("关系描述被保留 —— 「这条边在业务上意味着什么」")
  void keepsLinkDescription() {
    SemanticCatalog catalog = catalog();

    assertThat(catalog.linkType("GENERATES_TASK").description()).isNotBlank();
    assertThat(catalog.linkType("DERIVED_FROM_ORDER").description()).isNotBlank();
    // 同一条边的两个方向，业务含义完全不同 —— 没有描述只能靠 id 字面猜。
    assertThat(catalog.linkType("GENERATES_TASK").description())
        .isNotEqualTo(catalog.linkType("DERIVED_FROM_ORDER").description());
  }

  @Test
  @DisplayName("能按对象类型反查关系 —— 「这个实体连着什么」")
  void findsLinksOfObjectType() {
    SemanticCatalog catalog = catalog();

    assertThat(catalog.linksOf("otp_control_order"))
        .extracting(SemanticCatalog.LinkType::id)
        .contains("BELONGS_TO_WARD", "MATCHES_VESSEL", "GENERATES_TASK");
    assertThat(catalog.linksOf("otp_vessel"))
        .extracting(SemanticCatalog.LinkType::id)
        .contains("AT_BERTH", "HAS_ORDER");
  }

  // ==================================================================
  // 3. 有哪些规则
  // ==================================================================

  @Test
  @DisplayName("动作的规则、授权与副作用都被投影出来")
  void projectsActionContract() {
    SemanticCatalog catalog = catalog();

    SemanticCatalog.Action action = catalog.action("startDisposalTask");
    assertThat(action).isNotNull();
    assertThat(action.target()).isEqualTo("otp_disposal_task");
    assertThat(action.targetKey()).isEqualTo("task_code");
    assertThat(action.riskLevel()).isEqualTo("R1");
    assertThat(action.summary()).isNotBlank();

    // 入参：必填与枚举都要在。
    assertThat(action.parameters())
        .anySatisfy(
            parameter -> {
              assertThat(parameter.name()).isEqualTo("assignee_id");
              assertThat(parameter.required()).isTrue();
            });

    // 副作用：改哪些字段、值从哪来。
    assertThat(action.effects()).isNotNull();
    assertThat(action.effects().updates())
        .anySatisfy(
            update -> {
              assertThat(update.property()).isEqualTo("status");
              assertThat(update.value().literal()).isEqualTo("IN_PROGRESS");
            });

    // 授权：谁能做。
    assertThat(action.authorization()).isNotNull();
    assertThat(action.authorization().allow()).containsExactly("commander");
    assertThat(action.requiresApproval()).isFalse();
  }

  @Test
  @DisplayName("R3 动作的 requiresApproval 为真 —— 与运行时闸门同判据")
  void marksR3ActionAsRequiringApproval() {
    SemanticCatalog catalog = catalog();

    SemanticCatalog.Action action = catalog.action("closeControlOrder");
    assertThat(action.riskLevel()).isEqualTo("R3");
    assertThat(action.requiresApproval()).isTrue();
  }

  @Test
  @DisplayName("创建型动作没有 targetKey，但有新建对象的副作用")
  void projectsCreateOnlyAction() {
    SemanticCatalog catalog = catalog();

    SemanticCatalog.Action action = catalog.action("createInspectionTask");
    assertThat(action.targetKey()).isNull();
    assertThat(action.effects()).isNotNull();
    assertThat(action.effects().creations())
        .anySatisfy(
            creation -> {
              assertThat(creation.object()).isEqualTo("otp_inspection_task");
              assertThat(creation.values()).containsKey("task_code");
            });
  }

  // ==================================================================
  // 4. 能执行什么动作
  // ==================================================================

  @Test
  @DisplayName("目录带出全部动作，并能把动作反查到目标对象类型上")
  void projectsAllActions() {
    SemanticCatalog catalog = catalog();

    assertThat(catalog.actions()).isNotEmpty();
    assertThat(catalog.actionsOn("otp_disposal_task"))
        .extracting(SemanticCatalog.Action::id)
        .contains("startDisposalTask", "completeDisposalTask", "closeDisposalTask");
  }

  @Test
  @DisplayName("函数与角色也被投影出来 —— 「规则由哪个函数算出」「谁可以做」")
  void projectsFunctionsAndRoles() {
    SemanticCatalog catalog = catalog();

    assertThat(catalog.functions()).isNotEmpty();
    assertThat(catalog.functions())
        .anySatisfy(
            function -> {
              assertThat(function.id()).isEqualTo("hitControlRule");
              assertThat(function.inputs()).isNotEmpty();
            });

    assertThat(catalog.roles()).isNotEmpty();
    assertThat(catalog.roles())
        .anySatisfy(
            role -> {
              assertThat(role.id()).isEqualTo("commander");
              assertThat(role.permissions()).isNotEmpty();
            });
  }

  @Test
  @DisplayName("声明顺序被保留 —— 智能体看到的第一个动作就是本体作者写下的第一个")
  void keepsDeclarationOrder() {
    Ontology ontology = new OntologyLoader().load(REAL_ONTOLOGY);
    SemanticCatalog catalog = SemanticCatalog.project(ontology);

    assertThat(catalog.objectTypes())
        .extracting(SemanticCatalog.ObjectType::id)
        .containsExactlyElementsOf(ontology.objectTypes().keySet());
    assertThat(catalog.linkTypes())
        .extracting(SemanticCatalog.LinkType::id)
        .containsExactlyElementsOf(ontology.linkTypes().keySet());
    assertThat(catalog.actions())
        .extracting(SemanticCatalog.Action::id)
        .containsExactlyElementsOf(ontology.actionTypes().keySet());
  }

  @Test
  @DisplayName("查不到的 id 返回 null，而不是抛异常")
  void returnsNullForUnknownIds() {
    SemanticCatalog catalog = catalog();

    assertThat(catalog.objectType("otp_not_exist")).isNull();
    assertThat(catalog.linkType("NOT_A_LINK")).isNull();
    assertThat(catalog.action("notAnAction")).isNull();
  }
}
