package com.example.border.app.ontology;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 本体工作台的异常处理。
 *
 * <p>与生成物里的 {@code GlobalExceptionHandler} 分开 —— 生成物会被下次生成覆盖，
 * 手写代码不能放在那儿。
 *
 * <p>它只处理本体工作台自己的异常；契约层的异常仍由生成物的处理器接管
 * （生成物的处理器是 {@code @RestControllerAdvice}，按异常类型匹配，两者不冲突）。
 */
@RestControllerAdvice(assignableTypes = OntologyController.class)
public class OntologyExceptionHandler {

  /** 本体加载失败 —— 通常是文件本身有问题。 */
  @ExceptionHandler(OntologyLoadException.class)
  public ResponseEntity<Map<String, Object>> handleLoad(OntologyLoadException e) {
    return failure(HttpStatus.UNPROCESSABLE_ENTITY, "ONTOLOGY_LOAD_FAILED", e.getMessage());
  }

  /** 生成失败。 */
  @ExceptionHandler(OntologyGenerationException.class)
  public ResponseEntity<Map<String, Object>> handleGeneration(OntologyGenerationException e) {
    return failure(HttpStatus.UNPROCESSABLE_ENTITY, "ONTOLOGY_GENERATION_FAILED", e.getMessage());
  }

  /** 路径非法（越界、空路径）。 */
  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException e) {
    return failure(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", e.getMessage());
  }

  private ResponseEntity<Map<String, Object>> failure(
      HttpStatus status, String errorCode, String message) {
    Map<String, Object> response = new LinkedHashMap<>();
    response.put("errorCode", errorCode);
    response.put("message", message == null ? "未知错误" : message);
    return ResponseEntity.status(status).body(response);
  }
}
