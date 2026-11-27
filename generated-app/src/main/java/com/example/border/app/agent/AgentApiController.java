package com.example.border.app.agent;

import com.example.border.ontology.dryrun.DryRunReport;
import com.example.border.ontology.semantic.SemanticCatalog;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能体语义接口 —— 「查有哪些实体、什么关系、什么规则、能做什么动作」。
 *
 * <h2>它在整个链路里的位置</h2>
 *
 * <p>智能体处理一个意图的完整流程：
 *
 * <ol>
 *   <li><b>语义发现</b>（{@code GET /api/v1/agent/schema}）——
 *       知道有哪些实体、实体之间有什么关系、有哪些规则、能执行什么动作；
 *   <li><b>查数据</b>（{@code GET /api/v1/agent/objects/...}）——
 *       按业务条件取实例，必要时沿关系走到下一个对象；
 *   <li><b>预演</b>（{@code POST /api/v1/agent/actions/{id}/dry-run}）——
 *       看这个动作能不能做、做了会改什么；
 *   <li><b>执行</b>（走既有的 {@code /api/v1/actions/{id}} 与提案/审批通道）。
 * </ol>
 *
 * <p>本控制器只覆盖前三步 —— 第四步走既有通道，<b>不另开一条</b>。
 * 另开一条意味着两套治理（两套审计、两套幂等、两套审批），
 * 那是治理体系最不能出的错。
 *
 * <h2>为什么这些接口不做权限过滤</h2>
 *
 * <p>读接口<b>按角色过滤对象实例</b>在本层做不了 —— 那需要读每个对象类型的
 * {@code permissions.read} 并逐条比对，而权限判定涉及<b>数据行级</b>的可见性
 * （如「只可见本辖区的指令」），那属于业务服务层的职责。
 *
 * <p>本层做的是<b>结构层</b>的暴露：目录本身是平台级元数据，
 * 对所有智能体开放；数据实例的可见性由下游的既有通道把关。
 * 语义目录里的 {@code permissions} 字段已如实带出，让调用方知道该按什么规则去过滤。
 */
@RestController
public class AgentApiController {

  private final AgentCatalogService catalog;
  private final AgentObjectQueryService objects;
  private final AgentActionDryRunService dryRun;

  public AgentApiController(
      AgentCatalogService catalog,
      AgentObjectQueryService objects,
      AgentActionDryRunService dryRun) {
    this.catalog = catalog;
    this.objects = objects;
    this.dryRun = dryRun;
  }

  /**
   * 完整语义目录 —— 智能体的第一步。
   *
   * <p>返回<b>整份</b>目录而不是分页片段：智能体需要一次看到全部能力才能规划，
   * 而目录的体量是「几十个对象类型、几十条关系」量级 —— 一次返回比来回分页更快。
   *
   * @return 语义目录
   */
  @GetMapping("/api/v1/agent/schema")
  public ResponseEntity<Map<String, Object>> schema() {
    SemanticCatalog semanticCatalog = catalog.catalog();
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("version", semanticCatalog.version());
    response.put("domain", semanticCatalog.domain());
    response.put("objectTypes", semanticCatalog.objectTypes());
    response.put("linkTypes", semanticCatalog.linkTypes());
    response.put("actions", semanticCatalog.actions());
    response.put("functions", semanticCatalog.functions());
    response.put("roles", semanticCatalog.roles());
    response.put(
        "guide",
        "用法：先看 objectTypes 知道有哪些实体，看 linkTypes 知道实体之间怎么连，"
            + "看 actions 知道能做什么（每个 action 带 parameters / rules / authorization / effects），"
            + "再用 /api/v1/agent/objects 查数据，"
            + "用 /api/v1/agent/actions/{actionId}/dry-run 看后果，最后走 /api/v1/actions/{actionId} 执行。");
    return ResponseEntity.ok(response);
  }

  /**
   * 单个对象类型的语义视图。
   *
   * @param objectTypeId 对象类型 id
   * @return 语义视图；不存在时返回 404
   */
  @GetMapping("/api/v1/agent/object-types/{objectTypeId}")
  public ResponseEntity<Map<String, Object>> objectType(@PathVariable String objectTypeId) {
    SemanticCatalog.ObjectType objectType = catalog.objectType(objectTypeId);
    if (objectType == null) {
      return notFound("对象类型不存在: " + objectTypeId);
    }
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("objectType", objectType);
    response.put("links", catalog.catalog().linksOf(objectTypeId));
    response.put("actions", catalog.catalog().actionsOn(objectTypeId));
    return ResponseEntity.ok(response);
  }

  /**
   * 按属性筛选查询对象实例。
   *
   * <p>筛选条件以查询参数给出 —— 参数名是本体的属性名（snake_case），
   * 值是等值匹配。多值用逗号分隔。
   *
   * @param objectTypeId 对象类型 id
   * @param limit 返回条数上限
   * @param filters 筛选条件（其余查询参数一律视为筛选条件）
   * @return 对象实例列表
   */
  @GetMapping("/api/v1/agent/objects/{objectTypeId}")
  public ResponseEntity<Map<String, Object>> query(
      @PathVariable String objectTypeId,
      @RequestParam(required = false) Integer limit,
      @RequestParam Map<String, String> filters) {
    Map<String, Object> effective = new LinkedHashMap<>(filters);
    effective.remove("limit");

    List<AgentObjectQueryService.ObjectView> results =
        objects.query(objectTypeId, effective, limit);

    Map<String, Object> response = new LinkedHashMap<>();
    response.put("objectType", objectTypeId);
    response.put("count", results.size());
    response.put("results", results);
    return ResponseEntity.ok(response);
  }

