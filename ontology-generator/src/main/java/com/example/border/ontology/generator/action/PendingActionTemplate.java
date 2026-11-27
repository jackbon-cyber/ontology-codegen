package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;

/**
 * 待办模板。
 *
 * <p>产出三个类：
 *
 * <ul>
 *   <li>{@code PendingActionEntity} —— {@code pending_action} 表的 JPA 实体
 *       （字段：{@code id}、{@code source_action}、{@code target_object_type}、{@code target_key}、
 *       {@code action_id}、{@code params_json}、{@code status}、{@code created_at}）
 *   <li>{@code PendingActionRepository} —— 数据访问接口
 *   <li>{@code PendingActionService} —— 待办的写入与查询
 * </ul>
 *
 * <p><b>待办与审批单相互独立</b>（openspec §7.7）：待办是「后续待执行的 Action」，
 * 审批单是「需人工批准的 Action」—— 两套不同的机制，落在<b>两张不同的表</b>上。
 * 命中一个同时声明两者的分支时，两者<b>都生成</b>，数量各自正确，互不影响。
 *
 * <p>因此本模板<b>不引用</b>审批单的任何概念：表名、状态取值、字段都自成一体。
 * 把 {@code requiredApproval} 合并进 {@code pending_action} 会让「待办」与「审批」
 * 两种语义混在一张表里，查询时无法区分「这条要执行」与「这条要审批」。
 */
public final class PendingActionTemplate {

  private PendingActionTemplate() {}

  /** 待办实体类名。 */
  public static final String ENTITY = "PendingActionEntity";

  /** 待办仓储接口名。 */
  public static final String REPOSITORY = "PendingActionRepository";

  /** 待办服务类名。 */
  public static final String SERVICE = "PendingActionService";

  // ------------------------------------------------------------------
  // 实体
  // ------------------------------------------------------------------

  /** 渲染待办实体源码（不含溯源首行）。 */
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
    body.append(" * 后续待办（{@code ").append(ActionGovernanceSchema.PENDING_ACTION_TABLE)
        .append("} 表）。\n");
    body.append(" *\n");
    body.append(" * <p>字段：{@code id}、{@code source_action}（来源动作）、{@code target_object_type}、\n");
    body.append(" * {@code target_key}、{@code action_id}（待执行的动作）、{@code params_json}、\n");
    body.append(" * {@code status}（PENDING / DONE）、{@code created_at}。\n");
    body.append(" *\n");
    body.append(" * <p><b>待办不是审批单</b> —— 审批单在 {@code ")
        .append(ActionGovernanceSchema.APPROVAL_REQUEST_TABLE).append("} 表上，\n");
    body.append(" * 两套机制相互独立（openspec「待办与审批单相互独立」）。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Entity\n");
    body.append("@Table(name = \"").append(ActionGovernanceSchema.PENDING_ACTION_TABLE)
        .append("\")\n");
    body.append("public class ").append(ENTITY).append(" {\n\n");

    body.append("  /** 物理主键（ULID）。 */\n");
    body.append("  @Id\n");
    body.append("  private String id;\n\n");
    body.append("  /** 来源动作。 */\n");
    body.append("  @Column(name = \"source_action\", nullable = false)\n");
    body.append("  private String sourceAction;\n\n");
    body.append("  /** 目标对象类型。 */\n");
    body.append("  @Column(name = \"target_object_type\")\n");
    body.append("  private String targetObjectType;\n\n");
    body.append("  /** 目标定位键。 */\n");
    body.append("  @Column(name = \"target_key\")\n");
    body.append("  private String targetKey;\n\n");
    body.append("  /** 待执行的动作 id。 */\n");
    body.append("  @Column(name = \"action_id\", nullable = false)\n");
    body.append("  private String actionId;\n\n");
    body.append("  /** 待执行动作的参数（JSON）。 */\n");
    body.append("  @Column(name = \"params_json\")\n");
    body.append("  private String paramsJson;\n\n");
    body.append("  /** 状态：PENDING / DONE。 */\n");
    body.append("  @Column(name = \"status\", nullable = false)\n");
    body.append("  private String status;\n\n");
    body.append("  /** 创建时刻。 */\n");
    body.append("  @Column(name = \"created_at\")\n");
    body.append("  private Instant createdAt;\n\n");

