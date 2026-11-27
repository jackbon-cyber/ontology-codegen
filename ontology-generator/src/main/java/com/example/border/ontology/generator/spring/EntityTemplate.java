package com.example.border.ontology.generator.spring;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.PropertyDef;
import java.util.ArrayList;
import java.util.List;

/**
 * JPA 实体模板。
 *
 * <p>生成规则（见 openspec「对象类型的代码投影」「关系类型的代码投影」）：
 *
 * <ul>
 *   <li>类名 = 对象 id 去前缀后转驼峰 + {@code Entity}；物理主键固定为 {@code String id}（ULID）。
 *   <li>共享属性追加在对象自身属性之后。
 *   <li>{@code identityKeys} 落为 {@code @Table(uniqueConstraints = ...)} 上的组合唯一约束。
 *   <li>关系映射（外键总在「多」的一侧，即 source 端）：
 *       <ul>
 *         <li>{@code many_to_one} / {@code one_to_one} —— source 侧持外键；
 *         <li>{@code one_to_many} —— <b>source 侧</b>持外键（{@code @ManyToOne}），
 *             <b>target 侧</b>为纯反向集合（{@code @OneToMany(mappedBy = ...)}，不持外键）；
 *         <li>{@code many_to_many} —— 不在两端生成字段，而是单独生成一张以 {@code joinTable} 命名的中间表实体。
 *       </ul>
 * </ul>
 */
public final class EntityTemplate {

  private EntityTemplate() {}

  /** 渲染实体源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ObjectTypeDef def) {
    Ontology ontology = ctx.ontology();
    List<PropertyDef> properties = allProperties(ontology, def);
    RelationPlan plan = RelationPlan.of(ontology);

    // 本实体持有的外键关系（外键列落在本表）与纯反向集合关系。
    List<LinkTypeDef> owning = owningLinks(ontology, plan, def);
    List<LinkTypeDef> reverse = reverseCollections(ontology, def);

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".entity;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("jakarta.persistence.Column");
    imports.add("jakarta.persistence.Entity");
    imports.add("jakarta.persistence.Id");
    imports.add("jakarta.persistence.Table");
    if (!def.identityKeys().isEmpty()) {
      imports.add("jakarta.persistence.UniqueConstraint");
    }
    if (!owning.isEmpty()) {
      imports.add("jakarta.persistence.JoinColumn");
      imports.add("jakarta.persistence.ManyToOne");
      if (owning.stream().anyMatch(l -> "one_to_one".equals(l.cardinality()))) {
        imports.add("jakarta.persistence.OneToOne");
      }
    }
    if (!reverse.isEmpty()) {
      imports.add("jakarta.persistence.OneToMany");
    }
    if (properties.stream().anyMatch(PropertyDef::collection)) {
      imports.add("jakarta.persistence.CollectionTable");
      imports.add("jakarta.persistence.ElementCollection");
      imports.add("jakarta.persistence.JoinColumn");
      imports.add("java.util.ArrayList");
      imports.add("java.util.List");
    }
    if (properties.stream().anyMatch(p -> "object_version".equals(p.name()))) {
      imports.add("jakarta.persistence.Version");
    }
    boolean hasAutoTimestamp =
        properties.stream()
            .anyMatch(p -> "created_at".equals(p.name()) || "updated_at".equals(p.name()));
    // 必填且需要兜底（auto 或 default）的属性 —— 决定要不要生成 @PrePersist。
    boolean hasRequiredDefaults =
        properties.stream()
            .anyMatch(p -> p.required() && (p.auto() || p.defaultValue() != null));
    if (hasAutoTimestamp) {
      imports.add("jakarta.persistence.PrePersist");
      imports.add("jakarta.persistence.PreUpdate");
    }
    if (properties.stream().anyMatch(p -> "datetime".equals(p.type()))) {
      imports.add("java.time.LocalDateTime");
    }
    if (properties.stream().anyMatch(p -> "decimal".equals(p.type()))) {
      imports.add("java.math.BigDecimal");
    }
    if (!reverse.isEmpty()) {
      imports.add("java.util.ArrayList");
      imports.add("java.util.List");
    }
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * ").append(displayName(def)).append("（").append(def.id()).append("）的 JPA 实体。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Entity\n");
    body.append("@Table(\n");
    body.append("        name = \"").append(def.id()).append("\",\n");
    if (!def.identityKeys().isEmpty()) {
      body.append("        uniqueConstraints = {\n");
      body.append("            @UniqueConstraint(\n");
      body.append("                    name = \"")
          .append(SpringGenerator.uniqueConstraintName(def))
          .append("\",\n");
      body.append("                    columnNames = {");
      body.append(
          def.identityKeys().stream()
              .map(k -> "\"" + k + "\"")
              .reduce((a, b) -> a + ", " + b)
              .orElse(""));
      body.append("})\n");
      body.append("        }\n");
    }
    body.append(")\n");
    body.append("public class ").append(SpringGenerator.entityClassName(def.id())).append(" {\n\n");

    body.append("    /** 物理主键（ULID，26 位 Crockford Base32）。 */\n");
    body.append("    @Id\n");
    body.append("    private String id;\n\n");

