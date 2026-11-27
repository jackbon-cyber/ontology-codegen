package com.example.border.app.ontology;

/**
 * 本体加载或操作失败。
 *
 * <p>与契约层的 {@code LoadException} 分开：前者是「本体文件本身有问题」，
 * 后者是「平台的本体工作台用不了」。两者对使用者的建议动作不同。
 */
public class OntologyLoadException extends RuntimeException {

  public OntologyLoadException(String message) {
    super(message);
  }

  public OntologyLoadException(String message, Throwable cause) {
    super(message, cause);
  }
}