    body.append("  public ").append(ENTITY).append("() {}\n\n");
    ActionRecordSupport.appendAccessors(body, "id", "String");
    ActionRecordSupport.appendAccessors(body, "sourceAction", "String");
    ActionRecordSupport.appendAccessors(body, "targetObjectType", "String");
    ActionRecordSupport.appendAccessors(body, "targetKey", "String");
    ActionRecordSupport.appendAccessors(body, "actionId", "String");
    ActionRecordSupport.appendAccessors(body, "paramsJson", "String");
    ActionRecordSupport.appendAccessors(body, "status", "String");
    ActionRecordSupport.appendAccessors(body, "createdAt", "Instant");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 仓储
  // ------------------------------------------------------------------

  /** 渲染待办仓储源码（不含溯源首行）。 */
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
    body.append(" * 待办记录的数据访问接口。\n");
    body.append(" *\n");
    body.append(" * <p>查询按状态与来源动作分维度 —— 待办工作台需要「给我看的」与「这个动作产生的」两类视图。\n");
    body.append(" *\n");
    body.append(" * <p><b>额外实现 {@code JpaSpecificationExecutor}</b>：工作台要支持<b>多维度组合筛选</b>\n");
    body.append(" * （状态 × 来源动作 × 动作 id）。派生查询方法要为每个组合各写一个方法，\n");
    body.append(" * 组合一多就爆炸；用 Specification 则按传入的维度动态拼条件。\n");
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
    body.append("  /** 按状态查询待办。 */\n");
    body.append("  List<").append(ENTITY)
        .append("> findByStatusOrderByCreatedAtAsc(String status);\n\n");
    body.append("  /** 按来源动作查询待办。 */\n");
    body.append("  List<").append(ENTITY)
        .append("> findBySourceActionOrderByCreatedAtAsc(String sourceAction);\n");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 服务
  // ------------------------------------------------------------------