    for (PropertyDef property : properties) {
      body.append("    /** ").append(describe(property)).append(" */\n");
      if (property.collection()) {
        // 集合属性用 @ElementCollection + 独立的元素表 —— 把它当标量列存储，
        // 调用方传进来的 List 会被截断成 "[a, b]" 这样的字符串，契约随即失效。
        body.append("    @ElementCollection(fetch = jakarta.persistence.FetchType.EAGER)\n");
        body.append("    @CollectionTable(\n");
        body.append("            name = \"")
            .append(collectionTableName(def, property))
            .append("\",\n");
        body.append("            joinColumns = @JoinColumn(name = \"")
            .append(collectionOwnerColumn())
            .append("\"))\n");
        body.append("    @Column(name = \"").append(property.name()).append("\")\n");
        body.append("    private ")
            .append(SpringGenerator.javaType(property))
            .append(" ")
            .append(SpringGenerator.toCamelCase(property.name()))
            .append(" = new ArrayList<>();\n\n");
        continue;
      }
      body.append("    @Column(name = \"")
          .append(property.name())
          .append("\", nullable = ")
          .append(!property.required())
          .append(")\n");
      if ("object_version".equals(property.name())) {
        body.append("    @Version\n");
      }
      body.append("    private ")
          .append(SpringGenerator.javaType(property))
          .append(" ")
          .append(SpringGenerator.toCamelCase(property.name()))
          .append(";\n\n");
    }

    // 持外键的关系：外键列落在本表（外键总在「多」的一侧，即 source 端）。
    for (LinkTypeDef link : owning) {
      body.append("    /** ").append(displayName(link)).append("（").append(link.id()).append("） */\n");
      body.append(
          "one_to_one".equals(link.cardinality()) ? "    @OneToOne\n" : "    @ManyToOne\n");
      body.append("    @JoinColumn(name = \"")
          .append(SpringGenerator.linkForeignKeyName(link))
          .append("\")\n");
      body.append("    private ")
          .append(SpringGenerator.entityClassName(link.target()))
          .append(" ")
          .append(SpringGenerator.toCamelCase(link.id()))
          .append(";\n\n");
    }

    // 纯反向集合：不持外键，由 source 侧的 @ManyToOne 维护。
    for (LinkTypeDef link : reverse) {
      body.append("    /** ").append(displayName(link)).append("（").append(link.id()).append("） */\n");
      body.append("    @OneToMany(mappedBy = \"")
          .append(SpringGenerator.toCamelCase(link.id()))
          .append("\")\n");
      body.append("    private List<")
          .append(SpringGenerator.entityClassName(link.source()))
          .append("> ")
          .append(SpringGenerator.toCamelCase(link.id()))
          .append(" = new ArrayList<>();\n\n");
    }

    body.append("    public ").append(SpringGenerator.entityClassName(def.id())).append("() {}\n\n");

    body.append("    public String getId() {\n        return id;\n    }\n\n");
    body.append("    public void setId(String id) {\n        this.id = id;\n    }\n\n");
    for (PropertyDef property : properties) {
      appendAccessors(body, SpringGenerator.toCamelCase(property.name()), SpringGenerator.javaType(property));
    }
    for (LinkTypeDef link : owning) {
      appendAccessors(
          body, SpringGenerator.toCamelCase(link.id()), SpringGenerator.entityClassName(link.target()));
    }
    for (LinkTypeDef link : reverse) {
      appendAccessors(
          body,
          SpringGenerator.toCamelCase(link.id()),
          "List<" + SpringGenerator.entityClassName(link.source()) + ">");
    }

