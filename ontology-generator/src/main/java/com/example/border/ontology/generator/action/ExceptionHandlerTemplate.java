package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;

/**
 * 全局异常处理器模板。
 *
 * <p>产出一个 {@code @RestControllerAdvice}，把契约层异常统一映射为 HTTP 响应：
 *
 * <table>
 *   <caption>错误码到 HTTP 状态的映射</caption>
 *   <tr><th>错误码</th><th>HTTP</th><th>含义</th></tr>
 *   <tr><td>{@code INVALID_ARGUMENT}</td><td>400</td><td>入参非法或 Bean Validation 未通过</td></tr>
 *   <tr><td>{@code NOT_FOUND}</td><td>404</td><td>目标对象不存在</td></tr>
 *   <tr><td>{@code PRECONDITION_FAILED}</td><td>422</td><td>业务规则未通过</td></tr>
 *   <tr><td>{@code PERMISSION_DENIED}</td><td>403</td><td>角色无权执行</td></tr>
 *   <tr><td>{@code RISK_REQUIRES_APPROVAL}</td><td>403</td><td>R3 动作直调被拒</td></tr>
 *   <tr><td>{@code IDEMPOTENCY_MISMATCH}</td><td>409</td><td>同键异体</td></tr>
 *   <tr><td>{@code BRANCH_UNMATCHED}</td><td>422</td><td>分支未命中</td></tr>
 * </table>
 *
 * <p><b>为什么必须有这一层</b>：没有它，每个 Controller 都要自己 try-catch 并逐个映射，
 * 新增异常类型时必然漏改某处；而且映射规则散落各处，无法保证「同一个错误码在任何入口
 * 都映射到同一个 HTTP 状态」。集中一处才能让错误契约对调用方可预期。
 *
 * <p><b>为什么归 Action 生成器产出</b>：它处理的全是 Action 契约层的异常
 * （{@code com.example.border.ontology.action} 包下），放在 Action 生成器里，
 * 可保证「产出本文件时，被它引用的异常类一定也在同一批产出里」——
 * 否则单独跑 Spring 生成器时会出现悬空引用。
 *
 * <p><b>响应体格式统一</b>：{@code errorCode} + {@code message} + 可选的 {@code field}，
 * 与 Action 侧的失败响应体保持同一形状。
 */
public final class ExceptionHandlerTemplate {

  private ExceptionHandlerTemplate() {}

  /** 异常处理器类名。 */
  public static final String CLASS_NAME = "GlobalExceptionHandler";

  /** 渲染全局异常处理器源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx) {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.AuthorizationException");
    imports.add("com.example.border.ontology.action.IdempotencyException");
    imports.add("com.example.border.ontology.action.NotFoundException");
    imports.add("com.example.border.ontology.action.PreconditionException");
    imports.add("com.example.border.ontology.action.ValidationException");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.Map");
    imports.add("org.springframework.http.HttpStatus");
    imports.add("org.springframework.http.ResponseEntity");
    imports.add("org.springframework.web.bind.MethodArgumentNotValidException");
    imports.add("org.springframework.web.bind.annotation.ExceptionHandler");
    imports.add("org.springframework.web.bind.annotation.RestControllerAdvice");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 全局异常处理器 —— 把契约层异常统一映射为 HTTP 响应。\n");
    body.append(" *\n");
    body.append(" * <p>同一个错误码在任何入口都映射到同一个 HTTP 状态 —— 错误契约对调用方可预期。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@RestControllerAdvice\n");
    body.append("public class ").append(CLASS_NAME).append(" {\n\n");

    body.append("  /**\n");
    body.append("   * Bean Validation 未通过 —— 返回 400，并点名出错的字段。\n");
    body.append("   *\n");
    body.append("   * <p>消息拼接全部字段错误，因为一次请求可能同时违反多条约束；\n");
    body.append("   * 只报第一条会让调用方反复试错。\n");
    body.append("   */\n");
    body.append("  @ExceptionHandler(MethodArgumentNotValidException.class)\n");
    body.append("  public ResponseEntity<Map<String, Object>> handleBeanValidation(\n");
    body.append("      MethodArgumentNotValidException e) {\n");
    body.append("    StringBuilder message = new StringBuilder(\"参数校验未通过\");\n");
    body.append("    String field = null;\n");
    body.append("    for (var error : e.getBindingResult().getFieldErrors()) {\n");
    body.append("      message.append(\"; \").append(error.getField()).append(\": \")\n");
    body.append("          .append(error.getDefaultMessage());\n");
    body.append("      if (field == null) {\n");
    body.append("        field = error.getField();\n");
    body.append("      }\n");
    body.append("    }\n");
    body.append("    return failure(HttpStatus.BAD_REQUEST, \"INVALID_ARGUMENT\", message.toString(), field);\n");
    body.append("  }\n\n");

