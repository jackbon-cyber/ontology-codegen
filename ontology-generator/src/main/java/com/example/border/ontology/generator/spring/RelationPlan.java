package com.example.border.ontology.generator.spring;

import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.Ontology;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 关系映射的「外键归属」计划。
 *
 * <p><b>本类是 Task 5 与 Task 6 之间共享的外键归属判定的唯一真源。</b>
 * Task 6（迁移脚本 / DDL 生成器，位于 {@code …generator.migration} 包）<b>不得自行重写</b>
 * 一套外键判定 —— 那会与本类的语义漂移（{@code one_to_many} 落 source 表、配对去重），
 * 进而产出指向不存在列的<b>悬空外键约束</b>。
 *
 * <p>为支撑跨包复用，以下四个成员是 <b>public</b>：
 *
 * <ul>
 *   <li>{@link #of(Ontology)} —— 构建；
 *   <li>{@link #foreignKeyOwners()} —— 已去重的全部持外键关系；
 *   <li>{@link #foreignKeyTable(LinkTypeDef)} —— 外键所在表名；
 *   <li>{@link #foreignKeyColumn(LinkTypeDef)} —— 外键列名。
 * </ul>
 *
 * <p>其余成员保持<b>包级私有</b> —— 暴露最小必要面。
 *
 * <p>回答三个问题：哪条关系持有外键列、外键列落在哪张表、以及这条关系在实体上是什么形态。
 *
 * <p><b>基数语义</b>（本体约定）：
 *
 * <ul>
 *   <li>{@code many_to_one}：source 多、target 一 ⇒ 外键在 <b>source</b> 表；
 *   <li>{@code one_to_many}：source 多、target 一 ⇒ 外键同样在 <b>source</b> 表；
 *   <li>{@code one_to_one}：外键在 <b>source</b> 表；
 *   <li>{@code many_to_many}：两端都不持外键，由中间表承担。
 * </ul>
 *
 * <p>即「外键总在『多』的一侧」，而本体的「多」永远是 source 端。
 *
 * <p><b>inverse 配对的处理</b>：本体允许声明两条方向相反的关系互相配对
 * （如 {@code one_to_many} 的 S→T 与其 {@code many_to_one} 的 T→S）。
 * 这两条描述的是<b>同一</b>关系，若各自生成外键，会得到两个外键列。
 * 因此配对时<b>以 {@code one_to_many} 为准</b>：它持有外键（落在其 source 表），
 * 配对的 {@code many_to_one} <b>不生成任何字段</b> —— 其在 target 侧的视图
 * 正是 {@code one_to_many} 生成的反向集合，两者是同一个 JPA 双向映射的两端。
 */
public final class RelationPlan {

  /** link id → link 定义。 */
  private final Map<String, LinkTypeDef> byId;

  /** link id → 规范持有者 link id（配对时指向 {@code one_to_many}）。 */
  private final Map<String, String> canonicalOwnerId;

  private RelationPlan(Map<String, LinkTypeDef> byId, Map<String, String> canonicalOwnerId) {
    this.byId = byId;
    this.canonicalOwnerId = canonicalOwnerId;
  }

  /**
   * 由本体的全部关系构建。
   *
   * <p><b>public</b> —— Task 6 在 {@code …generator.migration} 包据此构建计划。
   */
  public static RelationPlan of(Ontology ontology) {
    return of(ontology.linkTypes().values());
  }

  /** 由一组关系构建。 */
  static RelationPlan of(Collection<LinkTypeDef> links) {
    Map<String, LinkTypeDef> byId = new LinkedHashMap<>();
    for (LinkTypeDef link : links) {
      byId.put(link.id(), link);
    }
    Map<String, String> canonical = new LinkedHashMap<>();
    for (LinkTypeDef link : links) {
      LinkTypeDef pair = pairedOneToMany(link, byId);
      if (pair != null) {
        canonical.put(link.id(), pair.id());
      }
    }
    return new RelationPlan(byId, canonical);
  }

  /**
   * 找出与本关系配对的 {@code one_to_many}（没有则返回 {@code null}）。
   *
   * <p>配对的判定有两个方向：本关系的 {@code inverse} 指向一条 {@code one_to_many}，
   * 或存在一条 {@code one_to_many} 的 {@code inverse} 指向本关系。
   */
  private static LinkTypeDef pairedOneToMany(
      LinkTypeDef link, Map<String, LinkTypeDef> byId) {
    if (!"many_to_one".equals(link.cardinality())) {
      return null;
    }
    if (link.inverse() != null) {
      LinkTypeDef byInverse = byId.get(link.inverse());
      if (byInverse != null && "one_to_many".equals(byInverse.cardinality())) {
        return byInverse;
      }
    }
    for (LinkTypeDef candidate : byId.values()) {
      if ("one_to_many".equals(candidate.cardinality())
          && candidate.inverse() != null
          && candidate.inverse().equals(link.id())) {
        return candidate;
      }
    }
    return null;
  }

  /** 该关系是否持有外键列（配对的 {@code many_to_one} 不持有）。 */
  boolean ownsForeignKey(LinkTypeDef link) {
    if ("many_to_many".equals(link.cardinality())) {
      return false;
    }
    return canonicalOwnerId(link).equals(link.id());
  }

  /** 该关系的规范持有者 id（自身，或配对的 {@code one_to_many}）。 */
  private String canonicalOwnerId(LinkTypeDef link) {
    String owner = canonicalOwnerId.get(link.id());
    return owner == null ? link.id() : owner;
  }

  /** 该关系的规范持有者（自身，或配对的 {@code one_to_many}）。 */
  LinkTypeDef canonicalOwner(LinkTypeDef link) {
    return byId.get(canonicalOwnerId(link));
  }

  /**
   * 外键所在的表（恒为规范持有者的 source 表）。
   *
   * <p><b>public</b> —— Task 6 建外键约束时需要表名。
   */
  public String foreignKeyTable(LinkTypeDef link) {
    return canonicalOwner(link).source();
  }

  /**
   * 外键列名（取自规范持有者，保证同一关系只有一个外键列）。
   *
   * <p><b>public</b> —— Task 6 建外键约束时需要列名。
   */
  public String foreignKeyColumn(LinkTypeDef link) {
    return canonicalOwner(link).id().toLowerCase() + "_id";
  }

  /**
   * 全部持有外键的关系（已去重）—— 迁移脚本生成器据此建外键约束。
   *
   * <p><b>public</b> —— 这是 Task 6 复用外键归属判定的<b>唯一入口</b>。
   */
  public List<LinkTypeDef> foreignKeyOwners() {
    List<LinkTypeDef> result = new ArrayList<>();
    Set<String> seen = new LinkedHashSet<>();
    for (LinkTypeDef link : byId.values()) {
      if (ownsForeignKey(link) && seen.add(link.id())) {
        result.add(link);
      }
    }
    return result;
  }
}
