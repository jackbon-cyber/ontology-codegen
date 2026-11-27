package com.example.border.ontology.generator.relation;

import com.example.border.ontology.generator.spring.RelationPlan;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.Ontology;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 外键的完整规格 —— 表、列、被引用表与被引用列。
 *
 * <p><b>外键归属（表 + 列）一律取自 {@link RelationPlan}</b>：它是 Task 5 与 Task 6
 * 共享的唯一真源。本类只在其上补充「被引用哪一列」这一层信息，
 * <b>不重新实现</b>外键落表判定 —— 两处并存必然漂移，漂移即产出悬空外键约束。
 *
 * <h2>被引用列恒为目标表的主键 {@code id}</h2>
 *
 * <p>迁移脚本的外键约束 SHALL 引用目标表的主键 {@code id} 列，与实体侧
 * {@code @JoinColumn(name = "...")} 未指定 {@code referencedColumnName} 时的默认语义一致
 * （JPA 默认指向目标实体的主键）。
 *
 * <p>三条理由：
 *
 * <ol>
 *   <li><b>JPA 的默认行为是硬约束</b>，不能靠 DDL 迁就 —— 改实体生成逻辑会让
 *       {@code mappedBy} 双向映射的语义变复杂。
 *   <li><b>组合唯一约束无法被单列外键引用</b>：H2 要求被引用列是主键或单列唯一约束，
 *       而目标对象可能有<b>多个</b> {@code identityKeys}（如 {@code otp_control_order}
 *       的 {@code [order_code, vessel_id]}）。按业务身份键引用会让同一套外键在不同目标上
 *       语义不同（单身份键取该键、多身份键回落 {@code id}）—— 那更糟。
 *   <li><b>{@code identityKeys} 的定位是业务身份键</b>（实体匹配规则、唯一索引），
 *       不是物理外键目标。
 * </ol>
 *
 * <p>因此外键列的 SQL 类型恒为 {@code VARCHAR(26)} —— 与目标主键的类型一致。
 */
public final class ForeignKeySpec {

  /** 被引用列：恒为目标表的主键 {@code id}。 */
  public static final String REFERENCED_COLUMN = "id";

  /** 外键列的 SQL 类型：与目标主键 {@code id VARCHAR(26)} 一致。 */
  public static final String COLUMN_TYPE = "VARCHAR(26)";

  /** 一条外键的完整规格。 */
  public record Spec(
      LinkTypeDef link,
      /** 外键所在表（恒为 source 表 —— 外键总在「多」的一侧）。 */
      String table,
      /** 外键列名。 */
      String column,
      /** 被引用的表。 */
      String targetTable,
      /** 被引用的列（恒为 {@code id}）。 */
      String targetColumn,
      /** 外键列的 SQL 类型。 */
      String columnType) {}
  private final List<Spec> specs;

  private ForeignKeySpec(List<Spec> specs) {
    this.specs = specs;
  }

  /** 由本体构建全部外键规格。 */
  public static ForeignKeySpec of(Ontology ontology) {
    RelationPlan plan = RelationPlan.of(ontology);
    List<Spec> specs = new ArrayList<>();
    for (LinkTypeDef link : plan.foreignKeyOwners()) {
      specs.add(
          new Spec(
              link,
              plan.foreignKeyTable(link),
              plan.foreignKeyColumn(link),
              link.target(),
              REFERENCED_COLUMN,
              COLUMN_TYPE));
    }
    return new ForeignKeySpec(specs);
  }

  /**
   * 被引用列 —— 恒为目标表的主键 {@code id}。
   *
   * <p>本方法<b>没有其他调用方</b>：被引用列是常量语义，不需要按目标对象类型分派
   * （分派正是旧实现的漂移来源）。保留为常量字段 {@link #REFERENCED_COLUMN} 即可。
   */
  public static String referencedColumnOf() {
    return REFERENCED_COLUMN;
  }

  /** 全部外键规格。 */
  public List<Spec> all() {
    return specs;
  }

  /** 落在指定表上的外键。 */
  public List<Spec> ownedBy(String table) {
    List<Spec> result = new ArrayList<>();
    for (Spec spec : specs) {
      if (spec.table().equals(table)) {
        result.add(spec);
      }
    }
    return result;
  }

  /** 以指定表为 source 的外键 —— 种子解析关系标注时用。 */
  public Map<String, Spec> bySourceTable(String table) {
    Map<String, Spec> result = new LinkedHashMap<>();
    for (Spec spec : specs) {
      if (spec.table().equals(table)) {
        result.put(spec.link().id(), spec);
      }
    }
    return result;
  }
}
