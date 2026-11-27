package com.example.border.ontology.action;

/**
 * 前置条件不满足异常。
 *
 * <p>用于业务规则校验（{@code validation.rules}）不通过。
 * 错误码固定为 {@code PRECONDITION_FAILED}。
 */
public class PreconditionException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 错误码：前置条件不满足。 */
  public static final String ERROR_CODE = "PRECONDITION_FAILED";

  private final String rule;

  public PreconditionException(String message) {
    this(message, null);
  }

  /**
   * @param message 错误说明
   * @param rule 未通过的规则标识；可为 {@code null}
   */
  public PreconditionException(String message, String rule) {
    super(message);
    this.rule = rule;
  }

  /** 错误码，固定为 {@code PRECONDITION_FAILED}。 */
  public String errorCode() {
    return ERROR_CODE;
  }

  /** 未通过的规则标识；无则为 {@code null}。 */
  public String rule() {
    return rule;
  }
}
