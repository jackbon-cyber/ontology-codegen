package com.example.border.ontology.model;

/** 关系副作用：建立一条 link。{@code target} 必填。 */
public record LinkEffect(String link, ValueExpr target) {}