    if (hasAutoTimestamp || hasRequiredDefaults) {
      body.append("    /**\n");
      body.append("     * 写入前补齐必填属性的缺省值。\n");
      body.append("     *\n");
      body.append("     * <p><b>为什么必须有这一步</b>：共享属性（{@code tenant_id}、{@code source_system} 等）\n");
      body.append("     * 在列上是 NOT NULL 的，而动作的 {@code effects.create} 只写业务属性 ——\n");
      body.append("     * 若没人补这些值，插入必然失败，且报错是「列不能为空」，\n");
      body.append("     * 完全指不到「本体共享属性没有默认值」这个真正的原因。\n");
      body.append("     */\n");
      body.append("    @PrePersist\n");
      body.append("    void onPersist() {\n");
      body.append("        LocalDateTime now = LocalDateTime.now();\n");
      for (PropertyDef property : properties) {
        if (!property.required()) {
          continue;
        }
        // 乐观锁版本由 Hibernate 的 @Version 管 —— 生成器不得插手，
        // 否则会把 Hibernate 刚初始化的版本号覆盖掉。
        if ("object_version".equals(property.name())) {
          continue;
        }
        String field = SpringGenerator.toCamelCase(property.name());
        body.append("        if (this.").append(field).append(" == null) {\n");
        if (property.auto()) {
          // auto: now —— 自动时间戳。
          body.append("            this.").append(field).append(" = now;\n");
        } else if (property.defaultValue() != null) {
          // 有默认值 —— 用默认值。
          body.append("            this.").append(field).append(" = ")
              .append(defaultLiteral(property)).append(";\n");
        } else if ("string".equals(property.type())) {
          // 没有默认值也没有自动规则 —— 对本域新建对象，来源记录就是它自己。
          body.append("            this.").append(field).append(" = this.id;\n");
        } else {
          // 其余类型只能给类型的零值 —— 宁可存一个明确的空值，
          // 也不要让插入在数据库层失败（失败会掩盖真正的业务问题）。
          body.append("            this.").append(field).append(" = ")
              .append(zeroLiteral(property)).append(";\n");
        }
        body.append("        }\n");
      }
      body.append("    }\n\n");
    }
    if (hasAutoTimestamp) {
      body.append("    /** 更新前刷新自动时间戳。 */\n");
      body.append("    @PreUpdate\n");
      body.append("    void onUpdate() {\n");
      body.append("        this.updatedAt = LocalDateTime.now();\n");
      body.append("    }\n");
    }

