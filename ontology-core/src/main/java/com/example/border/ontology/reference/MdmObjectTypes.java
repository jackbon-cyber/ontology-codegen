package com.example.border.ontology.reference;

import java.util.List;

/**
 * MDM 对象类型表（冻结参考 {@code _reference/mdm-object-types.yaml}）。
 *
 * <p>{@code domainProduct} 是本域产品标识（设计文档 §5.0），跨域事件校验时与事件的 {@code producer} 比对。
 */
public record MdmObjectTypes(List<MdmObjectType> objectTypes, String domainProduct) {

  public MdmObjectTypes {
    objectTypes = objectTypes == null ? List.of() : List.copyOf(objectTypes);
  }
}