    appendHandler(
        body,
        "handleValidation",
        "ValidationException",
        "参数非法（缺参、类型不符、枚举取值非法）",
        "HttpStatus.BAD_REQUEST");

    appendHandler(
        body,
        "handleNotFound",
        "NotFoundException",
        "目标对象不存在",
        "HttpStatus.NOT_FOUND");

    appendHandler(
        body,
        "handlePrecondition",
        "PreconditionException",
        "业务规则未通过",
        "HttpStatus.UNPROCESSABLE_ENTITY");

    appendHandler(
        body,
        "handleBranchUnmatched",
        "BranchUnmatchedException",
        "分支未命中 —— 执行中止且事务已回滚",
        "HttpStatus.UNPROCESSABLE_ENTITY");

    appendHandler(
        body,
        "handleIdempotency",
        "IdempotencyException",
        "幂等键冲突（同键异体）",
        "HttpStatus.CONFLICT");

    // 授权异常有两类错误码（PERMISSION_DENIED 与 RISK_REQUIRES_APPROVAL），单独处理。
    body.append("  /**\n");
    body.append("   * 授权失败 —— 角色无权执行，或 R3 动作要求先经人工审批。\n");
    body.append("   *\n");
    body.append("   * <p>两类授权异常都映射为 403，但错误码不同 —— 调用方据此区分\n");
    body.append("   * 「换个人来做」与「必须走审批通道」。\n");
    body.append("   */\n");
    body.append("  @ExceptionHandler(AuthorizationException.class)\n");
    body.append("  public ResponseEntity<Map<String, Object>> handleAuthorization(\n");
    body.append("      AuthorizationException e) {\n");
    body.append("    return failure(HttpStatus.FORBIDDEN, e.errorCode(), e.getMessage(), null);\n");
    body.append("  }\n\n");

    body.append("  /** 统一失败响应体：错误码 + 说明 + 可选出错字段。 */\n");
    body.append("  private ResponseEntity<Map<String, Object>> failure(\n");
    body.append("      HttpStatus status, String errorCode, String message, String field) {\n");
    body.append("    Map<String, Object> response = new LinkedHashMap<>();\n");
    body.append("    response.put(\"errorCode\", errorCode);\n");
    body.append("    response.put(\"message\", message);\n");
    body.append("    if (field != null) {\n");
    body.append("      response.put(\"field\", field);\n");
    body.append("    }\n");
    body.append("    return ResponseEntity.status(status).body(response);\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  /** 追加一个「同类型异常 → 同 HTTP 状态」的处理器。 */
  private static void appendHandler(
      StringBuilder body, String method, String exceptionType, String what, String status) {
    body.append("  /** ").append(what).append("。 */\n");
    body.append("  @ExceptionHandler(").append(exceptionType).append(".class)\n");
    body.append("  public ResponseEntity<Map<String, Object>> ").append(method).append("(\n");
    body.append("      ").append(exceptionType).append(" e) {\n");
    body.append("    return failure(").append(status).append(", e.errorCode(), e.getMessage(), null);\n");
    body.append("  }\n\n");
  }
}
