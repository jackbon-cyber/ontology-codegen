package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import com.example.border.ontology.model.RoleDef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审批模板 —— 审批单、提案与提案—审批通道。
 *
 * <p>产出七类：
 *
 * <ul>
 *   <li>{@code ApprovalRequestEntity} / {@code ApprovalRequestRepository} ——
 *       审批单表（{@code approval_request}）；
 *   <li>{@code ApprovalService} —— 分支声明的审批单写入与查询；
 *   <li>{@code ActionProposalEntity} / {@code ActionProposalRepository} ——
 *       提案表（{@code action_proposal}）；
 *   <li>{@code ActionProposalService} —— 提案的落库、审批决策与审批权校验；
 *   <li>{@code ActionProposalController} —— 提案与审批的三个 HTTP 端点。
 * </ul>
 *
 * <p><b>审批单与提案不是同一张表</b>：审批单是「分支声明的、需人工批准的 Action」，
 * 由分支的 {@code requiredApproval} 驱动；提案是「R3 动作的、待人工批准的提案」，
 * 由提案端点驱动。两种语义不同，因此分表存放。
 *
 * <p><b>审批与待办是两张表</b>（openspec §7.7）：审批单落在 {@code approval_request}，
 * 待办落在 {@code pending_action}，两者不合并。
 *
 * <p><b>「复用全部契约步骤」的落地方式</b>（openspec §7.5）：提案通道持有的是
 * {@code ApprovedActionExecutor}（见 {@link ApprovedActionExecutorTemplate}）——
 * 各动作的执行入口都实现它。批准后调用的是同一个执行入口的审批变体，
 * 走的仍是同一套契约步骤（参数 → 目标 → 规则 → 权限 → 幂等 → 事务 → 事件），
 * 而不是另写一条执行路径。
 */
public final class ApprovalTemplate {

  private ApprovalTemplate() {}

  /** 审批单表的表名。 */
  public static final String TABLE = ActionGovernanceSchema.APPROVAL_REQUEST_TABLE;

  /** 提案表的表名。 */
  public static final String PROPOSAL_TABLE = ActionGovernanceSchema.ACTION_PROPOSAL_TABLE;

  /** 审批单实体类名。 */
  public static final String ENTITY = "ApprovalRequestEntity";

  /** 审批单仓储接口名。 */
  public static final String REPOSITORY = "ApprovalRequestRepository";

  /** 审批服务类名。 */
  public static final String SERVICE = "ApprovalService";

  /** 提案实体类名。 */
  public static final String PROPOSAL_ENTITY = "ActionProposalEntity";

  /** 提案仓储接口名。 */
  public static final String PROPOSAL_REPOSITORY = "ActionProposalRepository";

  /** 提案服务类名。 */
  public static final String PROPOSAL_SERVICE = "ActionProposalService";

  /** 审批痕迹的类名。 */
  public static final String APPROVAL_TRACE = "ActionApprovalTrace";

  /** 审批状态：待审批。 */
  public static final String STATUS_PENDING = "PENDING";

  /** 审批状态：已批准。 */
  public static final String STATUS_APPROVED = "APPROVED";

  /** 审批状态：已拒绝。 */
  public static final String STATUS_REJECTED = "REJECTED";

  /** 审批权限的前缀。 */
  public static final String APPROVE_PERMISSION_PREFIX = "approve:";

  /** 角色标识请求头。 */
  public static final String ROLE_HEADER = "X-Role";

  /** 幂等键请求头。 */
  public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

  // ------------------------------------------------------------------
  // 审批单
  // ------------------------------------------------------------------

  /** 渲染审批单实体源码（不含溯源首行）。 */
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
    body.append(" * 审批单（{@code ").append(TABLE).append("} 表）。\n");
    body.append(" *\n");
    body.append(" * <p>一条审批单表示「某个 Action 需要人工批准后才能执行」。\n");
    body.append(" * 它与待办（{@code ").append(ActionGovernanceSchema.PENDING_ACTION_TABLE)
        .append("}）是<b>两张表、两套机制</b> ——\n");
    body.append(" * 审批单有发起人与批准人，待办没有。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Entity\n");
    body.append("@Table(name = \"").append(TABLE).append("\")\n");
    body.append("public class ").append(ENTITY).append(" {\n\n");

    body.append("  /** 物理主键（ULID）。 */\n");
    body.append("  @Id\n");
    body.append("  private String id;\n\n");
    body.append("  /** 待批准的动作 id。 */\n");
    body.append("  @Column(name = \"action_id\", nullable = false)\n");
    body.append("  private String actionId;\n\n");
    body.append("  /** 该动作的参数（JSON）。 */\n");
    body.append("  @Column(name = \"params_json\")\n");
    body.append("  private String paramsJson;\n\n");
    body.append("  /** 发起人。 */\n");
    body.append("  @Column(name = \"requested_by\")\n");
    body.append("  private String requestedBy;\n\n");
    body.append("  /** 批准人；待审批时为空。 */\n");
    body.append("  @Column(name = \"approved_by\")\n");
    body.append("  private String approvedBy;\n\n");
    body.append("  /** 状态：PENDING / APPROVED / REJECTED。 */\n");
    body.append("  @Column(name = \"status\", nullable = false)\n");
    body.append("  private String status;\n\n");
    body.append("  /** 申请时刻。 */\n");
    body.append("  @Column(name = \"requested_at\")\n");
    body.append("  private Instant requestedAt;\n\n");
    body.append("  /** 决策时刻；待审批时为空。 */\n");
    body.append("  @Column(name = \"decided_at\")\n");
    body.append("  private Instant decidedAt;\n\n");

