package com.example.border.ontology.runtime;

import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 本体变更分析 —— 回答「这次改动会影响什么、能不能热加载」。
 *
 * <p><b>为什么需要它</b>：本体里有一部分改动是<b>热加载能生效</b>的
 * （动作的规则、分支、副作用、事件），另一部分是<b>热加载不了</b>的
 * （对象类型新增字段、关系类型变化 —— 那些要改表结构、要改实体类）。
 *
 * <p>如果不管，用户改完点「重新加载」，界面说「已生效」，
 * 但新增的字段根本没进数据库 —— 那比明确说「这个改动需要重新构建」糟得多。
 *
 * <p><b>分析结果分三档</b>：
 * <ul>
 *   <li><b>可热加载</b> —— 动作的行为变了，重新加载即生效；</li>
 *   <li><b>部分可热加载</b> —— 行为生效了，但有结构改动需要重新构建；</li>
 *   <li><b>不可热加载</b> —— 改动涉及结构，必须重新构建并重启。</li>
 * </ul>
 *
 * <p><b>判据从本体声明推导，不靠猜</b>：结构层的改动就是
 * 「对象类型的属性集合变了」与「关系类型变了」。
 */
public final class OntologyChangeAnalyzer {

  private OntologyChangeAnalyzer() {}

  /**
   * 一次变更分析的结论。
   *
   * @param reloadable 行为层改动 —— 热加载即生效
   * @param structural 结构层改动 —— 需要重新构建并重启
   * @param addedActions 新增的动作
   * @param removedActions 移除的动作
   * @param changedActions 行为发生变化的动作
   * @param addedObjectTypes 新增的对象类型
   * @param removedObjectTypes 移除的对象类型
   * @param changedObjectTypes 属性集合变化的对象类型
   * @param changedLinkTypes 变化的关系类型
   */
  public record ChangeReport(
      List<String> reloadable,
      List<String> structural,
      List<String> addedActions,
      List<String> removedActions,
      List<String> changedActions,
      List<String> addedObjectTypes,
      List<String> removedObjectTypes,
      List<String> changedObjectTypes,
      List<String> changedLinkTypes) {

    public ChangeReport {
      reloadable = reloadable == null ? List.of() : List.copyOf(reloadable);
      structural = structural == null ? List.of() : List.copyOf(structural);
      addedActions = addedActions == null ? List.of() : List.copyOf(addedActions);
      removedActions = removedActions == null ? List.of() : List.copyOf(removedActions);
      changedActions = changedActions == null ? List.of() : List.copyOf(changedActions);
      addedObjectTypes = addedObjectTypes == null ? List.of() : List.copyOf(addedObjectTypes);
      removedObjectTypes = removedObjectTypes == null ? List.of() : List.copyOf(removedObjectTypes);
      changedObjectTypes = changedObjectTypes == null ? List.of() : List.copyOf(changedObjectTypes);
      changedLinkTypes = changedLinkTypes == null ? List.of() : List.copyOf(changedLinkTypes);
    }

    /** 是否有结构层改动（需要重新构建）。 */
    public boolean hasStructuralChange() {
      return !structural.isEmpty();
    }

    /** 是否有任何改动。 */
    public boolean hasAnyChange() {
      return !reloadable.isEmpty() || hasStructuralChange();
    }

    /** 是否可以只靠热加载就完全生效。 */
    public boolean fullyReloadable() {
      return hasAnyChange() && !hasStructuralChange();
    }
  }

