package com.example.border.ontology.action;

/**
 * 权限不足异常。
 *
 * <p>错误码有两个：一般越权为 {@code PERMISSION_DENIED}；
 * R3 动作直调（必须人工审批）为 {@code RISK_REQUIRES_APPROVAL}。
 *
 * <p>R3 之所以要单独的错误码：调用方需要区分「这个角色没这个动作的权限」与
 * 「这个动作风险等级太高，只能走审批通道」，两者的处置路径完全不同。
 */
public class AuthorizationException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 错误码：权限不足。 */
  public static final String ERROR_CODE = "PERMISSION_DENIED";

  /** 错误码：R3 动作必须人工审批。 */
  public static final String RISK_ERROR_CODE = "RISK_REQUIRES_APPROVAL";

  private final String errorCode;

  public AuthorizationException(String message) {
    this(message, ERROR_CODE);
  }

  /**
   * @param message 错误说明
   * @param errorCode 错误码；取 {@link #ERROR_CODE} 或 {@link #RISK_ERROR_CODE}
   */
  public AuthorizationException(String message, String errorCode) {
    super(message);
    this.errorCode = errorCode;
  }

  /**
   * R3 动作被直调拒绝。
   *
   * @param message 错误说明
   * @return 带 {@code RISK_REQUIRES_APPROVAL} 错误码的异常
   */
  public static AuthorizationException riskRequiresApproval(String message) {
    return new AuthorizationException(message, RISK_ERROR_CODE);
  }

  /** 错误码。 */
  public String errorCode() {
    return errorCode;
  }
}
