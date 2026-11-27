package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;

/**
 * 治理查询与待办执行控制器的模板。
 *
 * <p>产出 {@code GovernanceController}，暴露四个治理表的查询入口与一个待办执行入口：
 *
 * <ul>
 *   <li>{@code GET /api/v1/pending-actions} —— 待办列表
 *   <li>{@code GET /api/v1/approval-requests} —— 审批单列表
 *   <li>{@code GET /api/v1/action-proposals} —— 提案列表
 *   <li>{@code GET /api/v1/action-audits} —— 审计留痕列表
 *   <li>{@code POST /api/v1/pending-actions/{id}/execute} —— 执行一条待办
 * </ul>
 *
 * <p><b>为什么查询入口要单独一个控制器</b>：动作执行入口只有「执行」一种语义，
 * 而治理四表需要的是<b>按维度筛选与分页</b>。把查询塞进动作控制器会让那个控制器
 * 同时承担「改状态」与「读列表」两件事，读接口一旦要调参就会牵动写路径。
 *
 * <p><b>为什么筛选用 Specification 而不是派生查询</b>：每个表都有三到四个可选维度，
 * 派生查询方法要为每个组合各写一个 —— 3 个维度就是 7 个方法，再加一个就是 15 个。
 * 用 Specification 按传入维度动态拼条件，一个方法覆盖全部组合。
 */
public final class GovernanceControllerTemplate {

  private GovernanceControllerTemplate() {}

  /** 控制器类名。 */
  public static final String CLASS_NAME = "GovernanceController";

  /** 角色标识请求头。 */
  public static final String ROLE_HEADER = ActionControllerTemplate.ROLE_HEADER;

  /** 渲染控制器源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx) {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionContext");
    imports.add("com.example.border.ontology.action.ActionExecutor");
    imports.add("com.example.border.ontology.action.ActionRequest");
    imports.add("com.example.border.ontology.action.ActionResult");
    imports.add("java.time.Instant");
    imports.add("java.util.ArrayList");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.springframework.data.domain.Page");
    imports.add("org.springframework.data.domain.PageRequest");
    imports.add("org.springframework.data.domain.Pageable");
    imports.add("org.springframework.data.domain.Sort");
    imports.add("org.springframework.http.HttpStatus");
    imports.add("org.springframework.http.ResponseEntity");
    imports.add("org.springframework.web.bind.annotation.GetMapping");
    imports.add("org.springframework.web.bind.annotation.PathVariable");
    imports.add("org.springframework.web.bind.annotation.PostMapping");
    imports.add("org.springframework.web.bind.annotation.RequestBody");
    imports.add("org.springframework.web.bind.annotation.RequestHeader");
    imports.add("org.springframework.web.bind.annotation.RequestParam");
    imports.add("org.springframework.web.bind.annotation.RestController");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 治理查询与待办执行入口。\n");
    body.append(" *\n");
    body.append(" * <p>四个治理表各有一个列表入口；筛选维度全部<b>可选</b>，\n");
    body.append(" * 传 {@code null} 表示该维度不限。分页参数 {@code page} 从 0 起，\n");
    body.append(" * {@code size} 默认 50、上限 200。\n");
    body.append(" *\n");
    body.append(" * <p><b>待办执行走动作自身的执行入口</b> —— 不是另写一条执行路径。\n");
    body.append(" * 待办里登记的动作按其自身契约执行：参数、目标、规则、权限、R3 闸门\n");
    body.append(" * 逐条照走。若该动作是 R3（要求先审批），直调会被闸门挡下，\n");
    body.append(" * 返回 {@code RISK_REQUIRES_APPROVAL} —— 这是正确的行为，不是缺陷。\n");
    body.append(" *\n");
    body.append(" * <p><b>幂等键由待办 id 派生</b>（{@code pending-action:{id}}）：\n");
    body.append(" * 重复点「执行」或网络重试都<b>重放首次结果</b>，不会重复产生副作用。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@RestController\n");
    body.append("public class ").append(CLASS_NAME).append(" {\n\n");

    // ---- 依赖 ----
    body.append("  /** 执行入口注册表 —— 动作 id → 执行入口的唯一查找点。 */\n");
    body.append("  private final ").append(ActionExecutorRegistryTemplate.CLASS_NAME)
        .append(" executorRegistry;\n\n");
    body.append("  /** 待办服务。 */\n");
    body.append("  private final ").append(PendingActionTemplate.SERVICE)
        .append(" pendingActionService;\n\n");
    body.append("  /** 审批单服务。 */\n");
    body.append("  private final ").append(ApprovalTemplate.SERVICE)
        .append(" approvalService;\n\n");
    body.append("  /** 提案服务。 */\n");
    body.append("  private final ").append(ApprovalTemplate.PROPOSAL_SERVICE)
        .append(" proposalService;\n\n");
    body.append("  /** 审计服务。 */\n");
    body.append("  private final ").append(AuditTemplate.SERVICE)
        .append(" auditService;\n\n");

