package com.example.border.ontology.reference;

/**
 * 本体内部的系统身份（不占 IAM 角色码）。
 *
 * <p>可空性：{@code id} 必填；{@code description} 可空（纯说明）。
 */
public record InternalIdentity(String id, String description) {}