  /**
   * 对比两版本体，算出变更影响。
   *
   * @param oldOntology 旧版本（首次加载时可为 null）
   * @param newOntology 新版本
   * @return 变更报告
   */
  public static ChangeReport analyze(Ontology oldOntology, Ontology newOntology) {
    List<String> reloadable = new ArrayList<>();
    List<String> structural = new ArrayList<>();
    List<String> addedActions = new ArrayList<>();
    List<String> removedActions = new ArrayList<>();
    List<String> changedActions = new ArrayList<>();
    List<String> addedObjectTypes = new ArrayList<>();
    List<String> removedObjectTypes = new ArrayList<>();
    List<String> changedObjectTypes = new ArrayList<>();
    List<String> changedLinkTypes = new ArrayList<>();

    if (oldOntology == null) {
      // 首次加载 —— 全部算「可热加载」，因为这时还没有生效版本可比。
      reloadable.addAll(newOntology.actionTypes().keySet());
      return new ChangeReport(
          reloadable,
          structural,
          addedActions,
          removedActions,
          changedActions,
          addedObjectTypes,
          removedObjectTypes,
          changedObjectTypes,
          changedLinkTypes);
    }

    // ---- 动作层 ----
    Set<String> oldActionIds = oldOntology.actionTypes().keySet();
    Set<String> newActionIds = newOntology.actionTypes().keySet();
    for (String actionId : newActionIds) {
      ActionTypeDef old = oldOntology.actionTypes().get(actionId);
      ActionTypeDef now = newOntology.actionTypes().get(actionId);
      if (old == null) {
        addedActions.add(actionId);
        reloadable.add(actionId);
      } else if (!old.equals(now)) {
        changedActions.add(actionId);
        reloadable.add(actionId);
      }
    }
    for (String actionId : oldActionIds) {
      if (!newActionIds.contains(actionId)) {
        removedActions.add(actionId);
      }
    }

    // ---- 结构层：对象类型的属性集合 ----
    Set<String> oldObjectTypeIds = oldOntology.objectTypes().keySet();
    Set<String> newObjectTypeIds = newOntology.objectTypes().keySet();
    for (String objectTypeId : newObjectTypeIds) {
      ObjectTypeDef old = oldOntology.objectTypes().get(objectTypeId);
      ObjectTypeDef now = newOntology.objectTypes().get(objectTypeId);
      if (old == null) {
        addedObjectTypes.add(objectTypeId);
        structural.add("新增对象类型 " + objectTypeId + "（需要建表）");
        continue;
      }
      if (!old.equals(now)) {
        // 属性集合变了 → 要改表结构。
        // 只改描述文字 → 不改表结构，热加载即可。
        if (!propertyNames(old).equals(propertyNames(now))) {
          changedObjectTypes.add(objectTypeId);
          structural.add(
              "对象类型 " + objectTypeId + " 的属性集合变了（需要改表结构并重新构建）");
        }
      }
    }
    for (String objectTypeId : oldObjectTypeIds) {
      if (!newObjectTypeIds.contains(objectTypeId)) {
        removedObjectTypes.add(objectTypeId);
        structural.add("移除对象类型 " + objectTypeId + "（需要重新构建）");
      }
    }

    // ---- 结构层：关系类型 ----
    for (Map.Entry<String, com.example.border.ontology.model.LinkTypeDef> entry :
        newOntology.linkTypes().entrySet()) {
      com.example.border.ontology.model.LinkTypeDef old =
          oldOntology.linkTypes().get(entry.getKey());
      if (old != null && !old.equals(entry.getValue())) {
        changedLinkTypes.add(entry.getKey());
        structural.add("关系类型 " + entry.getKey() + " 变了（需要改表结构并重新构建）");
      }
    }

    // ---- 共享属性 ----
    if (!oldOntology.sharedProperties().equals(newOntology.sharedProperties())) {
      structural.add("共享属性变了（所有对象类型的表结构都受影响，需要重新构建）");
    }

    return new ChangeReport(
        reloadable,
        structural,
        addedActions,
        removedActions,
        changedActions,
        addedObjectTypes,
        removedObjectTypes,
        changedObjectTypes,
        changedLinkTypes);
  }

  /** 对象类型的属性名集合。 */
  private static Set<String> propertyNames(ObjectTypeDef type) {
    Set<String> names = new LinkedHashSet<>();
    for (com.example.border.ontology.model.PropertyDef property : type.properties()) {
      names.add(property.name());
    }
    return names;
  }

  /**
   * 变更影响的分档说明 —— 给界面看的。
   *
   * @param report 变更报告
   * @return 每一条改动的说明
   */
  public static List<Map<String, Object>> describe(ChangeReport report) {
    List<Map<String, Object>> described = new ArrayList<>();
    for (String actionId : report.addedActions()) {
      described.add(entry("动作新增", actionId, "热加载即可生效", true));
    }
    for (String actionId : report.changedActions()) {
      described.add(entry("动作行为变更", actionId, "热加载即可生效", true));
    }
    for (String actionId : report.removedActions()) {
      described.add(entry("动作移除", actionId, "热加载后该动作不再可用", true));
    }
    for (String note : report.structural()) {
      described.add(entry("结构层变更", "-", note, false));
    }
    return described;
  }

  private static Map<String, Object> entry(
      String kind, String subject, String effect, boolean reloadable) {
    Map<String, Object> item = new LinkedHashMap<>();
    item.put("kind", kind);
    item.put("subject", subject);
    item.put("effect", effect);
    item.put("reloadable", reloadable);
    return item;
  }
}
