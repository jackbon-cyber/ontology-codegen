package com.example.border.app.runtime;

import com.example.border.app.action.ActionApprovalPermissions;
import com.example.border.app.ontology.OntologyLoadException;
import com.example.border.app.ontology.OntologyWorkbench;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.runtime.OntologyChangeAnalyzer;
import com.example.border.ontology.validator.ValidationResult;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 本体热加载 —— 「改 YAML → 生效」的那一步。
 *
 * <h2>它做什么</h2>
 *
 * <p>把本体目录里的 YAML <b>重新读一遍</b>，校验，通过后整体替换运行时引擎。
 * 替换之后，界面上改一条规则、下次执行就按新规则跑 —— <b>不用重启服务</b>。
 *
 * <h2>三条硬规矩</h2>
 *
 * <ol>
 *   <li><b>校验不过就不换</b> —— 本体非法时，旧版本继续跑。
 *       「校验不过还换」等于让一份坏本体接管运行时。</li>
 *   <li><b>要么全换，要么不换</b> —— 新版本完全构造成功才换。
 *       半生效比不生效危险得多。</li>
 *   <li><b>结构层改动不热加载</b> —— 新增字段要改表结构、要改实体类，
 *       那是重新构建的事。界面会明确说清楚，不会让人以为「生效了」。</li>
 * </ol>
 *
 * <h2>为什么校验用的是构建期同一套校验器</h2>
 *
 * <p>{@link OntologyWorkbench} 跑的是与构建期完全相同的两个校验器 ——
 * 「界面说通过」与「构建说通过」必须是同一件事。
 * 自己写一套「热加载专用校验」是这类系统最经典的分裂源。
 */
@Service
public class OntologyHotReloadService {

  private static final Logger LOG = LoggerFactory.getLogger(OntologyHotReloadService.class);

  private final OntologyWorkbench workbench;
  private final RuntimeActionEngineFactory factory;
  private final InterpreterOverrideRegistrar registrar;

  public OntologyHotReloadService(
      OntologyWorkbench workbench,
      RuntimeActionEngineFactory factory,
      InterpreterOverrideRegistrar registrar) {
    this.workbench = workbench;
    this.factory = factory;
    this.registrar = registrar;
  }

  /**
   * 重新加载本体。
   *
   * @param allowStructural 是否允许带结构层改动热加载（默认不允许 —— 那些要重新构建）
   * @return 重载结果
   */
  public ReloadOutcome reload(boolean allowStructural) {
    // ---- 第 1 步：加载 ----
    Ontology newOntology;
    try {
      newOntology = workbench.load();
    } catch (OntologyLoadException e) {
      throw new HotReloadException(
          "本体加载失败，当前版本继续生效: " + e.getMessage(), e, false);
    }

    // ---- 第 2 步：校验 ----
    ValidationResult validation = workbench.validate();
    if (!validation.isValid()) {
      throw new HotReloadException(
          "本体校验未通过，当前版本继续生效。共 "
              + validation.errors().size()
              + " 项错误",
          null,
          false,
          validation.errors(),
          validation.warnings());
    }

    // ---- 第 3 步：变更分析 ----
    Ontology oldOntology = factory.currentOntology();
    OntologyChangeAnalyzer.ChangeReport report =
        OntologyChangeAnalyzer.analyze(oldOntology, newOntology);

    if (report.hasStructuralChange() && !allowStructural) {
      throw new HotReloadException(
          "本次改动包含结构层变更，无法热加载。执行 mvn package 并重启服务后生效。",
          null,
          false,
          List.of(),
          validation.warnings(),
          report);
    }

    // ---- 第 4 步：换版 ----
    RuntimeActionEngineFactory.ReloadResult result = factory.reload(newOntology);

    // ---- 第 5 步：注册表与新版本体对齐 ----
    // 新增的动作此前在注册表里没有条目（它是运行时才出现的，
    // 生成期不可能有对应的执行器）；删除的动作必须摘除，
    // 否则它仍会按已被本体删除的旧规则执行 —— 半生效比彻底不可用危险得多。
    registrar.syncAfterReload(result.addedActions(), result.removedActions());

    // ---- 第 6 步：权限投影同步 ----
    // 审批权也是热加载的一部分：本体新增一个 R3 动作并给角色加了
    // approve:<动作id> 权限后，审批通道必须立刻走得通 ——
    // 否则新动作永远卡在「缺少审批权限」。
    ActionApprovalPermissions.overrideRuntimePermissions(rolePermissionsOf(newOntology));

    LOG.info(
        "本体已重新加载：行为变更 {} 项，结构变更 {} 项，动作总数 {}",
        result.changedActions().size(),
        report.structural().size(),
        result.actionIds().size());

    return new ReloadOutcome(result, report, validation.warnings());
  }

