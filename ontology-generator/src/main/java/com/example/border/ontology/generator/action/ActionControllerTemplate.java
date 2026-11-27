package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Action 执行入口的 HTTP 控制器模板。
 *
 * <p>产出单个 {@code ActionController}，暴露 {@code POST /api/v1/actions/{actionId}}：
 *
 * <ul>
 *   <li>路径变量 {@code actionId} 决定执行哪个 Action；
 *   <li>请求头 {@code X-Role} 提供调用方角色标识；
 *   <li>请求头 {@code Idempotency-Key} 提供写操作的幂等键；
 *   <li>请求体是 Action 的入参 Map。
 * </ul>
 *
 * <p><b>控制器只做协议适配</b>：组装 {@code ActionRequest} / {@code ActionContext} 并分派给
 * 对应的执行入口。校验、闸门与事务都在执行入口侧 —— 控制器不得绕过任何一道校验。
 *
 * <p><b>异常映射不在本类重复做</b>：契约层异常统一由全局异常处理器
 * （{@code GlobalExceptionHandler}）映射为 HTTP 状态与错误码。
 * 在本类逐个 catch 会导致同一个错误码在不同入口映射到不同状态。
 *
 * <p>失败一律映射为契约层的错误码与 HTTP 状态：
 * {@code INVALID_ARGUMENT} → 400、{@code NOT_FOUND} → 404、
 * {@code PRECONDITION_FAILED} → 422、{@code PERMISSION_DENIED} / {@code RISK_REQUIRES_APPROVAL} → 403。
 */
public final class ActionControllerTemplate {

  private ActionControllerTemplate() {}

  /** 角色标识请求头。 */
  public static final String ROLE_HEADER = "X-Role";

  /** 幂等键请求头。 */
  public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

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
    body.append(" * Action 执行入口。\n");
    body.append(" *\n");
    body.append(" * <p>路径 {@code POST /api/v1/actions/{actionId}}；\n");
    body.append(" * 调用方角色取自请求头 {@code ").append(ROLE_HEADER).append("}，\n");
    body.append(" * 幂等键取自请求头 {@code ").append(IDEMPOTENCY_HEADER).append("}。\n");
    body.append(" *\n");
    body.append(" * <p>控制器只做协议适配 —— 参数、目标、规则、权限四道校验与 R3 闸门\n");
    body.append(" * 全部在执行入口侧完成，控制器不得绕过。\n");
    body.append(" *\n");
    body.append(" * <p>执行入口从 {@code ").append(ActionExecutorRegistryTemplate.CLASS_NAME)
        .append("} 取 ——\n");
    body.append(" * 控制器不持有各动作的具体执行器：那份清单只在注册表里维护一份，\n");
    body.append(" * 抄进每个控制器必然漂移。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@RestController\n");
    body.append("public class ActionController {\n\n");

    body.append("  /** 执行入口注册表 —— 动作 id → 执行入口的唯一查找点。 */\n");
    body.append("  private final ").append(ActionExecutorRegistryTemplate.CLASS_NAME)
        .append(" executorRegistry;\n\n");

    body.append("  public ActionController(")
        .append(ActionExecutorRegistryTemplate.CLASS_NAME)
        .append(" executorRegistry) {\n");
    body.append("    this.executorRegistry = executorRegistry;\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 执行一个 Action。\n");
    body.append("   *\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @param params Action 入参\n");
    body.append("   * @param role 调用方角色标识（请求头 {@code ").append(ROLE_HEADER).append("}）\n");
    body.append("   * @param idempotencyKey 幂等键（请求头 {@code ").append(IDEMPOTENCY_HEADER)
        .append("}）\n");
    body.append("   * @return 执行结果；失败时返回带错误码的响应体\n");
    body.append("   */\n");
    body.append("  @PostMapping(\"/api/v1/actions/{actionId}\")\n");
    body.append("  public ResponseEntity<Map<String, Object>> execute(\n");
    body.append("      @PathVariable String actionId,\n");
    body.append("      @RequestBody(required = false) Map<String, Object> params,\n");
    body.append("      @RequestHeader(name = \"").append(ROLE_HEADER)
        .append("\", required = false) String role,\n");
    body.append("      @RequestHeader(name = \"").append(IDEMPOTENCY_HEADER)
        .append("\", required = false) String idempotencyKey) {\n");
    body.append("    ActionExecutor executor = executorRegistry.find(actionId);\n");
    body.append("    if (executor == null) {\n");
    body.append("      return failure(HttpStatus.NOT_FOUND, \"NOT_FOUND\", \"动作不存在: \" + actionId);\n");
    body.append("    }\n");
    body.append("    Map<String, Object> effectiveParams = params == null ? Map.of() : params;\n");
    body.append("    ActionRequest request =\n");
    body.append("        new ActionRequest(actionId, effectiveParams, idempotencyKey);\n");
    body.append("    ActionContext context =\n");
    body.append("        new ActionContext(\n");
    body.append("            role, role, Instant.now(), Map.of(), effectiveParams);\n");
    body.append("    ActionResult result = executor.execute(request, context);\n");
    body.append("    Map<String, Object> response = new LinkedHashMap<>();\n");
    body.append("    response.put(\"data\", result.data());\n");
    body.append("    response.put(\"emittedEvents\", result.emittedEvents());\n");
    body.append("    response.put(\"pendingActions\", result.pendingActions());\n");
    body.append("    response.put(\"approvals\", result.approvals());\n");
    body.append("    return ResponseEntity.ok(response);\n");
    body.append("  }\n\n");

    body.append("  /** 动作不存在时的失败响应（其余异常由全局异常处理器统一映射）。 */\n");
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
}
