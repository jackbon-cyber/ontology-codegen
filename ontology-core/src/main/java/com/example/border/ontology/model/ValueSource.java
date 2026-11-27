package com.example.border.ontology.model;

/** 值表达式来源。 */
public enum ValueSource {
  /** 字面量常量。 */
  CONST,
  /** Action 入参，如 {@code request.result}。 */
  REQUEST,
  /** 目标对象当前属性，如 {@code target.status}。 */
  TARGET,
  /** 运行时上下文，如 {@code context.userId}。 */
  CONTEXT,
  /** 函数返回值，如 {@code fn.computeSla}。 */
  FN
}