    body.append("  public ").append(CLASS_NAME).append("(\n");
    body.append("      ").append(ActionExecutorRegistryTemplate.CLASS_NAME)
        .append(" executorRegistry,\n");
    body.append("      ").append(PendingActionTemplate.SERVICE).append(" pendingActionService,\n");
    body.append("      ").append(ApprovalTemplate.SERVICE).append(" approvalService,\n");
    body.append("      ").append(ApprovalTemplate.PROPOSAL_SERVICE).append(" proposalService,\n");
    body.append("      ").append(AuditTemplate.SERVICE).append(" auditService) {\n");
    body.append("    this.executorRegistry = executorRegistry;\n");
    body.append("    this.pendingActionService = pendingActionService;\n");
    body.append("    this.approvalService = approvalService;\n");
    body.append("    this.proposalService = proposalService;\n");
    body.append("    this.auditService = auditService;\n");
    body.append("  }\n\n");

    // ---- 待办列表 ----
    body.append("  /**\n");
    body.append("   * 查询待办列表。\n");
    body.append("   *\n");
    body.append("   * @param status 状态（可选，如 {@code PENDING}）\n");
    body.append("   * @param sourceAction 来源动作（可选）\n");
    body.append("   * @param actionId 待执行动作 id（可选）\n");
    body.append("   * @param page 页码，从 0 起\n");
    body.append("   * @param size 每页条数\n");
    body.append("   * @return 待办分页结果\n");
    body.append("   */\n");
    body.append("  @GetMapping(\"/api/v1/pending-actions\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> listPendingActions(\n");
    body.append("      @RequestParam(required = false) String status,\n");
    body.append("      @RequestParam(required = false) String sourceAction,\n");
    body.append("      @RequestParam(required = false) String actionId,\n");
    body.append("      @RequestParam(defaultValue = \"0\") int page,\n");
    body.append("      @RequestParam(defaultValue = \"50\") int size) {\n");
    body.append("    return ResponseEntity.ok(\n");
    body.append("        pageBody(\n");
    body.append("            pendingActionService.search(\n");
    body.append("                status, sourceAction, actionId, pageable(page, size, \"createdAt\")),\n");
    body.append("            this::pendingActionView));\n");
    body.append("  }\n\n");

    // ---- 审批单列表 ----
    body.append("  /**\n");
    body.append("   * 查询审批单列表。\n");
    body.append("   *\n");
    body.append("   * @param status 状态（可选，如 {@code PENDING}）\n");
    body.append("   * @param actionId 动作 id（可选）\n");
    body.append("   * @param page 页码，从 0 起\n");
    body.append("   * @param size 每页条数\n");
    body.append("   * @return 审批单分页结果\n");
    body.append("   */\n");
    body.append("  @GetMapping(\"/api/v1/approval-requests\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> listApprovalRequests(\n");
    body.append("      @RequestParam(required = false) String status,\n");
    body.append("      @RequestParam(required = false) String actionId,\n");
    body.append("      @RequestParam(defaultValue = \"0\") int page,\n");
    body.append("      @RequestParam(defaultValue = \"50\") int size) {\n");
    body.append("    return ResponseEntity.ok(\n");
    body.append("        pageBody(\n");
    body.append("            approvalService.search(status, actionId, pageable(page, size, \"requestedAt\")),\n");
    body.append("            this::approvalRequestView));\n");
    body.append("  }\n\n");

    // ---- 提案列表 ----
    body.append("  /**\n");
    body.append("   * 查询提案列表。\n");
    body.append("   *\n");
    body.append("   * @param status 状态（可选，如 {@code PENDING}）\n");
    body.append("   * @param actionId 动作 id（可选）\n");
    body.append("   * @param page 页码，从 0 起\n");
    body.append("   * @param size 每页条数\n");
    body.append("   * @return 提案分页结果\n");
    body.append("   */\n");
    body.append("  @GetMapping(\"/api/v1/action-proposals\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> listActionProposals(\n");
    body.append("      @RequestParam(required = false) String status,\n");
    body.append("      @RequestParam(required = false) String actionId,\n");
    body.append("      @RequestParam(defaultValue = \"0\") int page,\n");
    body.append("      @RequestParam(defaultValue = \"50\") int size) {\n");
    body.append("    return ResponseEntity.ok(\n");
    body.append("        pageBody(\n");
    body.append("            proposalService.search(status, actionId, pageable(page, size, \"requestedAt\")),\n");
    body.append("            this::actionProposalView));\n");
    body.append("  }\n\n");

