package com.example.border.ontology.reference;

import java.util.List;

/**
 * IAM 角色表（冻结参考 {@code _reference/iam-roles.yaml}）。
 *
 * <p>{@code domainProduct} 是本域产品标识（设计文档 §5.0）。
 */
public record IamRoles(
    List<IamRole> iamRoles,
    String scopeNaming,
    String dataScopeDefault,
    List<InternalIdentity> internalIdentities,
    String domainProduct) {

  public IamRoles {
    iamRoles = iamRoles == null ? List.of() : List.copyOf(iamRoles);
    internalIdentities = internalIdentities == null ? List.of() : List.copyOf(internalIdentities);
  }
}
