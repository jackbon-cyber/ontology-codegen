package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;

/**
 * 审计模板。
 *
 * <p>产出三个类：
 *
 * <ul>
 *   <li>{@code ActionAuditEntity} —— {@code action_audit} 表的 JPA 实体
 *   <li>{@code ActionAuditRepository} —— 数据访问接口
 *   <li>{@code AuditService} —— 审计写入
 * </ul>
 *
 * <p><b>审批人审计独立性</b>（openspec §7.6）：审计表里有<b>两列</b> ——
 * {@code operator}（实际执行者）与 {@code approved_by}（批准者）。
 * 二者<b>互不覆盖</b>：审批通过的 R3 动作，执行者与批准者分别落位，
 * 不同时可区分。
 *
 * <p><b>为什么不把审批者塞进 operator</b>：那会让「谁批准」这个事实丢失 ——
 * 审批通道的全部治理价值就在于此。审批者必须<b>另行记录</b>。
 *
 * <p><b>选「独立字段」而非「独立审计行」的理由</b>：独立字段让「一次执行 + 一次批准」
 * 在<b>同一行</b>里可查（不必跨行做关联），且「审批人审计独立性」这条要求
 * 本来就是「同一次执行」上的两个主体 —— 拆成两行反而要靠关联查询才能还原，
 * 而审计行本身还可能被单独归档（保留期不同）。因此本实现采用<b>独立字段</b>。
 *
 * <p><b>审计不可经业务接口修改</b>（openspec「Action 审计留痕」）：
 * 本模板<b>只产出写入路径</b>，不产出任何修改或删除审计记录的接口 ——
 * 生成物里根本没有能改审计的代码路径。
 */
public final class AuditTemplate {

  private AuditTemplate() {}

  /** 审计实体类名。 */
  public static final String ENTITY = "ActionAuditEntity";

  /** 审计仓储接口名。 */
  public static final String REPOSITORY = "ActionAuditRepository";

  /** 审计服务类名。 */
  public static final String SERVICE = "AuditService";

  // ------------------------------------------------------------------
  // 实体
  // ------------------------------------------------------------------