    // ---- 审计列表 ----
    body.append("  /**\n");
    body.append("   * 查询审计留痕列表。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id（可选）\n");
    body.append("   * @param targetObjectType 目标对象类型（可选）\n");
    body.append("   * @param targetKey 目标定位键（可选）\n");
    body.append("   * @param page 页码，从 0 起\n");
    body.append("   * @param size 每页条数\n");
    body.append("   * @return 审计分页结果\n");
    body.append("   */\n");
    body.append("  @GetMapping(\"/api/v1/action-audits\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> listActionAudits(\n");
    body.append("      @RequestParam(required = false) String actionId,\n");
    body.append("      @RequestParam(required = false) String targetObjectType,\n");
    body.append("      @RequestParam(required = false) String targetKey,\n");
    body.append("      @RequestParam(defaultValue = \"0\") int page,\n");
    body.append("      @RequestParam(defaultValue = \"50\") int size) {\n");
    body.append("    return ResponseEntity.ok(\n");
    body.append("        pageBody(\n");
    body.append("            auditService.search(\n");
    body.append("                actionId, targetObjectType, targetKey, pageable(page, size, \"executedAt\")),\n");
    body.append("            this::actionAuditView));\n");
    body.append("  }\n\n");

    // ---- 待办执行 ----
    body.append("  /**\n");
    body.append("   * 执行一条待办。\n");
    body.append("   *\n");
    body.append("   * <p><b>按待执行动作自身的契约执行</b>：取出待办登记的参数，\n");
    body.append("   * 交给该动作的执行入口，走完整的契约步骤\n");
    body.append("   * （参数 → 目标 → 规则 → 权限 → R3 闸门 → 幂等 → 事务）。\n");
    body.append("   *\n");
    body.append("   * <p><b>幂等键由待办 id 派生</b>（{@code pending-action:{id}}）：\n");
    body.append("   * 重复执行同一条待办只会重放首次结果，不会重复产生副作用。\n");
    body.append("   *\n");
    body.append("   * <p>执行成功后待办置为 {@code DONE}。\n");
    body.append("   *\n");
    body.append("   * @param id 待办 id\n");
    body.append("   * @param params 覆盖参数（可选）；为空时用待办登记的参数\n");
    body.append("   * @param role 调用方角色标识（请求头 {@code ").append(ROLE_HEADER).append("}）\n");
    body.append("   * @return 执行结果\n");
    body.append("   */\n");
    body.append("  @PostMapping(\"/api/v1/pending-actions/{id}/execute\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> executePendingAction(\n");
    body.append("      @PathVariable String id,\n");
    body.append("      @RequestBody(required = false) Map<String, Object> params,\n");
    body.append("      @RequestHeader(name = \"").append(ROLE_HEADER)
        .append("\", required = false) String role) {\n");
    body.append("    ").append(PendingActionTemplate.ENTITY).append(" pending = pendingActionService.require(id);\n");
    body.append("    if (pending == null) {\n");
    body.append("      return failure(HttpStatus.NOT_FOUND, \"NOT_FOUND\", \"待办不存在: \" + id);\n");
    body.append("    }\n");
    body.append("    if (!").append(PendingActionTemplate.SERVICE)
        .append(".STATUS_PENDING.equals(pending.getStatus())) {\n");
    body.append("      return failure(\n");
    body.append("          HttpStatus.UNPROCESSABLE_ENTITY,\n");
    body.append("          \"PRECONDITION_FAILED\",\n");
    body.append("          \"待办 \" + id + \" 已处于 \" + pending.getStatus() + \" 状态，不可再次执行\");\n");
    body.append("    }\n");
    body.append("    ActionExecutor executor = executorRegistry.find(pending.getActionId());\n");
    body.append("    if (executor == null) {\n");
    body.append("      return failure(\n");
    body.append("          HttpStatus.NOT_FOUND,\n");
    body.append("          \"NOT_FOUND\",\n");
    body.append("          \"待执行动作不存在: \" + pending.getActionId());\n");
    body.append("    }\n");
    body.append("    Map<String, Object> recorded = ActionJsonCodec.readObject(pending.getParamsJson());\n");
    body.append("    Map<String, Object> effective = new LinkedHashMap<>(recorded);\n");
    body.append("    if (params != null) {\n");
    body.append("      effective.putAll(params);\n");
    body.append("    }\n");
    body.append("    ActionRequest request =\n");
    body.append("        new ActionRequest(pending.getActionId(), effective, \"pending-action:\" + id);\n");
    body.append("    ActionContext context =\n");
    body.append("        new ActionContext(role, role, Instant.now(), Map.of(), effective);\n");
    body.append("    ActionResult result = executor.execute(request, context);\n");
    body.append("    pendingActionService.complete(id);\n");
    body.append("    Map<String, Object> response = new LinkedHashMap<>();\n");
    body.append("    response.put(\"pendingActionId\", id);\n");
    body.append("    response.put(\"actionId\", pending.getActionId());\n");
    body.append("    response.put(\"status\", ").append(PendingActionTemplate.SERVICE)
        .append(".STATUS_DONE);\n");
    body.append("    response.put(\"data\", result.data());\n");
    body.append("    response.put(\"emittedEvents\", result.emittedEvents());\n");
    body.append("    response.put(\"pendingActions\", result.pendingActions());\n");
    body.append("    response.put(\"approvals\", result.approvals());\n");
    body.append("    return ResponseEntity.ok(response);\n");
    body.append("  }\n\n");

