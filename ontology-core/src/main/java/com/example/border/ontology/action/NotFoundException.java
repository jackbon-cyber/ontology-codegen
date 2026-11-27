package com.example.border.ontology.action;

/**
 * 目标对象不存在异常。
 *
 * <p>错误码固定为 {@code NOT_FOUND}。
 */
public class NotFoundException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 错误码：对象不存在。 */
  public static final String ERROR_CODE = "NOT_FOUND";

  public NotFoundException(String message) {
    super(message);
  }

  /** 错误码，固定为 {@code NOT_FOUND}。 */
  public String errorCode() {
    return ERROR_CODE;
  }
}