  /** 渲染待办服务源码（不含溯源首行）。 */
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
    imports.add("org.springframework.data.domain.PageRequest");
    imports.add("org.springframework.data.domain.Pageable");
    imports.add("org.springframework.data.domain.Sort");
    imports.add("org.springframework.data.jpa.domain.Specification");
    imports.add("org.springframework.stereotype.Component");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 待办服务 —— 待办的写入与查询。\n");
    body.append(" *\n");
    body.append(" * <p>待办是「后续待执行的 Action」，<b>不在自动执行路径上</b>：\n");
    body.append(" * 写入待办只是<b>登记</b>，待执行的动作要由工作台另行触发。\n");
    body.append(" *\n");
    body.append(" * <p>本类<b>只与 {@code ").append(ActionGovernanceSchema.PENDING_ACTION_TABLE)
        .append("} 表打交道</b> —— 审批单在\n");
    body.append(" * {@code ").append(ActionGovernanceSchema.APPROVAL_REQUEST_TABLE)
        .append("} 表上，两套机制相互独立。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(SERVICE).append(" {\n\n");

    body.append("  /** 待办状态：待执行。 */\n");
    body.append("  public static final String STATUS_PENDING = \"PENDING\";\n\n");
    body.append("  /** 待办状态：已完成。 */\n");
    body.append("  public static final String STATUS_DONE = \"DONE\";\n\n");

    body.append("  private final ").append(REPOSITORY).append(" repository;\n\n");
    body.append("  public ").append(SERVICE).append("(").append(REPOSITORY).append(" repository) {\n");
    body.append("    this.repository = repository;\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 写入一条待办。\n");
    body.append("   *\n");
    body.append("   * <p>每条待办声明生成<b>一条</b>记录 —— 数量与声明一一对应。\n");
    body.append("   * 与审批单的写入<b>互不影响</b>：本方法不写审批单表。\n");
    body.append("   *\n");
    body.append("   * @param sourceAction 来源动作 id\n");
    body.append("   * @param targetObjectType 目标对象类型\n");
    body.append("   * @param targetKey 目标定位键\n");
    body.append("   * @param actionId 待执行的动作 id\n");
    body.append("   * @param params 待执行动作的参数\n");
    body.append("   * @return 写入的待办记录\n");
    body.append("   */\n");
    body.append("  public ").append(ENTITY).append(" create(\n");
    body.append("      String sourceAction,\n");
    body.append("      String targetObjectType,\n");
    body.append("      String targetKey,\n");
    body.append("      String actionId,\n");
    body.append("      Map<String, Object> params) {\n");
    body.append("    ").append(ENTITY).append(" record = new ").append(ENTITY).append("();\n");
    body.append("    record.setId(UlidGenerator.newUlid());\n");
    body.append("    record.setSourceAction(sourceAction);\n");
    body.append("    record.setTargetObjectType(targetObjectType);\n");
    body.append("    record.setTargetKey(targetKey);\n");
    body.append("    record.setActionId(actionId);\n");
    body.append("    record.setParamsJson(ActionJsonCodec.writeCanonical(params));\n");
    body.append("    record.setStatus(STATUS_PENDING);\n");
    body.append("    record.setCreatedAt(Instant.now());\n");
    body.append("    return repository.save(record);\n");
    body.append("  }\n\n");

    body.append("  /** 查询全部待执行中的待办。 */\n");
    body.append("  public List<").append(ENTITY).append("> findPending() {\n");
    body.append("    return repository.findByStatusOrderByCreatedAtAsc(STATUS_PENDING);\n");
    body.append("  }\n\n");

    body.append("  /** 查询某个来源动作产生的待办。 */\n");
    body.append("  public List<").append(ENTITY).append("> findBySourceAction(String sourceAction) {\n");
    body.append("    return repository.findBySourceActionOrderByCreatedAtAsc(sourceAction);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 按维度组合查询待办（工作台列表）。\n");
    body.append("   *\n");
    body.append("   * <p>三个维度都是<b>可选</b>：传 {@code null} 表示该维度不限。\n");
    body.append("   * 全部为 {@code null} 时退化为「按创建时间正序列出全部」。\n");
    body.append("   *\n");
    body.append("   * <p>用 Specification 动态拼条件 —— 派生查询方法要为每个维度组合各写一个，\n");
    body.append("   * 组合一多就爆炸。\n");
    body.append("   *\n");
    body.append("   * @param status 状态（可为 null）\n");
    body.append("   * @param sourceAction 来源动作（可为 null）\n");
    body.append("   * @param actionId 待执行动作 id（可为 null）\n");
    body.append("   * @param pageable 分页参数\n");
    body.append("   * @return 匹配的分页结果\n");
    body.append("   */\n");
    body.append("  public Page<").append(ENTITY).append("> search(\n");
    body.append("      String status, String sourceAction, String actionId, Pageable pageable) {\n");
    body.append("    List<Specification<").append(ENTITY).append(">> specs = new ArrayList<>();\n");
    body.append("    if (status != null && !status.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"status\"), status));\n");
    body.append("    }\n");
    body.append("    if (sourceAction != null && !sourceAction.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"sourceAction\"), sourceAction));\n");
    body.append("    }\n");
    body.append("    if (actionId != null && !actionId.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"actionId\"), actionId));\n");
    body.append("    }\n");
    body.append("    return repository.findAll(Specification.allOf(specs), pageable);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 按 id 取一条待办，取不到返回 {@code null}。\n");
    body.append("   *\n");
    body.append("   * @param id 待办 id\n");
    body.append("   * @return 待办记录，不存在时为 {@code null}\n");
    body.append("   */\n");
    body.append("  public ").append(ENTITY).append(" require(String id) {\n");
    body.append("    return repository.findById(id).orElse(null);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 标记待办为已完成。\n");
    body.append("   *\n");
    body.append("   * <p>待办被工作台显式执行之后才置为 {@code DONE} ——\n");
    body.append("   * 待办本身不执行任何动作，状态变更只反映「人已经做过了」。\n");
    body.append("   */\n");
    body.append("  public ").append(ENTITY).append(" complete(String id) {\n");
    body.append("    ").append(ENTITY).append(" record = repository.findById(id).orElse(null);\n");
    body.append("    if (record == null) {\n");
    body.append("      return null;\n");
    body.append("    }\n");
    body.append("    record.setStatus(STATUS_DONE);\n");
    body.append("    return repository.save(record);\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  /** 渲染待办服务源码（不含溯源首行）。 */
  public static String render() {
    return renderService();
  }
}
