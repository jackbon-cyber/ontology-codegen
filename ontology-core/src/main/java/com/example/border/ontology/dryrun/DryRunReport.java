package com.example.border.ontology.dryrun;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 试运行报告 —— 「这个动作如果现在执行，会发生什么」的完整预演。
 *
 * <h2>它和「执行」的区别</h2>
 *
 * <p>执行会改数据、写审计、发事件；试运行<b>一件都不做</b>。
 * 它只在内存里把「如果执行会怎样」算出来给智能体看。
 *
 * <p><b>这是 Palantir 式语义平台的关键能力</b>：智能体在「提议动作」与
 * 「执行动作」之间必须有一步「给我看后果」—— 否则它就是在盲操作。
 * 对不可逆动作（R3），这一步尤其重要。
 *
 * <h2>为什么报告里既有「能否执行」也有「会发生什么」</h2>
 *
 * <p>这是两类<b>不同</b>的信息，智能体都要：
 *
 * <ul>
 *   <li>{@code executable} —— 能不能做。关卡全过才有值。
 *   <li>{@code propertyUpdates} / {@code objectCreations} / {@code linkCreations}
 *       —— 做了会改什么。<b>即使不能执行也要算出来</b>：
 *       智能体常说「我知道现在权限不够，但我想让你告诉我这次提交会把状态改成什么」，
 *       那是它去申请审批时需要的依据。
 *   <li>{@code branch} —— 会走哪条分支、触发哪些待办与事件。
 * </ul>
 *
 * <p><b>为什么失败时也返回报告而不是抛异常</b>：
 * 试运行的<b>目的就是回答「为什么不行」</b>。抛异常会让调用方只拿到一个错误码，
 * 拿不到「哪一关卡没过、差什么」。抛异常适合「执行」，不适合「预演」。
 */
public record DryRunReport(
    String actionId,
    boolean executable,
    List<DryRunFinding> findings,
    Map<String, Object> resolvedParams,
    Map<String, Object> targetSnapshot,
    List<PropertyUpdatePreview> propertyUpdates,
    List<ObjectCreationPreview> objectCreations,
    List<LinkCreationPreview> linkCreations,
    BranchPreview branch) {

  public DryRunReport {
    findings = List.copyOf(findings);
    // 不能用 Map.copyOf —— 它拒绝 null 值，而对象的属性合法地可能是 null
    // （例如尚未填写的可选字段）。这里只做不可变包装，保留 null。
    resolvedParams = unmodifiableOrdered(resolvedParams);
    targetSnapshot = unmodifiableOrdered(targetSnapshot);
    propertyUpdates = List.copyOf(propertyUpdates);
    objectCreations = List.copyOf(objectCreations);
    linkCreations = List.copyOf(linkCreations);
  }

  /**
   * 不可变但保序、且允许 null 值的 Map。
   *
   * <p>{@code Map.copyOf} 既拒绝 null 值，又不保证迭代顺序 ——
   * 两个都不适合这里：快照里合法地有 null 值，而错误消息里的参数顺序需要可预期。
   */
  private static Map<String, Object> unmodifiableOrdered(Map<String, Object> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }

  /** 失败在哪一关卡。 */
  public java.util.Optional<DryRunFinding> firstFailure() {
    return findings.stream().filter(finding -> !finding.passed()).findFirst();
  }

  /** 该动作是否需要走人工审批通道。 */
  public boolean requiresApproval() {
    return findings.stream()
        .anyMatch(
            finding ->
                DryRunFinding.STAGE_RISK_GATE.equals(finding.stage()) && !finding.passed());
  }

  /**
   * 一条属性更新的预演。
   *
   * @param objectType 目标对象类型
   * @param property 属性名
   * @param before 变更前的值
   * @param after 变更后的值
   */
  public record PropertyUpdatePreview(
      String objectType, String property, Object before, Object after) {}

  /**
   * 一个待创建对象的预演。
   *
   * @param objectType 对象类型
   * @param attributes 将要写入的属性
   */
  public record ObjectCreationPreview(String objectType, Map<String, Object> attributes) {

    public ObjectCreationPreview {
      attributes = unmodifiableOrdered(attributes);
    }
  }

  /**
   * 一条待建立关系的预演。
   *
   * @param linkTypeId 关系类型 id
   * @param sourceObjectType 源对象类型
   * @param targetObjectType 目标对象类型
   * @param targetKeyValue 目标定位键值
   */
  public record LinkCreationPreview(
      String linkTypeId, String sourceObjectType, String targetObjectType, String targetKeyValue) {}

  /**
   * 分支预演 —— 走哪条分支、会触发什么。
   *
   * @param field 分支判据字段
   * @param value 判据取值
   * @param matched 是否命中了已声明分支
   * @param pendingActions 命中的分支会创建的待办动作
   * @param requiredApprovals 命中的分支会创建的审批单
   * @param events 命中的分支会发布的事件
   */
  public record BranchPreview(
      String field,
      Object value,
      boolean matched,
      List<String> pendingActions,
      List<String> requiredApprovals,
      List<EventPreview> events) {

    public BranchPreview {
      pendingActions = List.copyOf(pendingActions);
      requiredApprovals = List.copyOf(requiredApprovals);
      events = List.copyOf(events);
    }
  }

  /** 事件预演。 */
  public record EventPreview(String type, Map<String, Object> payload) {

    public EventPreview {
      payload = unmodifiableOrdered(payload);
    }
  }

  /**
   * 便利构造 —— 供实现方构造报告时保持 Map 保序。
   *
   * @param source 源 Map
   * @return 保序不可变 Map
   */
  public static Map<String, Object> ordered(Map<String, Object> source) {
    return new LinkedHashMap<>(source);
  }
}
