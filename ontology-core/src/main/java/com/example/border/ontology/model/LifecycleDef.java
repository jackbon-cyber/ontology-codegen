package com.example.border.ontology.model;

import java.util.List;

/**
 * 对象类型的状态机声明。
 *
 * @param stateField 状态字段名（该对象的一个属性）
 * @param initial 初始状态
 * @param transitions 状态迁移
 * @param externalStates 外部置入的状态 —— <b>不由任何 Action 触发</b>，但仍属合法状态
 *     （如超时扫描置入的 {@code OVERDUE}）。这些状态不参与「从 initial 出发可达」的判定，
 *     但必须出现在状态字段的枚举内（由 {@code OntologyValidator} 校验）。
 */
public record LifecycleDef(
    String stateField, String initial, List<TransitionDef> transitions, List<String> externalStates) {

  public LifecycleDef {
    transitions = transitions == null ? List.of() : List.copyOf(transitions);
    externalStates = externalStates == null ? List.of() : List.copyOf(externalStates);
  }

  /** 兼容两参构造（无外部状态）。 */
  public LifecycleDef(String stateField, String initial, List<TransitionDef> transitions) {
    this(stateField, initial, transitions, List.of());
  }

  /** 该状态是否由外部置入（不要求从 initial 可达）。 */
  public boolean isExternalState(String state) {
    return externalStates.contains(state);
  }
}