    body.append("  public ").append(ENTITY).append("() {}\n\n");
    ActionRecordSupport.appendAccessors(body, "id", "String");
    ActionRecordSupport.appendAccessors(body, "actionId", "String");
    ActionRecordSupport.appendAccessors(body, "paramsJson", "String");
    ActionRecordSupport.appendAccessors(body, "requestedBy", "String");
    ActionRecordSupport.appendAccessors(body, "approvedBy", "String");
    ActionRecordSupport.appendAccessors(body, "status", "String");
    ActionRecordSupport.appendAccessors(body, "requestedAt", "Instant");
    ActionRecordSupport.appendAccessors(body, "decidedAt", "Instant");
    body.append("}\n");
    return body.toString();
  }

  /** 渲染审批单仓储源码（不含溯源首行）。 */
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

    body.append("/** 审批单的数据访问接口。 */\n");
    body.append("@Repository\n");
    body.append("public interface ")
        .append(REPOSITORY)
        .append(" extends JpaRepository<")
        .append(ENTITY)
        .append(", String>, JpaSpecificationExecutor<")
        .append(ENTITY)
        .append("> {\n\n");
    body.append("  /** 按状态列出审批单（按申请时间升序）。 */\n");
    body.append("  List<").append(ENTITY)
        .append("> findByStatusOrderByRequestedAtAsc(String status);\n\n");
    body.append("  /** 按动作 id 列出审批单（按申请时间升序）。 */\n");
    body.append("  List<").append(ENTITY)
        .append("> findByActionIdOrderByRequestedAtAsc(String actionId);\n");
    body.append("}\n");
    return body.toString();
  }

  /** 渲染审批服务源码（不含溯源首行）。 */
  public static String renderService() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionContext");
    imports.add("com.example.border.ontology.action.ActionRequest");
    imports.add("com.example.border.ontology.action.value.ValueResolver");
    imports.add("com.example.border.ontology.model.ValueExpr");
    imports.add(SpringGenerator.BASE_PACKAGE + ".support.UlidGenerator");
    imports.add("java.time.Instant");
    imports.add("java.util.ArrayList");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.springframework.data.domain.Page");
    imports.add("org.springframework.data.domain.Pageable");
    imports.add("org.springframework.data.jpa.domain.Specification");
    imports.add("org.springframework.stereotype.Component");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 审批服务 —— 审批单的写入与查询。\n");
    body.append(" *\n");
    body.append(" * <p>本服务只管<b>审批单</b>（{@code ").append(TABLE).append("} 表）。\n");
    body.append(" * 「后续待办」由 {@code PendingActionService} 负责 —— 二者是两套独立机制，\n");
    body.append(" * 落在两张不同的表上，互不影响。\n");
    body.append(" *\n");
    body.append(" * <p>本服务<b>不</b>执行任何动作 —— 审批单只是「需人工批准」的登记，\n");
    body.append(" * 真正的执行由提案通道走动作自身的执行入口完成。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(SERVICE).append(" {\n\n");

    body.append("  /** 审批状态：待审批。 */\n");
    body.append("  public static final String STATUS_PENDING = \"").append(STATUS_PENDING)
        .append("\";\n\n");
    body.append("  /** 审批状态：已批准。 */\n");
    body.append("  public static final String STATUS_APPROVED = \"").append(STATUS_APPROVED)
        .append("\";\n\n");
    body.append("  /** 审批状态：已拒绝。 */\n");
    body.append("  public static final String STATUS_REJECTED = \"").append(STATUS_REJECTED)
        .append("\";\n\n");

    body.append("  private final ").append(REPOSITORY).append(" repository;\n\n");
    body.append("  private final ValueResolver valueResolver;\n\n");
    body.append("  public ").append(SERVICE).append("(").append(REPOSITORY)
        .append(" repository) {\n");
    body.append("    this.repository = repository;\n");
    body.append("    this.valueResolver = ValueResolver.of(ActionFunctionInvokers.of());\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 按分支声明写入审批单。\n");
    body.append("   *\n");
    body.append("   * <p>每条审批声明生成<b>一条</b>记录 —— 数量与声明一一对应。\n");
    body.append("   * 与待办的写入<b>互不影响</b>：本方法不写待办表，待办服务也不写审批单表。\n");
    body.append("   *\n");
    body.append("   * @param specs 分支声明的审批单清单\n");
    body.append("   * @param request 执行请求\n");
    body.append("   * @param context 执行上下文\n");
    body.append("   * @return 生成的审批单标识（与写入条数一致）\n");
    body.append("   */\n");
    body.append("  public List<String> writeRequiredApprovals(\n");
    body.append("      List<").append(OutcomeSpecTemplate.FOLLOW_UP_SPEC)
        .append("> specs,\n");
    body.append("      ActionRequest request,\n");
    body.append("      ActionContext context) {\n");
    body.append("    List<String> written = new ArrayList<>();\n");
    body.append("    for (").append(OutcomeSpecTemplate.FOLLOW_UP_SPEC).append(" spec : specs) {\n");
    body.append("      written.add(\n");
    body.append("          create(spec.action(), resolveParams(spec.params(), context, request.params()),\n");
    body.append("              context.userId()).getId());\n");
    body.append("    }\n");
    body.append("    return written;\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 写入一条审批单。\n");
    body.append("   *\n");
    body.append("   * @param actionId 待批准的动作 id\n");
    body.append("   * @param params 该动作的参数\n");
    body.append("   * @param requestedBy 发起人\n");
    body.append("   * @return 写入的审批单\n");
    body.append("   */\n");
    body.append("  public ").append(ENTITY).append(" create(\n");
    body.append("      String actionId, Map<String, Object> params, String requestedBy) {\n");
    body.append("    ").append(ENTITY).append(" entity = new ").append(ENTITY).append("();\n");
    body.append("    entity.setId(UlidGenerator.newUlid());\n");
    body.append("    entity.setActionId(actionId);\n");
    body.append("    entity.setParamsJson(ActionJsonCodec.writeCanonical(params));\n");
    body.append("    entity.setRequestedBy(requestedBy);\n");
    body.append("    entity.setApprovedBy(null);\n");
    body.append("    entity.setStatus(STATUS_PENDING);\n");
    body.append("    entity.setRequestedAt(Instant.now());\n");
    body.append("    entity.setDecidedAt(null);\n");
    body.append("    return repository.save(entity);\n");
    body.append("  }\n\n");

    body.append("  /** 列出全部待审批的审批单。 */\n");
    body.append("  public List<").append(ENTITY).append("> findPending() {\n");
    body.append("    return repository.findByStatusOrderByRequestedAtAsc(STATUS_PENDING);\n");
    body.append("  }\n\n");

    body.append("  /** 列出某个动作的审批单。 */\n");
    body.append("  public List<").append(ENTITY).append("> findByActionId(String actionId) {\n");
    body.append("    return repository.findByActionIdOrderByRequestedAtAsc(actionId);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 按维度组合查询审批单（治理查询接口）。\n");
    body.append("   *\n");
    body.append("   * <p>两个维度都是<b>可选</b>：传 {@code null} 表示该维度不限。\n");
    body.append("   * 用 Specification 动态拼条件，避免为每个维度组合各写一个派生查询方法。\n");
    body.append("   *\n");
    body.append("   * @param status 状态（可为 null）\n");
    body.append("   * @param actionId 动作 id（可为 null）\n");
    body.append("   * @param pageable 分页参数\n");
    body.append("   * @return 匹配的分页结果\n");
    body.append("   */\n");
    body.append("  public Page<").append(ENTITY).append("> search(\n");
    body.append("      String status, String actionId, Pageable pageable) {\n");
    body.append("    List<Specification<").append(ENTITY).append(">> specs = new ArrayList<>();\n");
    body.append("    if (status != null && !status.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"status\"), status));\n");
    body.append("    }\n");
    body.append("    if (actionId != null && !actionId.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"actionId\"), actionId));\n");
    body.append("    }\n");
    body.append("    return repository.findAll(Specification.allOf(specs), pageable);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 求出审批单参数的值。\n");
    body.append("   *\n");
    body.append("   * <p>求值上下文是副作用应用<b>之后</b>的目标快照。\n");
    body.append("   */\n");
    body.append("  private Map<String, Object> resolveParams(\n");
    body.append("      Map<String, ValueExpr> params, ActionContext context, Map<String, Object> requestParams) {\n");
    body.append("    Map<String, Object> resolved = new LinkedHashMap<>();\n");
    body.append("    for (Map.Entry<String, ValueExpr> entry : params.entrySet()) {\n");
    body.append("      resolved.put(\n");
    body.append("          entry.getKey(), valueResolver.resolve(entry.getValue(), context, requestParams));\n");
    body.append("    }\n");
    body.append("    return resolved;\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 提案
  // ------------------------------------------------------------------

  /** 渲染提案实体源码（不含溯源首行）。 */
  public static String renderProposalEntity() {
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
    body.append(" * 提案（{@code ").append(PROPOSAL_TABLE).append("} 表）。\n");
    body.append(" *\n");
    body.append(" * <p>提案是「请人工批准执行某个 R3 动作」的请求 —— 含发起人、参数与状态。\n");
    body.append(" * 提案<b>不是</b>执行：批准之后才由提案通道调用该动作的执行入口，\n");
    body.append(" * 走完全部契约步骤。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Entity\n");
    body.append("@Table(name = \"").append(PROPOSAL_TABLE).append("\")\n");
    body.append("public class ").append(PROPOSAL_ENTITY).append(" {\n\n");

    body.append("  /** 物理主键（ULID）。 */\n");
    body.append("  @Id\n");
    body.append("  private String id;\n\n");
    body.append("  /** 提案针对的动作 id。 */\n");
    body.append("  @Column(name = \"action_id\", nullable = false)\n");
    body.append("  private String actionId;\n\n");
    body.append("  /** 该动作的参数（JSON）。 */\n");
    body.append("  @Column(name = \"params_json\")\n");
    body.append("  private String paramsJson;\n\n");
    body.append("  /** 发起人。 */\n");
    body.append("  @Column(name = \"requested_by\")\n");
    body.append("  private String requestedBy;\n\n");
    body.append("  /** 批准人；待审批时为空。 */\n");
    body.append("  @Column(name = \"approved_by\")\n");
    body.append("  private String approvedBy;\n\n");
    body.append("  /** 状态：PENDING / APPROVED / REJECTED。 */\n");
    body.append("  @Column(name = \"status\", nullable = false)\n");
    body.append("  private String status;\n\n");
    body.append("  /** 申请时刻。 */\n");
    body.append("  @Column(name = \"requested_at\")\n");
    body.append("  private Instant requestedAt;\n\n");
    body.append("  /** 决策时刻；待审批时为空。 */\n");
    body.append("  @Column(name = \"decided_at\")\n");
    body.append("  private Instant decidedAt;\n\n");

    body.append("  public ").append(PROPOSAL_ENTITY).append("() {}\n\n");
    ActionRecordSupport.appendAccessors(body, "id", "String");
    ActionRecordSupport.appendAccessors(body, "actionId", "String");
    ActionRecordSupport.appendAccessors(body, "paramsJson", "String");
    ActionRecordSupport.appendAccessors(body, "requestedBy", "String");
    ActionRecordSupport.appendAccessors(body, "approvedBy", "String");
    ActionRecordSupport.appendAccessors(body, "status", "String");
    ActionRecordSupport.appendAccessors(body, "requestedAt", "Instant");
    ActionRecordSupport.appendAccessors(body, "decidedAt", "Instant");
    body.append("}\n");
    return body.toString();
  }

  /** 渲染提案仓储源码（不含溯源首行）。 */
  public static String renderProposalRepository() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("java.util.List");
    imports.add("org.springframework.data.jpa.repository.JpaRepository");
    imports.add("org.springframework.data.jpa.repository.JpaSpecificationExecutor");
    imports.add("org.springframework.stereotype.Repository");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/** 提案的数据访问接口。 */\n");
    body.append("@Repository\n");
    body.append("public interface ")
        .append(PROPOSAL_REPOSITORY)
        .append(" extends JpaRepository<")
        .append(PROPOSAL_ENTITY)
        .append(", String>, JpaSpecificationExecutor<")
        .append(PROPOSAL_ENTITY)
        .append("> {\n\n");
    body.append("  /** 按状态列出提案（按申请时间升序）。 */\n");
    body.append("  List<").append(PROPOSAL_ENTITY)
        .append("> findByStatusOrderByRequestedAtAsc(String status);\n\n");
    body.append("  /** 按动作 id 列出提案（按申请时间升序）。 */\n");
    body.append("  List<").append(PROPOSAL_ENTITY)
        .append("> findByActionIdOrderByRequestedAtAsc(String actionId);\n");
    body.append("}\n");
    return body.toString();
  }

  /** 渲染提案服务源码（不含溯源首行）。 */
  public static String renderProposalService() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.AuthorizationException");
    imports.add("com.example.border.ontology.action.NotFoundException");
    imports.add("com.example.border.ontology.action.ValidationException");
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
    body.append(" * 提案服务 —— 提案的落库、审批决策与审批权校验。\n");
    body.append(" *\n");
    body.append(" * <p><b>提案不是执行</b>：提案只落一条 {@code PENDING} 记录；\n");
    body.append(" * 批准之后由提案控制器调用该动作的执行入口，走完全部契约步骤。\n");
    body.append(" *\n");
    body.append(" * <p>本服务<b>不</b>持有任何执行器引用 —— 那样会绕开执行入口里的五道校验\n");
    body.append(" * 与 R3 闸门，形成第二条执行路径。两套逻辑必然漂移。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(PROPOSAL_SERVICE).append(" {\n\n");

    body.append("  /** 提案状态：待审批。 */\n");
    body.append("  public static final String STATUS_PENDING = \"").append(STATUS_PENDING)
        .append("\";\n\n");
    body.append("  /** 提案状态：已批准。 */\n");
    body.append("  public static final String STATUS_APPROVED = \"").append(STATUS_APPROVED)
        .append("\";\n\n");
    body.append("  /** 提案状态：已拒绝。 */\n");
    body.append("  public static final String STATUS_REJECTED = \"").append(STATUS_REJECTED)
        .append("\";\n\n");
    body.append("  /** 审批权限前缀。 */\n");
    body.append("  public static final String APPROVE_PERMISSION_PREFIX = \"")
        .append(APPROVE_PERMISSION_PREFIX).append("\";\n\n");

    body.append("  private final ").append(PROPOSAL_REPOSITORY).append(" repository;\n\n");
    body.append("  public ").append(PROPOSAL_SERVICE).append("(").append(PROPOSAL_REPOSITORY)
        .append(" repository) {\n");
    body.append("    this.repository = repository;\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 落一条提案。\n");
    body.append("   *\n");
    body.append("   * <p>提案含发起人、参数与状态 {@code PENDING} —— <b>不执行</b>。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @param params 动作入参\n");
    body.append("   * @param requester 发起人标识\n");
    body.append("   * @return 提案\n");
    body.append("   */\n");
    body.append("  public ").append(PROPOSAL_ENTITY).append(" propose(\n");
    body.append("      String actionId, Map<String, Object> params, String requester) {\n");
    body.append("    ").append(PROPOSAL_ENTITY).append(" entity = new ").append(PROPOSAL_ENTITY)
        .append("();\n");
    body.append("    entity.setId(UlidGenerator.newUlid());\n");
    body.append("    entity.setActionId(actionId);\n");
    body.append("    entity.setParamsJson(ActionJsonCodec.writeCanonical(params == null ? Map.of() : params));\n");
    body.append("    entity.setRequestedBy(requester);\n");
    body.append("    entity.setApprovedBy(null);\n");
    body.append("    entity.setStatus(STATUS_PENDING);\n");
    body.append("    entity.setRequestedAt(Instant.now());\n");
    body.append("    entity.setDecidedAt(null);\n");
    body.append("    return repository.save(entity);\n");
    body.append("  }\n\n");

    body.append("  /** 按 id 读取一条提案；不存在时抛 NOT_FOUND。 */\n");
    body.append("  public ").append(PROPOSAL_ENTITY).append(" require(String id) {\n");
    body.append("    return repository\n");
    body.append("        .findById(id)\n");
    body.append("        .orElseThrow(\n");
    body.append("            () -> new NotFoundException(\"提案不存在: \" + id + \"（错误码 NOT_FOUND）\"));\n");
    body.append("  }\n\n");

    body.append("  /** 列出全部待审批的提案。 */\n");
    body.append("  public List<").append(PROPOSAL_ENTITY).append("> findPending() {\n");
    body.append("    return repository.findByStatusOrderByRequestedAtAsc(STATUS_PENDING);\n");
    body.append("  }\n\n");

    body.append("  /** 列出某个动作的提案。 */\n");
    body.append("  public List<").append(PROPOSAL_ENTITY).append("> findByActionId(String actionId) {\n");
    body.append("    return repository.findByActionIdOrderByRequestedAtAsc(actionId);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 按维度组合查询提案（治理查询接口）。\n");
    body.append("   *\n");
    body.append("   * <p>两个维度都是<b>可选</b>：传 {@code null} 表示该维度不限。\n");
    body.append("   * 用 Specification 动态拼条件，避免为每个维度组合各写一个派生查询方法。\n");
    body.append("   *\n");
    body.append("   * @param status 状态（可为 null）\n");
    body.append("   * @param actionId 动作 id（可为 null）\n");
    body.append("   * @param pageable 分页参数\n");
    body.append("   * @return 匹配的分页结果\n");
    body.append("   */\n");
    body.append("  public Page<").append(PROPOSAL_ENTITY).append("> search(\n");
    body.append("      String status, String actionId, Pageable pageable) {\n");
    body.append("    List<Specification<").append(PROPOSAL_ENTITY).append(">> specs = new ArrayList<>();\n");
    body.append("    if (status != null && !status.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"status\"), status));\n");
    body.append("    }\n");
    body.append("    if (actionId != null && !actionId.isBlank()) {\n");
    body.append("      specs.add((root, query, cb) -> cb.equal(root.get(\"actionId\"), actionId));\n");
    body.append("    }\n");
    body.append("    return repository.findAll(Specification.allOf(specs), pageable);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 审批决策：批准或拒绝。\n");
    body.append("   *\n");
    body.append("   * <p>批准者记在 {@code approved_by}，与审计中的执行者分开记录。\n");
    body.append("   * <p>拒绝 ⇒ 提案状态置 {@code REJECTED}，<b>不执行</b>任何动作。\n");
    body.append("   *\n");
    body.append("   * @param id 提案 id\n");
    body.append("   * @param approver 审批者标识\n");
    body.append("   * @param approved 是否批准\n");
    body.append("   * @return 决策后的提案\n");
    body.append("   */\n");
    body.append("  public ").append(PROPOSAL_ENTITY).append(" decide(\n");
    body.append("      String id, String approver, boolean approved) {\n");
    body.append("    ").append(PROPOSAL_ENTITY).append(" entity = require(id);\n");
    body.append("    if (!STATUS_PENDING.equals(entity.getStatus())) {\n");
    body.append("      throw new ValidationException(\n");
    body.append("          \"提案 \" + id + \" 已处于 \" + entity.getStatus() + \" 状态，不可再次审批\", id);\n");
    body.append("    }\n");
    body.append("    entity.setApprovedBy(approver);\n");
    body.append("    entity.setStatus(approved ? STATUS_APPROVED : STATUS_REJECTED);\n");
    body.append("    entity.setDecidedAt(Instant.now());\n");
    body.append("    return repository.save(entity);\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 校验调用方是否有该动作的审批权。\n");
    body.append("   *\n");
    body.append("   * <p>权限取值形如 {@code approve:<actionId>}。\n");
    body.append("   * 无权 ⇒ 抛 {@code AuthorizationException}（错误码 PERMISSION_DENIED）。\n");
    body.append("   *\n");
    body.append("   * @param role 调用方角色标识\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @param permissions 该角色的权限清单\n");
    body.append("   */\n");
    body.append("  public void checkApprovePermission(\n");
    body.append("      String role, String actionId, List<String> permissions) {\n");
    body.append("    String required = APPROVE_PERMISSION_PREFIX + actionId;\n");
    body.append("    if (role == null || role.isBlank()) {\n");
    body.append("      throw new AuthorizationException(\n");
    body.append("          \"调用方未提供角色标识，无权审批动作 \" + actionId);\n");
    body.append("    }\n");
    body.append("    if (permissions == null || !permissions.contains(required)) {\n");
    body.append("      throw new AuthorizationException(\n");
    body.append("          \"角色 \"\n");
    body.append("              + role\n");
    body.append("              + \" 无权审批动作 \"\n");
    body.append("              + actionId\n");
    body.append("              + \"（缺少权限 \"\n");
    body.append("              + required\n");
    body.append("              + \"，错误码 PERMISSION_DENIED）\");\n");
    body.append("    }\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 角色审批权限投影
  // ------------------------------------------------------------------

  /**
   * 渲染「角色 → 审批权限」声明投影。
   *
   * <p>角色与其 {@code permissions} 取自本体的 {@code roles.yaml}。
   * 审批权判定必须基于本体声明的权限清单，而不是「角色名看起来像审批员」——
   * 后者是猜测，前者是声明。
   */
  public static String renderRolePermissions(GeneratorContext ctx) {
    Map<String, RoleDef> roles = new LinkedHashMap<>();
    for (RoleDef role : ctx.ontology().roles()) {
      roles.put(role.id(), role);
    }

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 角色的审批权限投影（取自本体的 {@code roles.yaml}）。\n");
    body.append(" *\n");
    body.append(" * <p>审批权判定基于<b>声明</b>：角色持有 {@code approve:<actionId>} 才可审批该动作。\n");
    body.append(" * 不按角色名猜测「谁是审批员」—— 猜测会把治理规则变成惯例。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public final class ActionApprovalPermissions {\n\n");
    body.append("  private ActionApprovalPermissions() {}\n\n");

    body.append("  /** 审批权限前缀。 */\n");
    body.append("  public static final String APPROVE_PERMISSION_PREFIX = \"")
        .append(APPROVE_PERMISSION_PREFIX).append("\";\n\n");

    body.append("  /** 角色 id → 权限清单。 */\n");
    body.append("  private static final Map<String, List<String>> PERMISSIONS =\n");
    if (roles.isEmpty()) {
      body.append("      Map.of();\n\n");
    } else {
      body.append("      Map.ofEntries(\n");
      int index = 0;
      for (RoleDef role : roles.values()) {
        body.append("          Map.entry(\"")
            .append(ActionLiterals.escape(role.id()))
            .append("\", ")
            .append(ActionLiterals.stringList(role.permissions()))
            .append(")");
        body.append(index == roles.size() - 1 ? ");\n\n" : ",\n");
        index++;
      }
    }

    // ---- 运行时覆盖 ----
    // 审批权也必须能被热加载改掉 —— 否则「本体新增一个 R3 动作」之后，
    // 审批通道会因「找不到 approve:<动作id> 权限」而永远走不通：
    // 静态投影还停留在构建期，而动作已经是运行时的了。
    body.append("  /**\n");
    body.append("   * 运行时覆盖的权限清单 —— 由本体热加载写入。\n");
    body.append("   *\n");
    body.append("   * <p><b>为什么需要它</b>：本类是<b>构建期</b>的权限投影。\n");
    body.append("   * 本体热加载新增的动作，其审批权也要立刻生效 ——\n");
    body.append("   * 否则审批通道会因「缺少 approve: 权限」而永远走不通。\n");
    body.append("   *\n");
    body.append("   * <p>{@code volatile} 引用 + 不可变映射 —— 读不加锁，写一次引用。\n");
    body.append("   */\n");
    body.append("  private static volatile Map<String, List<String>> runtimePermissions = Map.of();\n\n");

    body.append("  /**\n");
    body.append("   * 用运行时权限清单覆盖构建期投影。\n");
    body.append("   *\n");
    body.append("   * <p>由本体热加载调用 —— 换版后调用方拿到的是新一版权限。\n");
    body.append("   *\n");
    body.append("   * @param permissions 角色 id → 权限清单\n");
    body.append("   */\n");
    body.append("  public static void overrideRuntimePermissions(Map<String, List<String>> permissions) {\n");
    body.append("    runtimePermissions = permissions == null ? Map.of() : Map.copyOf(permissions);\n");
    body.append("  }\n\n");

    body.append("  /** 某角色的权限清单；角色未声明时为空列表。 */\n");
    body.append("  public static List<String> of(String role) {\n");
    body.append("    if (role == null) {\n");
    body.append("      return List.of();\n");
    body.append("    }\n");
    body.append("    Map<String, List<String>> live = runtimePermissions;\n");
    body.append("    if (!live.isEmpty() && live.containsKey(role)) {\n");
    body.append("      return live.get(role);\n");
    body.append("    }\n");
    body.append("    return PERMISSIONS.getOrDefault(role, List.of());\n");
    body.append("  }\n\n");

    body.append("  /** 某角色是否持有指定动作的审批权。 */\n");
    body.append("  public static boolean canApprove(String role, String actionId) {\n");
    body.append("    return of(role).contains(APPROVE_PERMISSION_PREFIX + actionId);\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 审批痕迹
  // ------------------------------------------------------------------

  /** 渲染审批痕迹类型（不含溯源首行）。 */
  public static String renderApprovalTrace() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");
    body.append("/**\n");
    body.append(" * 审批痕迹 —— 「谁发起、谁批准、凭哪条提案」。\n");
    body.append(" *\n");
    body.append(" * <p>{@code approvedProposalId} 是提案 id —— 它是 R3 动作在提案通道上被放行的<b>唯一</b>凭据。\n");
    body.append(" * {@code requester} 是发起人（业务执行归属方），{@code approver} 是批准人。\n");
    body.append(" *\n");
    body.append(" * <p>发起人与批准人<b>分开</b> —— 二者不同时仍可区分，\n");
    body.append(" * 审计里的执行者与批准者据此分别落位。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public record ")
        .append(APPROVAL_TRACE)
        .append("(String approvedProposalId, String requester, String approver) {}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 提案—审批通道控制器
  // ------------------------------------------------------------------

  /** 渲染提案—审批通道控制器源码（不含溯源首行）。 */
  public static String renderProposalController(GeneratorContext ctx) {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionContext");
    imports.add("com.example.border.ontology.action.ActionRequest");
    imports.add("com.example.border.ontology.action.ActionResult");
    imports.add("com.example.border.ontology.action.AuthorizationException");
    imports.add("com.example.border.ontology.action.IdempotencyException");
    imports.add("com.example.border.ontology.action.NotFoundException");
    imports.add("com.example.border.ontology.action.PreconditionException");
    imports.add("com.example.border.ontology.action.ValidationException");
    imports.add("java.time.Instant");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.springframework.http.HttpStatus");
    imports.add("org.springframework.http.ResponseEntity");
    imports.add("org.springframework.web.bind.annotation.PathVariable");
    imports.add("org.springframework.web.bind.annotation.PostMapping");
    imports.add("org.springframework.web.bind.annotation.RequestBody");
    imports.add("org.springframework.web.bind.annotation.RequestHeader");
    imports.add("org.springframework.web.bind.annotation.RestController");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 提案—审批通道。\n");
    body.append(" *\n");
    body.append(" * <p>三个端点：\n");
    body.append(" * <ul>\n");
    body.append(" *   <li>{@code POST /api/v1/actions/{actionId}/proposals} —— 提案（不执行）；</li>\n");
    body.append(" *   <li>{@code POST /api/v1/proposals/{proposalId}/approve} —— 批准（随后执行）；</li>\n");
    body.append(" *   <li>{@code POST /api/v1/proposals/{proposalId}/reject} —— 拒绝（不执行）。</li>\n");
    body.append(" * </ul>\n");
    body.append(" *\n");
    body.append(" * <p><b>批准后复用该动作的执行入口</b> —— 不是另写一条执行路径。\n");
    body.append(" * 执行入口从 {@code ").append(ActionExecutorRegistryTemplate.CLASS_NAME)
        .append("} 取，\n");
    body.append(" * 走的仍是执行器里的那一个 {@code executeInternal} ——\n");
    body.append(" * 参数、目标、规则、权限、幂等五道校验一步不少。\n");
    body.append(" *\n");
    body.append(" * <p>审批权：调用方角色的 {@code permissions} 需含 {@code approve:<actionId>}；\n");
    body.append(" * 无权 ⇒ 拒绝审批并返回 PERMISSION_DENIED（403），提案保持待审批状态。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@RestController\n");
    body.append("public class ActionProposalController {\n\n");

    body.append("  /** 执行入口注册表 —— 动作 id → 执行入口的唯一查找点。 */\n");
    body.append("  private final ").append(ActionExecutorRegistryTemplate.CLASS_NAME)
        .append(" executorRegistry;\n\n");

    body.append("  private final ").append(PROPOSAL_SERVICE).append(" proposalService;\n\n");

    body.append("  public ActionProposalController(\n      ")
        .append(ActionExecutorRegistryTemplate.CLASS_NAME)
        .append(" executorRegistry,\n      ")
        .append(PROPOSAL_SERVICE)
        .append(" proposalService) {\n");
    body.append("    this.executorRegistry = executorRegistry;\n");
    body.append("    this.proposalService = proposalService;\n");
    body.append("  }\n\n");

    // ---- 提案端点 ----
    body.append("  /**\n");
    body.append("   * 发起一个提案。\n");
    body.append("   *\n");
    body.append("   * <p>提案<b>不是执行</b> —— 落一条待审批记录，返回提案 id。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @param params 动作入参\n");
    body.append("   * @param role 发起人角色标识（请求头 {@code ").append(ROLE_HEADER).append("}）\n");
    body.append("   * @return 提案 id 与提案状态\n");
    body.append("   */\n");
    body.append("  @PostMapping(\"/api/v1/actions/{actionId}/proposals\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> propose(\n");
    body.append("      @PathVariable String actionId,\n");
    body.append("      @RequestBody(required = false) Map<String, Object> params,\n");
    body.append("      @RequestHeader(name = \"").append(ROLE_HEADER)
        .append("\", required = false) String role) {\n");
    body.append("    if (!executorRegistry.contains(actionId)) {\n");
    body.append("      return failure(HttpStatus.NOT_FOUND, \"NOT_FOUND\", \"动作不存在: \" + actionId);\n");
    body.append("    }\n");
    body.append("    Map<String, Object> effectiveParams = params == null ? Map.of() : params;\n");
    body.append("    ").append(PROPOSAL_ENTITY).append(" proposal =\n");
    body.append("        proposalService.propose(actionId, effectiveParams, role);\n");
    body.append("    Map<String, Object> response = new LinkedHashMap<>();\n");
    body.append("    response.put(\"proposalId\", proposal.getId());\n");
    body.append("    response.put(\"actionId\", actionId);\n");
    body.append("    response.put(\"status\", \"PENDING\");\n");
    body.append("    return ResponseEntity.status(HttpStatus.CREATED).body(response);\n");
    body.append("  }\n\n");

    // ---- 审批端点 ----
    body.append("  /**\n");
    body.append("   * 批准一个提案。\n");
    body.append("   *\n");
    body.append("   * <p>批准后调用该动作的执行入口（{@code ")
        .append(ApprovedActionExecutorTemplate.INTERFACE).append("}）——\n");
    body.append("   * 走的仍是同一套契约步骤，不是另写一条执行路径。\n");
    body.append("   *\n");
    body.append("   * @param proposalId 提案 id\n");
    body.append("   * @param role 审批人角色标识（请求头 {@code ").append(ROLE_HEADER).append("}）\n");
    body.append("   * @param idempotencyKey 幂等键（请求头 {@code ").append(IDEMPOTENCY_HEADER)
        .append("}）\n");
    body.append("   * @return 执行结果\n");
    body.append("   */\n");
    body.append("  @PostMapping(\"/api/v1/proposals/{proposalId}/approve\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> approve(\n");
    body.append("      @PathVariable String proposalId,\n");
    body.append("      @RequestHeader(name = \"").append(ROLE_HEADER)
        .append("\", required = false) String role,\n");
    body.append("      @RequestHeader(name = \"").append(IDEMPOTENCY_HEADER)
        .append("\", required = false) String idempotencyKey) {\n");
    body.append("    ").append(PROPOSAL_ENTITY).append(" proposal = proposalService.require(proposalId);\n");
    body.append("    checkApprovePermission(proposal, role);\n");
    body.append("    proposalService.decide(proposalId, role, true);\n");
    body.append("    Map<String, Object> params = ActionJsonCodec.readObject(proposal.getParamsJson());\n");
    body.append("    ActionRequest request =\n");
    body.append("        new ActionRequest(proposal.getActionId(), params, idempotencyKey);\n");
    body.append("    ActionContext context =\n");
    body.append("        new ActionContext(role, role, Instant.now(), Map.of(), params);\n");
    body.append("    ").append(ApprovedActionExecutorTemplate.INTERFACE)
        .append(" executor = executorRegistry.findApproved(proposal.getActionId());\n");
    body.append("    if (executor == null) {\n");
    body.append("      return failure(\n");
    body.append("          HttpStatus.NOT_FOUND, \"NOT_FOUND\", \"动作不存在: \" + proposal.getActionId());\n");
    body.append("    }\n");
    body.append("    try {\n");
    body.append("      ActionResult result =\n");
    body.append("          executor.executeApproved(\n");
    body.append("              request,\n");
    body.append("              context,\n");
    body.append("              role);\n");
    body.append("      Map<String, Object> response = new LinkedHashMap<>();\n");
    body.append("      response.put(\"proposalId\", proposalId);\n");
    body.append("      response.put(\"status\", \"APPROVED\");\n");
    body.append("      response.put(\"data\", result.data());\n");
    body.append("      response.put(\"emittedEvents\", result.emittedEvents());\n");
    body.append("      response.put(\"pendingActions\", result.pendingActions());\n");
    body.append("      response.put(\"approvals\", result.approvals());\n");
    body.append("      return ResponseEntity.ok(response);\n");
    body.append("    } catch (ValidationException e) {\n");
    body.append("      return failure(HttpStatus.BAD_REQUEST, e.errorCode(), e.getMessage());\n");
    body.append("    } catch (IdempotencyException e) {\n");
    body.append("      return failure(HttpStatus.CONFLICT, e.errorCode(), e.getMessage());\n");
    body.append("    } catch (NotFoundException e) {\n");
    body.append("      return failure(HttpStatus.NOT_FOUND, e.errorCode(), e.getMessage());\n");
    body.append("    } catch (PreconditionException e) {\n");
    body.append("      return failure(HttpStatus.UNPROCESSABLE_ENTITY, e.errorCode(), e.getMessage());\n");
    body.append("    } catch (AuthorizationException e) {\n");
    body.append("      return failure(HttpStatus.FORBIDDEN, e.errorCode(), e.getMessage());\n");
    body.append("    }\n");
    body.append("  }\n\n");

    // ---- 拒绝端点 ----
    body.append("  /**\n");
    body.append("   * 拒绝一个提案。\n");
    body.append("   *\n");
    body.append("   * <p>拒绝 ⇒ <b>不执行</b>任何动作，提案状态置 REJECTED。\n");
    body.append("   *\n");
    body.append("   * @param proposalId 提案 id\n");
    body.append("   * @param role 审批人角色标识（请求头 {@code ").append(ROLE_HEADER).append("}）\n");
    body.append("   * @return 提案 id 与提案状态\n");
    body.append("   */\n");
    body.append("  @PostMapping(\"/api/v1/proposals/{proposalId}/reject\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> reject(\n");
    body.append("      @PathVariable String proposalId,\n");
    body.append("      @RequestHeader(name = \"").append(ROLE_HEADER)
        .append("\", required = false) String role) {\n");
    body.append("    ").append(PROPOSAL_ENTITY).append(" proposal = proposalService.require(proposalId);\n");
    body.append("    checkApprovePermission(proposal, role);\n");
    body.append("    proposalService.decide(proposalId, role, false);\n");
    body.append("    Map<String, Object> response = new LinkedHashMap<>();\n");
    body.append("    response.put(\"proposalId\", proposalId);\n");
    body.append("    response.put(\"status\", \"REJECTED\");\n");
    body.append("    return ResponseEntity.ok(response);\n");
    body.append("  }\n\n");

    // ---- 审批权校验 ----
    body.append("  /**\n");
    body.append("   * 校验审批权。\n");
    body.append("   *\n");
    body.append("   * <p>调用方角色的 {@code permissions} 必须含 {@code approve:<actionId>}。\n");
    body.append("   * 无权 ⇒ 抛 {@code AuthorizationException}（错误码 PERMISSION_DENIED，HTTP 403），\n");
    body.append("   * 提案<b>保持待审批</b> —— 不做任何决策。\n");
    body.append("   */\n");
    body.append("  private void checkApprovePermission(").append(PROPOSAL_ENTITY)
        .append(" proposal, String role) {\n");
    body.append("    proposalService.checkApprovePermission(\n");
    body.append("        role, proposal.getActionId(), ActionApprovalPermissions.of(role));\n");
    body.append("  }\n\n");

    // ---- 失败响应 ----
    body.append("  /** 失败响应体：错误码 + 说明。 */\n");
    body.append("  private ResponseEntity<Map<String, Object>> failure(\n");
    body.append("      HttpStatus status, String errorCode, String message) {\n");
    body.append("    Map<String, Object> response = new LinkedHashMap<>();\n");
    body.append("    response.put(\"errorCode\", errorCode);\n");
    body.append("    response.put(\"message\", message);\n");
    body.append("    return ResponseEntity.status(status).body(response);\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  /** 渲染审批服务源码（不含溯源首行）。 */
  public static String renderApprovalService() {
    return renderService();
  }
}
