package com.example.border.ontology.reference;

/**
 * IAM 角色码。
 *
 * <p>可空性：{@code id} 必填；{@code name} 可空；{@code description} 可空（纯说明）。
 */
public record IamRole(String id, String name, String description) {}
