package com.example.border.ontology.model;

/** 状态机迁移。 */
public record TransitionDef(String from, String to, String action) {}
