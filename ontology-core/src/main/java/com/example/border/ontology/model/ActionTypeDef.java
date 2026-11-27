package com.example.border.ontology.model;

import java.util.List;

/**
 * Action Type 定义。
 *
 * <p>可空性逐字段说明：
 *
 * <ul>
 *   <li>{@code id} / {@code target} —— 必填。
 *   <li>{@code name} / {@code summary} —— 可空（纯说明）。
 *   <li>{@code targetKey} —— 可空；缺省时下游回落到对象类型的身份键。
 *   <li>{@code riskLevel} —— <b>必填</b>（语义必填）。取值见 {@link #ALLOWED_RISK_LEVELS}。
 *       {@code R3} 是「不可逆动作必须人工审批」的治理闸门标记，绝不允许为 null。
 *   <li>{@code request} —— <b>可空</b>。是否声明入参请用 {@link #hasRequest()} 判定。
 *   <li>{@code validation} —— 永不为 null；缺省为空列表。
 *   <li>{@code authorization} —— <b>可空</b>。是否声明授权请用 {@link #hasAuthorization()} 判定。
 *   <li>{@code effects} —— <b>可空</b>。是否声明副作用请用 {@link #hasEffects()} 判定。
 *   <li>{@code outcome} —— <b>可空</b>。是否声明分支请用 {@link #hasOutcome()} 判定。
 *   <li>{@code auditLogFields} —— 永不为 null；缺省为空列表。
 *   <li>{@code sourceFile} —— 必填，该 Action 所属的 YAML 文件（相对本体根目录的 POSIX 路径）。
 * </ul>
 */
public record ActionTypeDef(
    String id,
    String name,
    String target,
    String targetKey,
    String riskLevel,
    String summary,
    RequestDef request,
    List<RuleDef> validation,
    AuthorizationDef authorization,
    EffectDef effects,
    OutcomeDef outcome,
    List<String> auditLogFields,
    String sourceFile) {

  /** 允许的风险等级。 */
  public static final List<String> ALLOWED_RISK_LEVELS = List.of("R1", "R2", "R3");

  public ActionTypeDef {
    validation = validation == null ? List.of() : List.copyOf(validation);
    auditLogFields = auditLogFields == null ? List.of() : List.copyOf(auditLogFields);
  }

  /** 是否声明了入参。{@code request} 可空，下游必须先调用本方法。 */
  public boolean hasRequest() {
    return request != null;
  }

  /** 是否声明了授权。{@code authorization} 可空，下游必须先调用本方法。 */
  public boolean hasAuthorization() {
    return authorization != null;
  }

  /** 是否声明了副作用。{@code effects} 可空，下游必须先调用本方法。 */
  public boolean hasEffects() {
    return effects != null;
  }

  /** 是否声明了条件化分支。{@code outcome} 可空，下游必须先调用本方法。 */
  public boolean hasOutcome() {
    return outcome != null;
  }
}
