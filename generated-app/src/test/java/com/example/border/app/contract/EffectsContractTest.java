package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.action.value.ValueResolver;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.CreateEffect;
import com.example.border.ontology.model.EffectDef;
import com.example.border.ontology.model.LinkEffect;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.UpdateEffect;
import com.example.border.ontology.model.ValueExpr;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试 7：副作用（{@code update} / {@code create} / {@code links}）按本体声明落库。
 *
 * <p><b>为什么这条契约值得单独守</b>：副作用是本体里唯一「会改变世界」的部分。
 * 参数校验、权限、审批、分支这些环节再严密，只要副作用落库的值与声明不符，
 * 业务事实就是错的 —— 而且往往<b>不报错</b>（值写进去了，只是写错了）。
 *
 * <p>本测试守两条：
 * <ol>
 *   <li><b>声明了的要写对</b>：每个 {@code update.set} / {@code create.set} 的字段，
 *       落库值必须等于本体表达式求出的值（期望值从本体求，不在测试里写死）；</li>
 *   <li><b>没声明的不能动</b>：目标行里未被声明的列，执行前后必须完全一致 ——
 *       副作用「顺手多改一列」是这类系统最常见的隐性缺陷。</li>
 * </ol>
 *
 * <p>第二条常被忽略：它挡不住「多写一个字段」造成的业务偏差 ——
 * 比如把状态越级写成 DONE、顺手把核查人填成了审批人。
 */
