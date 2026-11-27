package com.example.border.ontology.generator.migration;

import com.example.border.ontology.generator.Generator;
import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.ProvenanceWriter;
import com.example.border.ontology.generator.action.ActionGovernanceSchema;
import com.example.border.ontology.generator.relation.ForeignKeySpec;
import com.example.border.ontology.generator.spring.EntityTemplate;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.PropertyDef;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 迁移脚本生成器（Flyway {@code V1__init.sql}）。
 *
 * <p>产物含：每个 Object Type 一张表、基于 {@code identityKeys} 的唯一索引、
 * 外键约束、多对多关系的中间表，以及枚举属性的取值约束。
 *
 * <h2>外键归属</h2>
 *
 * <p>外键落在哪张表、叫什么列，<b>一律由 {@code RelationPlan} 决定</b>（经
 * {@link ForeignKeySpec} 统一成一份完整规格）—— 本类不另行判定。
 * 「外键总在『多』的一侧」，而本体的「多」永远是 source 端；配对关系
 * （{@code one_to_many} 与其 {@code many_to_one}）以 {@code one_to_many} 为规范持有者，
 * 只产生一个外键列。
 *
 * <h2>外键的被引用列</h2>
 *
 * <p>外键约束恒引用目标表的主键 {@code id} 列，与实体侧
 * {@code @JoinColumn(name = "...")} 未指定 {@code referencedColumnName} 时的默认语义一致。
 * 外键列的 SQL 类型随之恒为 {@code VARCHAR(26)}。
 *
 * <h2>SQL 方言与幂等</h2>
 *
 * <p>方言取 <b>H2（PostgreSQL 兼容模式）</b> —— 与 openspec 约定的技术栈一致
 * （H2 {@code MODE=PostgreSQL} + Flyway）。在该方言下经实测确认：
 *
 * <ul>
 *   <li>{@code CREATE TABLE IF NOT EXISTS} / {@code CREATE UNIQUE INDEX IF NOT EXISTS} 可重复执行；
 *   <li>{@code ALTER TABLE ... ADD CONSTRAINT IF NOT EXISTS} 可重复执行
 *       （<b>没有</b> {@code ALTER TABLE IF NOT EXISTS} 这种写法）；
 *   <li>外键的被引用列必须落在<b>唯一约束</b>或主键上 —— 仅有唯一索引不行，
 *       所以 {@code identityKeys} 同时以唯一约束与唯一索引两种形式落到 DDL 上。
 * </ul>
 */
public final class MigrationGenerator implements Generator {

  /** 产物相对 {@code outputRoot} 的路径（迁移脚本属于资源，落在根下而非 {@code generated/}）。 */
  public static final String RELATIVE_PATH = "db/migration/V1__init.sql";

  @Override
  public String name() {
    return "migration";
  }

  @Override
  public void generate(GeneratorContext ctx) throws IOException {
    String sql = render(ctx);
    Path target = ctx.outputRoot().resolve(RELATIVE_PATH);
    Files.createDirectories(target.getParent());
    ProvenanceWriter.writeHeader(
        target, ctx.descriptorSourcePath(), ctx.ontologyVersion(), ctx.contentHash());
    Files.writeString(target, sql, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
  }

  /** 渲染迁移脚本正文（不含溯源首行）。 */
  public String render(GeneratorContext ctx) {
    Ontology ontology = ctx.ontology();
    ForeignKeySpec foreignKeys = ForeignKeySpec.of(ontology);

    StringBuilder sb = new StringBuilder();
    sb.append("-- 由本体投影生成的数据库迁移脚本。\n");
    sb.append("-- 方言: H2（PostgreSQL 兼容模式）; 幂等: 本脚本可重复执行。\n\n");

    // 1) 业务表
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      sb.append(renderTable(ontology, def, foreignKeys));
      sb.append('\n');
    }

    // 2) 中间表（多对多）
    for (LinkTypeDef link : ontology.linkTypes().values()) {
      if (!"many_to_many".equals(link.cardinality())) {
        continue;
      }
      sb.append(renderJoinTable(link));
      sb.append('\n');
    }

    // 2.5) 集合属性的元素表 —— 集合属性不占主表列，元素落在附属表里。
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      for (PropertyDef property : allProperties(ontology, def)) {
        if (!property.collection()) {
          continue;
        }
        sb.append(renderCollectionTable(ontology, def, property));
        sb.append('\n');
      }
    }

