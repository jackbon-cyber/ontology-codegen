package com.example.border.ontology.action;

/**
 * 参数校验异常。
 *
 * <p>用于两类场景：Action 入参不满足声明（缺参、类型不符、枚举取值非法），
 * 以及值表达式/受限表达式无法求值。错误码固定为 {@code INVALID_ARGUMENT}。
 */
public class ValidationException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 错误码：参数非法。 */
  public static final String ERROR_CODE = "INVALID_ARGUMENT";

  private final String field;

  public ValidationException(String message) {
    this(message, null);
  }

  /**
   * @param message 错误说明
   * @param field 出错的参数名或路径；可为 {@code null}
   */
  public ValidationException(String message, String field) {
    super(message);
    this.field = field;
  }

  /** 错误码，固定为 {@code INVALID_ARGUMENT}。 */
  public String errorCode() {
    return ERROR_CODE;
  }

  /** 出错的参数名或路径；无则为 {@code null}。 */
  public String field() {
    return field;
  }
}
