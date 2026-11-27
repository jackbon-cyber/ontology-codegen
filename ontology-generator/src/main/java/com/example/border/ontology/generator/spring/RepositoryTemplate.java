package com.example.border.ontology.generator.spring;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.PropertyDef;
import java.util.ArrayList;
import java.util.List;

/**
 * Repository 模板。
 *
 * <p>生成 Spring Data JPA 接口：{@code <实体名>Repository extends JpaRepository<实体, String>}。
 * 主键类型固定为 {@code String}（ULID）。
 *
 * <p><b>身份键查找方法</b>：每个 {@code identityKeys} 生成一个
 * {@code findBy<键>(类型 键值)} 方法，返回候选列表 ——
 * 身份键可能是<b>组合键</b>（如 {@code order_code + vessel_id}），
 * 单键查找只能筛出候选，最终由 Action 执行入口按定位键挑出目标。
 */
public final class RepositoryTemplate {

  private RepositoryTemplate() {}

  /** 渲染 Repository 源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ObjectTypeDef def) {
    String entityName = SpringGenerator.entityClassName(def.id());
    String repositoryName = entityName.replace("Entity", "Repository");

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".repository;\n\n");
    body.append("import ")
        .append(SpringGenerator.BASE_PACKAGE)
        .append(".entity.")
        .append(entityName)
        .append(";\n");
    body.append("import java.util.List;\n");
    body.append("import org.springframework.data.jpa.repository.JpaRepository;\n");
    body.append("import org.springframework.stereotype.Repository;\n\n");
    body.append("/**\n");
    body.append(" * ")
        .append(def.name() == null ? def.id() : def.name())
        .append("（")
        .append(def.id())
        .append("）的数据访问接口。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Repository\n");
    body.append("public interface ").append(repositoryName).append(" extends JpaRepository<")
        .append(entityName)
        .append(", String> {\n");

    List<String> methods = new ArrayList<>();
    for (String identityKey : def.identityKeys()) {
      methods.add(identityKeyMethod(def, identityKey));
    }
    for (int i = 0; i < methods.size(); i++) {
      body.append("\n");
      body.append("  /** 按身份键 {@code ").append(def.identityKeys().get(i)).append("} 查找候选记录。 */\n");
      body.append("  ").append(methods.get(i)).append(";\n");
    }
    body.append("}\n");
    return body.toString();
  }

  /** 身份键查找方法签名。 */
  private static String identityKeyMethod(ObjectTypeDef def, String identityKey) {
    String field = SpringGenerator.toCamelCase(identityKey);
    String type = "String";
    for (PropertyDef property : def.properties()) {
      if (property.name().equals(identityKey)) {
        type = SpringGenerator.javaType(property);
        break;
      }
    }
    return "List<" + SpringGenerator.entityClassName(def.id()) + "> findBy"
        + SpringGenerator.capitalize(field) + "(" + type + " " + field + ")";
  }
}