    // 3) 唯一索引（identityKeys）
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      if (def.identityKeys().isEmpty()) {
        continue;
      }
      sb.append(
          "CREATE UNIQUE INDEX IF NOT EXISTS "
              + uniqueIndexName(def)
              + " ON "
              + def.id()
              + " ("
              + String.join(", ", def.identityKeys())
              + ");\n");
    }

    // 4) 外键约束 —— 表名与列名一律取自 RelationPlan。
    for (ForeignKeySpec.Spec spec : foreignKeys.all()) {
      sb.append(
          "ALTER TABLE "
              + spec.table()
              + " ADD CONSTRAINT IF NOT EXISTS "
              + foreignKeyName(spec.table(), spec.link().id())
              + " FOREIGN KEY ("
              + spec.column()
              + ") REFERENCES "
              + spec.targetTable()
              + " ("
              + spec.targetColumn()
              + ");\n");
    }

    // 5) 治理表 —— 待办、审批单、提案、审计与幂等。
    // 它们是平台自身的记录表，不是本体声明的业务对象，因此由生成层直接给出 DDL。
    sb.append("\n-- 治理表：待办、审批单、提案、审计与幂等（平台自身记录表）。\n");
    sb.append(ActionGovernanceSchema.DDL);

    return sb.toString();
  }

  // ------------------------------------------------------------------
  // 建表
  // ------------------------------------------------------------------

  /** 渲染一张业务表。 */
  private String renderTable(
      Ontology ontology, ObjectTypeDef def, ForeignKeySpec foreignKeys) {
    StringBuilder sb = new StringBuilder();
    sb.append("CREATE TABLE IF NOT EXISTS ").append(def.id()).append(" (\n");

    List<String> lines = new ArrayList<>();
    lines.add("    id VARCHAR(26) NOT NULL");

    for (PropertyDef property : allProperties(ontology, def)) {
      // 集合属性落在独立的元素表上 —— 主表不保留该列。
      if (property.collection()) {
        continue;
      }
      lines.add(
          "    "
              + property.name()
              + " "
              + sqlType(property)
              + (property.required() ? " NOT NULL" : ""));
    }

    // 落在本表上的外键列。
    for (ForeignKeySpec.Spec spec : foreignKeys.ownedBy(def.id())) {
      lines.add("    " + spec.column() + " " + spec.columnType());
    }

    // identityKeys：唯一约束 + 唯一索引。
    // 唯一约束是外键的被引用目标所必需的 —— H2 只接受 UNIQUE / PRIMARY KEY 作为外键目标。
    if (!def.identityKeys().isEmpty()) {
      lines.add(
          "    CONSTRAINT "
              + uniqueConstraintName(def)
              + " UNIQUE ("
              + String.join(", ", def.identityKeys())
              + ")");
    }

    // 枚举取值约束。
    for (PropertyDef property : allProperties(ontology, def)) {
      if (property.enumValues().isEmpty()) {
        continue;
      }
      lines.add(
          "    CONSTRAINT "
              + checkConstraintName(def, property)
              + " CHECK ("
              + property.name()
              + " IN ("
              + String.join(", ", property.enumValues().stream().map(v -> "'" + v + "'").toList())
              + "))");
    }

    lines.add("    CONSTRAINT " + primaryKeyName(def) + " PRIMARY KEY (id)");
    sb.append(String.join(",\n", lines));
    sb.append("\n);\n");
    return sb.toString();
  }

  /** 渲染集合属性的元素表：属主外键 + 元素列。 */
  private String renderCollectionTable(
      Ontology ontology, ObjectTypeDef def, PropertyDef property) {
    String table = EntityTemplate.collectionTableName(def, property);
    String owner = EntityTemplate.collectionOwnerColumn();
    StringBuilder sb = new StringBuilder();
    sb.append("CREATE TABLE IF NOT EXISTS ").append(table).append(" (\n");
    sb.append("    ").append(owner).append(" VARCHAR(26) NOT NULL,\n");
    sb.append("    ").append(property.name()).append(" ").append(sqlType(property)).append(" NOT NULL,\n");
    sb.append("    CONSTRAINT ")
        .append(primaryKeyNameOf(table))
        .append(" PRIMARY KEY (")
        .append(owner)
        .append(", ")
        .append(property.name())
        .append("),\n");
    sb.append("    CONSTRAINT ")
        .append("fk_")
        .append(table)
        .append("_owner")
        .append(" FOREIGN KEY (")
        .append(owner)
        .append(") REFERENCES ")
        .append(def.id())
        .append(" (id)\n");
    sb.append(");\n");
    return sb.toString();
  }

  /** 渲染中间表（多对多）：两端各一列外键。 */
  private String renderJoinTable(LinkTypeDef link) {
    String table = link.joinTable() == null ? link.id().toLowerCase() : link.joinTable();
    StringBuilder sb = new StringBuilder();
    sb.append("CREATE TABLE IF NOT EXISTS ").append(table).append(" (\n");
    sb.append("    id VARCHAR(26) NOT NULL,\n");
    sb.append("    ").append(link.source()).append("_id VARCHAR(26) NOT NULL,\n");
    sb.append("    ").append(link.target()).append("_id VARCHAR(26) NOT NULL,\n");
    sb.append("    CONSTRAINT ").append(primaryKeyNameOf(table)).append(" PRIMARY KEY (id),\n");
    sb.append("    CONSTRAINT ")
        .append(foreignKeyName(table, link.source()))
        .append(" FOREIGN KEY (")
        .append(link.source())
        .append("_id) REFERENCES ")
        .append(link.source())
        .append(" (id),\n");
    sb.append("    CONSTRAINT ")
        .append(foreignKeyName(table, link.target()))
        .append(" FOREIGN KEY (")
        .append(link.target())
        .append("_id) REFERENCES ")
        .append(link.target())
        .append(" (id),\n");
    // 关系唯一：同一对端点只允许一条关联 —— 重放时天然幂等。
    sb.append("    CONSTRAINT ")
        .append("uk_")
        .append(table)
        .append("_")
        .append(link.source())
        .append("_")
        .append(link.target())
        .append(" UNIQUE (")
        .append(link.source())
        .append("_id, ")
        .append(link.target())
        .append("_id)");
    sb.append("\n);\n");
    return sb.toString();
  }

  // ------------------------------------------------------------------
  // 命名规则
  // ------------------------------------------------------------------

  /** 主键约束名：{@code pk_<表名>}。 */
  public static String primaryKeyName(ObjectTypeDef def) {
    return primaryKeyNameOf(def.id());
  }

  private static String primaryKeyNameOf(String table) {
    return "pk_" + table;
  }

  /** 唯一约束名：{@code uk_<表名>_<键1>_<键2>}。 */
  public static String uniqueConstraintName(ObjectTypeDef def) {
    return "uk_" + def.id() + "_" + String.join("_", def.identityKeys());
  }

  /** 唯一索引名：{@code uk_<表名>_<键1>_<键2>}（与唯一约束同名 —— 两者承载同一条业务唯一性）。 */
  public static String uniqueIndexName(ObjectTypeDef def) {
    return uniqueConstraintName(def);
  }

  /** 枚举取值约束名：{@code ck_<表名>_<属性名>}。 */
  public static String checkConstraintName(ObjectTypeDef def, PropertyDef property) {
    return "ck_" + def.id() + "_" + property.name();
  }

  /** 外键约束名：{@code fk_<表名>_<关系名>}。 */
  public static String foreignKeyName(String table, String linkId) {
    return "fk_" + table + "_" + linkId.toLowerCase();
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 对象自身属性 + 共享属性。 */
  static List<PropertyDef> allProperties(Ontology ontology, ObjectTypeDef def) {
    List<PropertyDef> properties = new ArrayList<>(def.properties());
    properties.addAll(ontology.sharedProperties().values());
    return properties;
  }

  /** 属性类型 → SQL 列类型。 */
  static String sqlType(PropertyDef property) {
    return switch (property.type()) {
      case "string" -> "VARCHAR(255)";
      case "integer" -> "INTEGER";
      case "boolean" -> "BOOLEAN";
      case "datetime" -> "TIMESTAMP";
      case "decimal" -> "DECIMAL(19,4)";
      default -> "VARCHAR(255)";
    };
  }
}