  /** 当前状态 —— 给界面显示「现在跑的是哪一版」。 */
  public CurrentStatus status() {
    Ontology ontology = factory.currentOntology();
    return new CurrentStatus(
        ontology.version(),
        factory.currentLoadedAt(),
        new ArrayList<>(ontology.actionTypes().keySet()),
        new ArrayList<>(ontology.objectTypes().keySet()),
        factory.engine().actionIds(),
        objectTypeCatalog(ontology));
  }

  /**
   * 对象类型的属性清单 —— 新建动作时用来生成「合法的副作用」。
   *
   * <p><b>为什么必须来自本体而不是前端硬编码</b>：动作的 {@code effects.set}
   * 只能写目标对象<b>真实存在</b>的属性（{@code OntologyValidator} 会逐键核对）。
   * 若前端写死一个字段名（比如 {@code status}），换个目标对象就必然校验失败 ——
   * 而失败发生在「整批原子提交」里，一次错就是全错，使用者无从下手。
   *
   * <p>所以这里把「每个对象类型有哪些属性、哪些是身份键、哪些是枚举」原样透出，
   * 让前端<b>按真实属性生成</b>模板 —— 生成出来的东西一定能通过校验。
   *
   * @param ontology 当前生效的本体快照
   * @return 对象类型 id → 属性清单（保持本体声明顺序）
   */
  private static Map<String, ObjectTypeCatalog> objectTypeCatalog(Ontology ontology) {
    Map<String, ObjectTypeCatalog> catalog = new LinkedHashMap<>();
    for (com.example.border.ontology.model.ObjectTypeDef type : ontology.objectTypes().values()) {
      List<PropertyCatalog> properties = new ArrayList<>();
      for (com.example.border.ontology.model.PropertyDef property : type.properties()) {
        properties.add(
            new PropertyCatalog(
                property.name(),
                property.type(),
                property.required(),
                property.enumValues(),
                property.defaultValue() == null ? null : String.valueOf(property.defaultValue()),
                type.identityKeys().contains(property.name())));
      }
      catalog.put(
          type.id(),
          new ObjectTypeCatalog(
              type.id(),
              type.name(),
              List.copyOf(type.identityKeys()),
              List.copyOf(properties),
              type.hasLifecycle()));
    }
    // 用 unmodifiableMap 而不是 Map.copyOf —— 后者不保证迭代顺序，
    // 而前端按声明顺序展示属性，前端顺序变了会让「第一个属性」随手改变。
    return Collections.unmodifiableMap(catalog);
  }

  /**
   * 从本体里取角色 → 权限清单。
   *
   * <p>与生成期的 {@code ActionApprovalPermissions} 投影<b>同一份口径</b>：
   * 同一份 {@code roles.yaml}，同一套前缀约定。
   * 两处口径分家的话，「本体说可以审批、运行时说不能」会极难定位。
   */
  private static Map<String, List<String>> rolePermissionsOf(Ontology ontology) {
    Map<String, List<String>> permissions = new LinkedHashMap<>();
    for (com.example.border.ontology.model.RoleDef role : ontology.roles()) {
      permissions.put(role.id(), List.copyOf(role.permissions()));
    }
    return permissions;
  }

  /**
   * 重载结果。
   *
   * @param reload 换版结果
   * @param report 变更分析
   * @param warnings 校验提示
   */
  public record ReloadOutcome(
      RuntimeActionEngineFactory.ReloadResult reload,
      OntologyChangeAnalyzer.ChangeReport report,
      List<String> warnings) {

    public ReloadOutcome {
      warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
  }

  /**
   * 当前生效状态。
   *
   * @param version 本体版本号
   * @param loadedAt 装载时刻
   * @param declaredActions 本体声明的动作 id
   * @param declaredObjectTypes 本体声明的对象类型 id
   * @param interpretedActions 解释器实际接管的动作 id
   * @param objectTypes 对象类型的属性清单 —— 新建要素时按它生成模板
   */
  public record CurrentStatus(
      String version,
      long loadedAt,
      List<String> declaredActions,
      List<String> declaredObjectTypes,
      List<String> interpretedActions,
      Map<String, ObjectTypeCatalog> objectTypes) {}

  /**
   * 一个对象类型的属性清单。
   *
   * @param id 对象类型 id
   * @param name 对象类型名
   * @param identityKeys 身份键（动作的 {@code targetKey} 只能取这些值）
   * @param properties 属性清单（保持本体声明顺序）
   * @param hasLifecycle 是否声明了状态机
   */
  public record ObjectTypeCatalog(
      String id,
      String name,
      List<String> identityKeys,
      List<PropertyCatalog> properties,
      boolean hasLifecycle) {}

  /**
   * 一个属性的元数据。
   *
   * @param name 属性名
   * @param type 属性类型
   * @param required 是否必填
   * @param enumValues 枚举取值（空列表表示不是枚举字段）
   * @param defaultValue 默认值（无默认值时为 null）
   * @param identityKey 是否是身份键
   */
  public record PropertyCatalog(
      String name,
      String type,
      boolean required,
      List<String> enumValues,
      String defaultValue,
      boolean identityKey) {}
}