    // ---- 分页与视图辅助 ----
    body.append("  /** 分页参数 —— 页码从 0 起，每页条数上限 200，按创建时刻正序。 */\n");
    body.append("  private Pageable pageable(int page, int size, String sortField) {\n");
    body.append("    int safePage = Math.max(page, 0);\n");
    body.append("    int safeSize = Math.min(Math.max(size, 1), 200);\n");
    body.append("    return PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.ASC, sortField));\n");
    body.append("  }\n\n");

    body.append("  /** 统一分页响应体：content + total + page + size。 */\n");
    body.append("  private <T> Map<String, Object> pageBody(\n");
    body.append("      Page<T> page, java.util.function.Function<T, Map<String, Object>> view) {\n");
    body.append("    List<Map<String, Object>> content = new ArrayList<>();\n");
    body.append("    for (T item : page.getContent()) {\n");
    body.append("      content.add(view.apply(item));\n");
    body.append("    }\n");
    body.append("    Map<String, Object> response = new LinkedHashMap<>();\n");
    body.append("    response.put(\"content\", content);\n");
    body.append("    response.put(\"total\", page.getTotalElements());\n");
    body.append("    response.put(\"page\", page.getNumber());\n");
    body.append("    response.put(\"size\", page.getSize());\n");
    body.append("    return response;\n");
    body.append("  }\n\n");

    appendView(
        body,
        "pendingActionView",
        PendingActionTemplate.ENTITY,
        new String[] {
          "id", "sourceAction", "targetObjectType", "targetKey", "actionId", "status", "createdAt"
        },
        new String[] {"params=paramsJson"});

    appendView(
        body,
        "approvalRequestView",
        ApprovalTemplate.ENTITY,
        new String[] {
          "id", "actionId", "status", "requestedBy", "approvedBy", "requestedAt", "decidedAt"
        },
        new String[] {"params=paramsJson"});

    appendView(
        body,
        "actionProposalView",
        ApprovalTemplate.PROPOSAL_ENTITY,
        new String[] {
          "id", "actionId", "status", "requestedBy", "approvedBy", "requestedAt", "decidedAt"
        },
        new String[] {"params=paramsJson"});

    appendView(
        body,
        "actionAuditView",
        AuditTemplate.ENTITY,
        new String[] {
          "id",
          "actionId",
          "targetObjectType",
          "targetKey",
          "operator",
          "approvedBy",
          "executedAt",
          "logFieldsJson",
          "beforeJson",
          "afterJson"
        },
        new String[0]);

    body.append("  /** 失败响应（其余异常由全局异常处理器统一映射）。 */\n");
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

  /**
   * 追加一个「实体 → 响应视图」的映射方法。
   *
   * @param body 输出缓冲
   * @param method 方法名
   * @param entityType 实体类型名
   * @param plainFields 直接映射的字段名
   * @param jsonFields 需要解析成 JSON 对象的字段，格式为「视图键名=实体字段名」
   */
  private static void appendView(
      StringBuilder body,
      String method,
      String entityType,
      String[] plainFields,
      String[] jsonFields) {
    body.append("  /** ").append(entityType).append(" → 响应视图。 */\n");
    body.append("  private Map<String, Object> ").append(method).append("(").append(entityType)
        .append(" entity) {\n");
    body.append("    Map<String, Object> view = new LinkedHashMap<>();\n");
    for (String field : plainFields) {
      body.append("    view.put(\"").append(field).append("\", entity.get").append(capitalize(field))
          .append("());\n");
    }
    for (String field : jsonFields) {
      int separator = field.indexOf('=');
      String viewKey = separator < 0 ? field : field.substring(0, separator);
      String entityField = separator < 0 ? field : field.substring(separator + 1);
      body.append("    view.put(\"").append(viewKey).append("\", ActionJsonCodec.readObject(entity.get")
          .append(capitalize(entityField)).append("()));\n");
    }
    body.append("    return view;\n");
    body.append("  }\n\n");
  }

  /** 字段名首字母大写 —— 与生成的 getter 名对齐。 */
  private static String capitalize(String field) {
    return Character.toUpperCase(field.charAt(0)) + field.substring(1);
  }
}