  /** 渲染审计实体源码（不含溯源首行）。 */
  public static String renderEntity() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("jakarta.persistence.Column");
    imports.add("jakarta.persistence.Entity");
    imports.add("jakarta.persistence.Id");
    imports.add("jakarta.persistence.Table");
    imports.add("java.time.Instant");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 动作审计记录（{@code ").append(ActionGovernanceSchema.ACTION_AUDIT_TABLE)
        .append("} 表）。\n");
    body.append(" *\n");
    body.append(" * <p>字段：{@code id}、{@code action_id}、{@code target_object_type}、{@code target_key}、\n");
    body.append(" * {@code operator}（实际执行者）、{@code approved_by}（批准者，可空）、\n");
    body.append(" * {@code executed_at}、{@code log_fields_json}、{@code before_json}、{@code after_json}。\n");
    body.append(" *\n");
    body.append(" * <p><b>{@code operator} 与 {@code approved_by} 是两个独立的列</b> ——\n");
    body.append(" * 执行者与批准者不同时可区分，批准者不会覆盖执行者。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Entity\n");
    body.append("@Table(name = \"").append(ActionGovernanceSchema.ACTION_AUDIT_TABLE)
        .append("\")\n");
    body.append("public class ").append(ENTITY).append(" {\n\n");

    body.append("  /** 物理主键（ULID）。 */\n");
    body.append("  @Id\n");
    body.append("  private String id;\n\n");
    body.append("  /** 动作 id。 */\n");
    body.append("  @Column(name = \"action_id\", nullable = false)\n");
    body.append("  private String actionId;\n\n");
    body.append("  /** 目标对象类型。 */\n");
    body.append("  @Column(name = \"target_object_type\")\n");
    body.append("  private String targetObjectType;\n\n");
    body.append("  /** 目标定位键。 */\n");
    body.append("  @Column(name = \"target_key\")\n");
    body.append("  private String targetKey;\n\n");
    body.append("  /** 实际执行者。 */\n");
    body.append("  @Column(name = \"operator\")\n");
    body.append("  private String operator;\n\n");
    body.append("  /** 批准者 —— 与执行者相互独立，不覆盖执行者。 */\n");
    body.append("  @Column(name = \"approved_by\")\n");
    body.append("  private String approvedBy;\n\n");
    body.append("  /** 执行时刻。 */\n");
    body.append("  @Column(name = \"executed_at\")\n");
    body.append("  private Instant executedAt;\n\n");
    body.append("  /** audit.logFields 的取值（JSON）。 */\n");
    body.append("  @Column(name = \"log_fields_json\")\n");
    body.append("  private String logFieldsJson;\n\n");
    body.append("  /** 被记录字段的执行前值（JSON）。 */\n");
    body.append("  @Column(name = \"before_json\")\n");
    body.append("  private String beforeJson;\n\n");
    body.append("  /** 被记录字段的执行后值（JSON）。 */\n");
    body.append("  @Column(name = \"after_json\")\n");
    body.append("  private String afterJson;\n\n");

    body.append("  public ").append(ENTITY).append("() {}\n\n");
    ActionRecordSupport.appendAccessors(body, "id", "String");
    ActionRecordSupport.appendAccessors(body, "actionId", "String");
    ActionRecordSupport.appendAccessors(body, "targetObjectType", "String");
    ActionRecordSupport.appendAccessors(body, "targetKey", "String");
    ActionRecordSupport.appendAccessors(body, "operator", "String");
    ActionRecordSupport.appendAccessors(body, "approvedBy", "String");
    ActionRecordSupport.appendAccessors(body, "executedAt", "Instant");
    ActionRecordSupport.appendAccessors(body, "logFieldsJson", "String");
    ActionRecordSupport.appendAccessors(body, "beforeJson", "String");
    ActionRecordSupport.appendAccessors(body, "afterJson", "String");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 仓储
  // ------------------------------------------------------------------

  /** 渲染审计仓储源码（不含溯源首行）。 */
  public static String renderRepository() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("java.util.List");
    imports.add("org.springframework.data.jpa.repository.JpaRepository");
    imports.add("org.springframework.data.jpa.repository.JpaSpecificationExecutor");
    imports.add("org.springframework.stereotype.Repository");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 动作审计记录的数据访问接口。\n");
    body.append(" *\n");
    body.append(" * <p><b>只暴露读与写</b> —— 没有任何修改或删除审计记录的方法，\n");
    body.append(" * 审计因此不可经业务接口修改（openspec「Action 审计留痕」）。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Repository\n");
    body.append("public interface ")
        .append(REPOSITORY)
        .append(" extends JpaRepository<")
        .append(ENTITY)
        .append(", String>, JpaSpecificationExecutor<")
        .append(ENTITY)
        .append("> {\n\n");
    body.append("  /** 按动作 id 查询审计记录（按执行时刻升序）。 */\n");
    body.append("  List<").append(ENTITY)
        .append("> findByActionIdOrderByExecutedAtAsc(String actionId);\n\n");
    body.append("  /** 按目标对象类型与定位键查询审计记录。 */\n");
    body.append("  List<").append(ENTITY)
        .append("> findByTargetObjectTypeAndTargetKey(\n");
    body.append("      String targetObjectType, String targetKey);\n");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 服务
  // ------------------------------------------------------------------

  /** 渲染审计服务源码（不含溯源首行）。 */
  public static String renderService() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add(SpringGenerator.BASE_PACKAGE + ".support.UlidGenerator");
    imports.add("java.time.Instant");
    imports.add("java.util.ArrayList");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.springframework.data.domain.Page");
    imports.add("org.springframework.data.domain.Pageable");
    imports.add("org.springframework.data.jpa.domain.Specification");
    imports.add("org.springframework.stereotype.Component");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 动作审计服务。\n");
    body.append(" *\n");
    body.append(" * <p><b>只写不改</b>：本类只有写入方法，没有任何修改或删除审计记录的方法 ——\n");
    body.append(" * 审计因此不可经业务接口修改。\n");
    body.append(" *\n");
    body.append(" * <p><b>执行者与批准者分列两个字段</b>：{@code operator} 记实际执行者，\n");
    body.append(" * {@code approved_by} 记批准者。二者不同时可区分，批准者不覆盖执行者。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(SERVICE).append(" {\n\n");

    body.append("  private final ").append(REPOSITORY).append(" repository;\n\n");
    body.append("  public ").append(SERVICE).append("(").append(REPOSITORY).append(" repository) {\n");
    body.append("    this.repository = repository;\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 写入一条审计记录。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @param targetObjectType 目标对象类型\n");
    body.append("   * @param targetKey 目标定位键\n");
    body.append("   * @param operator <b>实际执行者</b>\n");
    body.append("   * @param approvedBy <b>批准者</b>；非审批通道触发的执行可为空\n");
    body.append("   * @param logFields audit.logFields 声明的<b>字段名清单</b>\n");
    body.append("   * @param before 被记录字段的执行前值\n");
    body.append("   * @param after 被记录字段的执行后值\n");
    body.append("   * @return 写入的审计记录\n");
    body.append("   */\n");
    body.append("  public ").append(ENTITY).append(" record(\n");
    body.append("      String actionId,\n");
    body.append("      String targetObjectType,\n");
    body.append("      String targetKey,\n");
    body.append("      String operator,\n");
    body.append("      String approvedBy,\n");
    body.append("      List<String> logFields,\n");
    body.append("      Map<String, Object> before,\n");
    body.append("      Map<String, Object> after) {\n");
    body.append("    ").append(ENTITY).append(" record = new ").append(ENTITY).append("();\n");
    body.append("    record.setId(UlidGenerator.newUlid());\n");
    body.append("    record.setActionId(actionId);\n");
    body.append("    record.setTargetObjectType(targetObjectType);\n");
    body.append("    record.setTargetKey(targetKey);\n");
    body.append("    record.setOperator(operator);\n");
    body.append("    // 批准者另行落位 —— 绝不覆盖执行者。\n");
    body.append("    record.setApprovedBy(approvedBy);\n");
    body.append("    record.setExecutedAt(Instant.now());\n");
    body.append("    record.setLogFieldsJson(\n");
    body.append("        ActionJsonCodec.writeCanonical(logFieldValues(logFields, before, after)));\n");
    body.append("    record.setBeforeJson(ActionJsonCodec.writeCanonical(before));\n");
    body.append("    record.setAfterJson(ActionJsonCodec.writeCanonical(after));\n");
    body.append("    return repository.save(record);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 把审计字段与其前后值组装成一份映射。\n");
    body.append("   *\n");
    body.append("   * <p>形如 {@code {字段名: {before: 旧值, after: 新值}}} ——\n");
    body.append("   * 一眼能看出每个被记录字段改了什么。\n");
    body.append("   */\n");
    body.append("  private Map<String, Object> logFieldValues(\n");
    body.append("      List<String> logFields, Map<String, Object> before, Map<String, Object> after) {\n");
    body.append("    Map<String, Object> values = new java.util.LinkedHashMap<>();\n");
    body.append("    for (String field : logFields) {\n");
    body.append("      Map<String, Object> pair = new java.util.LinkedHashMap<>();\n");
    body.append("      pair.put(\"before\", before == null ? null : before.get(field));\n");
    body.append("      pair.put(\"after\", after == null ? null : after.get(field));\n");
    body.append("      values.put(field, pair);\n");
    body.append("    }\n");
    body.append("    return values;\n");
    body.append("  }\n\n");

    body.append("  /** 按动作 id 查询审计记录。 */\n");
    body.append("  public List<").append(ENTITY).append("> findByActionId(String actionId) {\n");
    body.append("    return repository.findByActionIdOrderByExecutedAtAsc(actionId);\n");
    body.append("  }\n\n");

    body.append("  /** 按目标对象查询审计记录。 */\n");
    body.append("  public List<").append(ENTITY)
        .append("> findByTarget(String targetObjectType, String targetKey) {\n");
    body.append("    return repository.findByTargetObjectTypeAndTargetKey(targetObjectType, targetKey);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 按维度组合查询审计记录（治理查询接口）。\n");
    body.append("   *\n");
    body.append("   * <p>三个维度都是<b>可选</b>：传 {@code null} 表示该维度不限。\n");
    body.append("   * 用 Specification 动态拼条件，避免为每个维度组合各写一个派生查询方法。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id（可为 null）\n");
    body.append("   * @param targetObjectType 目标对象类型（可为 null）\n");
    body.append("   * @param targetKey 目标定位键（可为 null）\n");
    body.append("   * @param pageable 分页参数\n");
    body.append("   * @return 匹配的分页结果\n");
    body.append("   */\n");
    body.append("  public Page<").append(ENTITY).append("> search(\n");
    body.append("      String actionId, String targetObjectType, String targetKey, Pageable pageable) {\n");
    body.append("    List<Specification<").append(ENTITY).append(">> specs = new ArrayList<>();\n");
    body.append("    if (actionId != null && !actionId.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"actionId\"), actionId));\n");
    body.append("    }\n");
    body.append("    if (targetObjectType != null && !targetObjectType.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"targetObjectType\"), targetObjectType));\n");
    body.append("    }\n");
    body.append("    if (targetKey != null && !targetKey.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"targetKey\"), targetKey));\n");
    body.append("    }\n");
    body.append("    return repository.findAll(Specification.allOf(specs), pageable);\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  /** 渲染审计服务源码（不含溯源首行）。 */
  public static String render() {
    return renderService();
  }
}