@SpringBootTest
class EffectsContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "effects");
  }

  /** 固定执行时刻 —— 让 {@code context.now} 的期望值可精确比对。 */
  private static final Instant FIXED_NOW = Instant.parse("2026-11-09T02:00:00Z");

  /** 自动维护的列：执行前后本来就会变，不参与「未声明列必须不变」的断言。 */
  private static final Set<String> AUTO_COLUMNS = Set.of("updated_at", "object_version");

  @Autowired JdbcTemplate jdbc;
  @Autowired org.springframework.context.ApplicationContext appContext;

  private ContractSupport support() {
    return new ContractSupport(jdbc, appContext);
  }

  // ==================================================================
  // update：声明了的写对，没声明的不动
  // ==================================================================

  @Test
  @DisplayName("effects.update 声明的每个字段，落库值都等于本体表达式求出的值")
  void updateEffectsMatchDeclaration() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("EF")) {
      ActionTypeDef def = support.action(scenario.actionId());
      UpdateEffect update = updateOf(def);
      if (update == null) {
        continue;
      }
      scenario.setups().forEach(setup -> setup.run(support));

      Map<String, Object> before = support.row(scenario.targetTable(), scenario.targetKeyColumn(),
          scenario.targetKeyValue());
      Map<String, Object> targetSnapshot = snapshotOf(before);

      support.execute(scenario, FIXED_NOW);

      Map<String, Object> after = support.row(scenario.targetTable(), scenario.targetKeyColumn(),
          scenario.targetKeyValue());

      Map<String, Object> params = support.withDefaults(def, scenario.params());
      ActionContext context =
          support.context(scenario.role(), params, FIXED_NOW);
      Map<String, Object> resolveScope = new LinkedHashMap<>(targetSnapshot);
      // 求值作用域：target 是执行前的目标快照（与生成物一致 —— 副作用应用时读的是执行前的值）。
      ActionContext resolveContext =
          new ActionContext(
              scenario.role(), scenario.role(), FIXED_NOW, resolveScope, params);

      for (Map.Entry<String, ValueExpr> entry : update.set().entrySet()) {
        String property = entry.getKey();
        if (isCollectionProperty(support, def, property)) {
          // 集合属性落在元素表里，由 collectionPropertyIsStoredInElementTable 单独核对。
          continue;
        }
        Object expected = resolveValue(support.resolver(), entry.getValue(), resolveContext, params);
        Object actual = after.get(property);
        assertThat(ContractSupport.normalize(actual))
            .as(
                "动作 %s（%s）的 %s 应按 effects.update 声明写成 %s，实际为 %s",
                scenario.actionId(), scenario.targetKeyValue(), property, expected, actual)
            .isEqualTo(ContractSupport.normalize(expected));
      }
    }
  }

  @Test
  @DisplayName("未被 effects.update 声明的列，执行前后完全一致")
  void unmentionedColumnsStayUntouched() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("EF2")) {
      ActionTypeDef def = support.action(scenario.actionId());
      UpdateEffect update = updateOf(def);
      if (update == null) {
        continue;
      }
      scenario.setups().forEach(setup -> setup.run(support));

      Map<String, Object> before = support.row(scenario.targetTable(), scenario.targetKeyColumn(),
          scenario.targetKeyValue());
      Set<String> declared = new HashSet<>(update.set().keySet());
      // 关系自己占有的外键列由 effects.links 声明，不在 update.set 里 ——
      // 它「本来就会变」，不能拿「未声明列不变」这条规则去卡它。
      Set<String> linkOwned = linkOwnedFkColumns(support, def);

      support.execute(scenario, FIXED_NOW);

      Map<String, Object> after = support.row(scenario.targetTable(), scenario.targetKeyColumn(),
          scenario.targetKeyValue());

      // 取执行前后列的<b>并集</b> —— 只看 before 的列会漏掉「执行后才出现的列」，
      // 而那恰恰是「副作用多写了一列」最典型的形态。
      Set<String> columns = new HashSet<>(before.keySet());
      columns.addAll(after.keySet());

      for (String column : columns) {
        if (declared.contains(column)
            || linkOwned.contains(column)
            || AUTO_COLUMNS.contains(column)) {
          continue;
        }
        assertThat(ContractSupport.normalize(after.get(column)))
            .as(
                "动作 %s（%s）未声明修改 %s，该列不应发生变化",
                scenario.actionId(), scenario.targetKeyValue(), column)
            .isEqualTo(ContractSupport.normalize(before.get(column)));
      }
    }
  }

  // ==================================================================
  // create：新建对象的属性与声明一致
  // ==================================================================

  @Test
  @DisplayName("effects.create 产出的对象，属性与声明一致且此前不存在")
  void createEffectsProduceDeclaredObject() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("EF3")) {
      ActionTypeDef def = support.action(scenario.actionId());
      List<CreateEffect> creates = createsOf(def);
      if (creates.isEmpty()) {
        continue;
      }
      scenario.setups().forEach(setup -> setup.run(support));

      // 执行前该对象不存在。
      Integer before =
          jdbc.queryForObject(
              "SELECT COUNT(*) FROM " + scenario.targetTable() + " WHERE "
                  + scenario.targetKeyColumn() + " = ?",
              Integer.class,
              scenario.targetKeyValue());
      assertThat(before).as("执行前目标对象不应存在").isZero();

      Map<String, Object> params = support.withDefaults(def, scenario.params());
      ActionContext resolveContext =
          new ActionContext(scenario.role(), scenario.role(), FIXED_NOW, Map.of(), params);

      support.execute(scenario, FIXED_NOW);

      Map<String, Object> after = support.row(scenario.targetTable(), scenario.targetKeyColumn(),
          scenario.targetKeyValue());

      for (CreateEffect create : creates) {
        for (Map.Entry<String, ValueExpr> entry : create.set().entrySet()) {
          String property = entry.getKey();
          Object expected = resolveValue(support.resolver(), entry.getValue(), resolveContext, params);
          Object actual = after.get(property);
          assertThat(ContractSupport.normalize(actual))
              .as(
                  "动作 %s 创建的 %s.%s 应按 effects.create 声明写成 %s，实际为 %s",
                  scenario.actionId(), create.object(), property, expected, actual)
              .isEqualTo(ContractSupport.normalize(expected));
        }
      }
    }
  }

  @Test
  @DisplayName("effects.create 未声明的属性保持为空 —— 创建出的对象不夹带私货")
  void createdObjectHasNoUndeclaredValues() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("EF4")) {
      ActionTypeDef def = support.action(scenario.actionId());
      List<CreateEffect> creates = createsOf(def);
      if (creates.isEmpty()) {
        continue;
      }
      scenario.setups().forEach(setup -> setup.run(support));
      support.execute(scenario, FIXED_NOW);

      Map<String, Object> after = support.row(scenario.targetTable(), scenario.targetKeyColumn(),
          scenario.targetKeyValue());

      for (CreateEffect create : creates) {
        ObjectTypeDef createdType = support.ontology().objectTypes().get(create.object());
        assertThat(createdType).as("本体应有对象类型 %s", create.object()).isNotNull();
        Set<String> declared = new HashSet<>(create.set().keySet());
        for (PropertyDef property : createdType.properties()) {
          if (declared.contains(property.name())) {
            continue;
          }
          Object actual = after.get(property.name());
          assertThat(actual)
              .as(
                  "动作 %s 创建的 %s.%s 未在 effects.create 中声明，应为空",
                  scenario.actionId(), create.object(), property.name())
              .isNull();
        }
      }
    }
  }

  // ==================================================================
  // links：关系按声明建立
  // ==================================================================

  @Test
  @DisplayName("effects.links 声明的关系在目标行上建立起来 —— 外键指向被关联对象")
  void linkEffectsEstablishRelation() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("EF5")) {
      ActionTypeDef def = support.action(scenario.actionId());
      List<LinkEffect> links = linksOf(def);
      if (links.isEmpty()) {
        continue;
      }
      scenario.setups().forEach(setup -> setup.run(support));
      support.execute(scenario, FIXED_NOW);

      Map<String, Object> after = support.row(scenario.targetTable(), scenario.targetKeyColumn(),
          scenario.targetKeyValue());

      for (LinkEffect link : links) {
        String column = linkColumn(link.link());
        assertThat(after.get(column))
            .as(
                "动作 %s 声明的关系 %s 应在 %s.%s 上建立",
                scenario.actionId(), link.link(), scenario.targetTable(), column)
            .isNotNull();
      }
    }
  }

  @Test
  @DisplayName("关系建立起来的外键，指向的正是被关联对象本身")
  void linkForeignKeyPointsToTheLinkedObject() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("EF7")) {
      ActionTypeDef def = support.action(scenario.actionId());
      List<LinkEffect> links = linksOf(def);
      if (links.isEmpty()) {
        continue;
      }
      scenario.setups().forEach(setup -> setup.run(support));
      support.execute(scenario, FIXED_NOW);

      Map<String, Object> after = support.row(scenario.targetTable(), scenario.targetKeyColumn(),
          scenario.targetKeyValue());

      for (LinkEffect link : links) {
        com.example.border.ontology.model.LinkTypeDef linkType =
            support.ontology().linkTypes().get(link.link());
        assertThat(linkType).as("本体应声明关系 %s", link.link()).isNotNull();

        // 被关联对象的身份键 → 它所在表的主键。
        com.example.border.ontology.model.ObjectTypeDef linkedType =
            support.ontology().objectTypes().get(linkType.target());
        String identityKey = linkedType.identityKeys().get(0);
        String linkedTable = linkType.target();
        String linkedKey = String.valueOf(
            support.resolve(link.target(), support.withDefaults(def, scenario.params())));

        String expectedFk =
            String.valueOf(support.row(linkedTable, identityKey, linkedKey).get("id"));

        String column = linkColumn(link.link());
        assertThat(after.get(column))
            .as(
                "动作 %s 声明的关系 %s 应把 %s.%s 指向 %s（%s=%s）的那一行",
                scenario.actionId(), link.link(), scenario.targetTable(), column,
                linkedTable, identityKey, linkedKey)
            .isEqualTo(expectedFk);
      }
    }
  }

  /**
   * 本体声明的关系都被对应对象的属性覆盖 —— 不存在悬空关系。
   *
   * <p><b>这条曾经是空转</b>：所有动作的 {@code effects.links} 都是空的，
   * 于是断言「每个声明的关系都被声明过」永远成立 —— 一个永远为真的断言
   * 等于没有断言。现在本体真的声明了 {@code ASSIGNED_TO}，它才真正有意义。
   */
  @Test
  @DisplayName("本体声明的关系都被对应对象的属性覆盖 —— 不存在悬空关系")
  void declaredLinksAreKnownToOntology() {
    ContractSupport support = support();
    for (ActionTypeDef def : support.ontology().actionTypes().values()) {
      for (LinkEffect link : linksOf(def)) {
        assertThat(support.ontology().linkTypes().get(link.link()))
            .as("动作 %s 引用了未声明的关系 %s", def.id(), link.link())
            .isNotNull();
      }
    }
  }

  @Test
  @DisplayName("至少有一个动作真的声明了关系副作用 —— 链接能力不是空转的")
  void someActionActuallyDeclaresLinks() {
    ContractSupport support = support();
    long declaring =
        support.ontology().actionTypes().values().stream()
            .filter(def -> !linksOf(def).isEmpty())
            .count();

    assertThat(declaring)
        .as("若没有任何动作声明 effects.links，关系建立能力就从未被验证过")
        .isPositive();
  }

  // ==================================================================
  // 集合属性
  // ==================================================================

  @Test
  @DisplayName("集合属性的元素写入元素表 —— 集合不会退化成一段字符串")
  void collectionPropertyIsStoredInElementTable() {
    ContractSupport support = support();
    ContractSupport.Scenario scenario =
        support.scenarios("EF6").stream()
            .filter(s -> s.actionId().equals("submitInspectionResult"))
            .findFirst()
            .orElseThrow();
    scenario.setups().forEach(setup -> setup.run(support));

    Map<String, Object> before =
        support.row(scenario.targetTable(), scenario.targetKeyColumn(), scenario.targetKeyValue());
    String ownerId = String.valueOf(before.get("id"));

    support.execute(scenario, FIXED_NOW);

    List<String> refs =
        support.collection("otp_inspection_task_evidence_refs", ownerId, "evidence_refs");
    assertThat(refs).as("证据引用应写入元素表").containsExactly("EV-001");
  }

  // ==================================================================
  // 工具
  // ==================================================================

  /** 该属性是否声明为集合。 */
  private boolean isCollectionProperty(
      ContractSupport support, ActionTypeDef def, String property) {
    ObjectTypeDef target = support.ontology().objectTypes().get(def.target());
    if (target == null) {
      return false;
    }
    for (PropertyDef candidate : target.properties()) {
      if (candidate.name().equals(property)) {
        return candidate.collection();
      }
    }
    return false;
  }

  /** 取 update 副作用声明；无则返回 {@code null}。 */
  private UpdateEffect updateOf(ActionTypeDef def) {
    if (!def.hasEffects()) {
      return null;
    }
    EffectDef effects = def.effects();
    return effects.update();
  }

  /** 取 create 副作用声明。 */
  private List<CreateEffect> createsOf(ActionTypeDef def) {
    if (!def.hasEffects()) {
      return List.of();
    }
    return def.effects().create();
  }

  /** 取 links 副作用声明（含 create 里嵌套的 links）。 */
  private List<LinkEffect> linksOf(ActionTypeDef def) {
    List<LinkEffect> links = new ArrayList<>();
    if (!def.hasEffects()) {
      return links;
    }
    links.addAll(def.effects().links());
    for (CreateEffect create : def.effects().create()) {
      links.addAll(create.links());
    }
    return links;
  }

  /** 关系 id → 目标行上的外键列名（snake_case + _id）。 */
  private String linkColumn(String linkId) {
    return snake(linkId) + "_id";
  }

  /**
   * 该动作的关系自己占有的外键列。
   *
   * <p>关系的外键落在<b>持有方</b>的表上（见生成器 {@code RelationPlan} 的裁决）：
   * 未被 inverse 配对的 {@code many_to_one} 把外键放在源表；
   * 配对时由 {@code one_to_many} 一侧持有。
   *
   * <p>这些列由 {@code effects.links} 声明与写入，<b>不在 {@code update.set} 里</b> ——
   * 「未声明列必须不变」这条规则不能拿来卡它们。
   */
  private Set<String> linkOwnedFkColumns(ContractSupport support, ActionTypeDef def) {
    Set<String> columns = new HashSet<>();
    for (LinkEffect link : linksOf(def)) {
      com.example.border.ontology.model.LinkTypeDef linkType =
          support.ontology().linkTypes().get(link.link());
      if (linkType == null) {
        continue;
      }
      // 只有「持有方」才在本表上占外键列。
      String owner = support.linkFkOwner(linkType);
      if (owner.equals(def.target())) {
        columns.add(linkColumn(link.link()));
      }
    }
    return columns;
  }

  /** snake_case 化。 */
  private String snake(String name) {
    return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
  }

  /** 数据行 → 目标属性快照（键为属性名，即数据库列名）。 */
  private Map<String, Object> snapshotOf(Map<String, Object> row) {
    return new LinkedHashMap<>(row);
  }

  /**
   * 求出期望的列值 —— 与生成物的 {@code convert} 语义一致。
   *
   * <p>转换规则相同是刻意的：测试若用自己的一套转换规则，
   * 差异会被误判成「副作用没按声明生效」。
   */
  private Object resolveValue(
      ValueResolver resolver, ValueExpr expr, ActionContext context, Map<String, Object> params) {
    Object raw = resolver.resolve(expr, context, params);
    if (raw == null) {
      return null;
    }
    if (raw instanceof Instant instant) {
      return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
    if (raw instanceof LocalDateTime dateTime) {
      return dateTime;
    }
    if (raw instanceof Number number) {
      return number;
    }
    if (raw instanceof Boolean flag) {
      return flag;
    }
    return String.valueOf(raw);
  }
}