  /**
   * 读取单个对象实例。
   *
   * @param objectTypeId 对象类型 id
   * @param id 主键
   * @return 对象实例；不存在时返回 404
   */
  @GetMapping("/api/v1/agent/objects/{objectTypeId}/{id}")
  public ResponseEntity<Map<String, Object>> get(
      @PathVariable String objectTypeId, @PathVariable String id) {
    AgentObjectQueryService.ObjectView view = objects.get(objectTypeId, id);
    if (view == null) {
      return notFound("对象不存在: " + objectTypeId + "[" + id + "]");
    }
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("object", view);
    return ResponseEntity.ok(response);
  }

  /**
   * 沿一条关系遍历。
   *
   * @param objectTypeId 源对象类型 id
   * @param id 源对象主键
   * @param linkTypeId 关系类型 id
   * @return 目标对象实例列表
   */
  @GetMapping("/api/v1/agent/objects/{objectTypeId}/{id}/links/{linkTypeId}")
  public ResponseEntity<Map<String, Object>> traverse(
      @PathVariable String objectTypeId,
      @PathVariable String id,
      @PathVariable String linkTypeId) {
    List<AgentObjectQueryService.ObjectView> results =
        objects.traverse(objectTypeId, id, linkTypeId);

    Map<String, Object> response = new LinkedHashMap<>();
    response.put("source", objectTypeId + "[" + id + "]");
    response.put("link", linkTypeId);
    response.put("count", results.size());
    response.put("results", results);
    return ResponseEntity.ok(response);
  }

  /**
   * 预演一个动作 —— 「如果现在执行，会发生什么」。
   *
   * <p><b>不改任何状态</b>：不写库、不写审计、不发事件。
   *
   * @param actionId 动作 id
   * @param request 请求体 —— 含 {@code params} 与可选的 {@code idempotencyKey}
   * @param role 调用方角色（请求头 {@code X-Role}）
   * @param idempotencyKey 幂等键（请求头 {@code Idempotency-Key}）
   * @return 试运行报告
   */
  @PostMapping("/api/v1/agent/actions/{actionId}/dry-run")
  public ResponseEntity<Map<String, Object>> dryRun(
      @PathVariable String actionId,
      @RequestBody(required = false) DryRunRequest request,
      @RequestHeader(name = "X-Role", required = false) String role,
      @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
    DryRunRequest effective = request == null ? new DryRunRequest(Map.of(), null) : request;
    String effectiveKey =
        effective.idempotencyKey() == null || effective.idempotencyKey().isBlank()
            ? idempotencyKey
            : effective.idempotencyKey();

    DryRunReport report =
        dryRun.dryRun(actionId, effective.params(), role, effectiveKey);

    Map<String, Object> response = new LinkedHashMap<>();
    response.put("actionId", actionId);
    response.put("executable", report.executable());
    response.put("requiresApproval", report.requiresApproval());
    response.put("findings", report.findings());
    response.put("resolvedParams", report.resolvedParams());
    response.put("targetSnapshot", report.targetSnapshot());
    response.put("propertyUpdates", report.propertyUpdates());
    response.put("objectCreations", report.objectCreations());
    response.put("linkCreations", report.linkCreations());
    response.put("branch", report.branch());
    response.put(
        "nextStep",
        report.executable()
            ? "可以执行：POST /api/v1/actions/"
                + actionId
                + "（带 Idempotency-Key 请求头）"
            : "暂不可执行，见 findings 里未通过的关卡");
    return ResponseEntity.ok(response);
  }

  /**
   * 动作的语义视图 —— 含参数、规则、授权与副作用。
   *
   * @param actionId 动作 id
   * @return 语义视图；不存在时返回 404
   */
  @GetMapping("/api/v1/agent/actions/{actionId}")
  public ResponseEntity<Map<String, Object>> action(@PathVariable String actionId) {
    SemanticCatalog.Action action = catalog.action(actionId);
    if (action == null) {
      return notFound("动作不存在: " + actionId);
    }
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("action", action);
    return ResponseEntity.ok(response);
  }

  /** 统一失败响应体。 */
  private ResponseEntity<Map<String, Object>> notFound(String message) {
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("errorCode", "NOT_FOUND");
    response.put("message", message);
    return ResponseEntity.status(404).body(response);
  }

  /**
   * 预演请求体。
   *
   * @param params 动作入参
   * @param idempotencyKey 幂等键（可省，省时取请求头）
   */
  public record DryRunRequest(Map<String, Object> params, String idempotencyKey) {

    public DryRunRequest {
      params = params == null ? Map.of() : params;
    }
  }
}