    body.append("}\n");
    return body.toString();
  }

  /**
   * 默认值的 Java 字面量。
   *
   * <p>字符串加引号；数字与布尔直接用字面量；{@code null} 用 {@code null}。
   */
  private static String defaultLiteral(PropertyDef property) {
    Object value = property.defaultValue();
    if (value == null) {
      return "null";
    }
    if (value instanceof String text) {
      return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
    return String.valueOf(value);
  }

  /** 类型的零值字面量 —— 用于既无默认值也无自动规则的必填属性。 */
  private static String zeroLiteral(PropertyDef property) {
    return switch (property.type()) {
      case "integer" -> "0";
      case "boolean" -> "false";
      case "decimal" -> "java.math.BigDecimal.ZERO";
      case "datetime" -> "now";
      default -> "\"\"";
    };
  }

  /**
   * 渲染中间表实体源码（不含溯源首行）。
   *
   * <p>多对多关系在两端都不生成字段，而是生成一张以 {@code joinTable} 命名的中间表实体，
   * 表上挂两端的外键。
   */
  public static String renderJoinEntity(GeneratorContext ctx, LinkTypeDef link) {
    String className = SpringGenerator.joinEntityClassName(link);
    String sourceEntity = SpringGenerator.entityClassName(link.source());
    String targetEntity = SpringGenerator.entityClassName(link.target());
    String sourceField = SpringGenerator.toCamelCase(SpringGenerator.baseClassName(link.source()));
    String targetField = SpringGenerator.toCamelCase(SpringGenerator.baseClassName(link.target()));

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".entity;\n\n");
    body.append("import jakarta.persistence.Entity;\n");
    body.append("import jakarta.persistence.Id;\n");
    body.append("import jakarta.persistence.JoinColumn;\n");
    body.append("import jakarta.persistence.ManyToOne;\n");
    body.append("import jakarta.persistence.Table;\n");
    body.append("\n");
    body.append("/**\n");
    body.append(" * ").append(displayName(link)).append("（").append(link.id())
        .append("）的中间表实体。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Entity\n");
    body.append("@Table(name = \"").append(link.joinTable()).append("\")\n");
    body.append("public class ").append(className).append(" {\n\n");
    body.append("    /** 物理主键（ULID）。 */\n");
    body.append("    @Id\n");
    body.append("    private String id;\n\n");
    body.append("    /** 源端外键。 */\n");
    body.append("    @ManyToOne\n");
    body.append("    @JoinColumn(name = \"").append(link.source()).append("_id\")\n");
    body.append("    private ").append(sourceEntity).append(" ").append(sourceField).append(";\n\n");
    body.append("    /** 目标端外键。 */\n");
    body.append("    @ManyToOne\n");
    body.append("    @JoinColumn(name = \"").append(link.target()).append("_id\")\n");
    body.append("    private ").append(targetEntity).append(" ").append(targetField).append(";\n\n");
    body.append("    public ").append(className).append("() {}\n\n");
    body.append("    public String getId() {\n        return id;\n    }\n\n");
    body.append("    public void setId(String id) {\n        this.id = id;\n    }\n\n");
    appendAccessors(body, sourceField, sourceEntity);
    appendAccessors(body, targetField, targetEntity);
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 对象自身属性 + 共享属性（共享属性追加在自身属性之后）。 */
  static List<PropertyDef> allProperties(Ontology ontology, ObjectTypeDef def) {
    List<PropertyDef> properties = new ArrayList<>(def.properties());
    properties.addAll(ontology.sharedProperties().values());
    return properties;
  }

  /**
   * 本实体<b>持外键</b>的关系（外键列落在本表）。
   *
   * <p>外键总在「多」的一侧，即 source 端：
   *
   * <ul>
   *   <li>{@code many_to_one} / {@code one_to_one} —— source 侧持外键；
   *   <li>{@code one_to_many} —— source 侧持外键（以 {@code @ManyToOne} 形态），
   *       target 侧只留纯反向集合；
   *   <li>与 {@code one_to_many} 配对的 {@code many_to_one} —— <b>不持外键</b>，
   *       避免同一关系生成两个外键列。
   * </ul>
   */
  static List<LinkTypeDef> owningLinks(
      Ontology ontology, RelationPlan plan, ObjectTypeDef def) {
    List<LinkTypeDef> result = new ArrayList<>();
    for (LinkTypeDef link : ontology.linkTypes().values()) {
      if (!def.id().equals(link.source())) {
        continue;
      }
      if ("many_to_many".equals(link.cardinality())) {
        continue;
      }
      if (!plan.ownsForeignKey(link)) {
        continue;
      }
      result.add(link);
    }
    return result;
  }

  /**
   * 本实体<b>只做反向集合</b>的关系（target 侧的 {@code one_to_many}）。
   *
   * <p>这类集合用 {@code @OneToMany(mappedBy = ...)} 表达，不持外键 —— 外键在 source 表。
   */
  static List<LinkTypeDef> reverseCollections(Ontology ontology, ObjectTypeDef def) {
    List<LinkTypeDef> result = new ArrayList<>();
    for (LinkTypeDef link : ontology.linkTypes().values()) {
      if (def.id().equals(link.target()) && "one_to_many".equals(link.cardinality())) {
        result.add(link);
      }
    }
    return result;
  }

  /**
   * 集合属性的元素表名。
   *
   * <p>命名规则 {@code <对象id>_<属性名>} —— 与对象表同前缀，肉眼可辨归属，
   * 且不会与任何对象表重名（对象表名都带 {@code otp_} 前缀且属性名不会含下划线分隔的对象名）。
   */
  public static String collectionTableName(ObjectTypeDef def, PropertyDef property) {
    return def.id() + "_" + property.name();
  }

  /** 集合元素表上的属主外键列名。 */
  public static String collectionOwnerColumn() {
    return "owner_id";
  }

  private static void appendAccessors(StringBuilder body, String field, String type) {
    String capitalized = SpringGenerator.capitalize(field);
    body.append("    public ").append(type).append(" get").append(capitalized)
        .append("() {\n        return ").append(field).append(";\n    }\n\n");
    body.append("    public void set").append(capitalized).append("(").append(type)
        .append(" ").append(field).append(") {\n        this.").append(field).append(" = ")
        .append(field).append(";\n    }\n\n");
  }

  private static String displayName(ObjectTypeDef def) {
    return def.name() == null ? def.id() : def.name();
  }

  private static String displayName(LinkTypeDef link) {
    return link.name() == null ? link.id() : link.name();
  }

  private static String describe(PropertyDef property) {
    if (property.description() == null || property.description().isBlank()) {
      return property.name();
    }
    return property.description().replace("\n", " ");
  }
}
