package com.example.border.ontology.action;

/**
 * 幂等冲突异常。
 *
 * <p>同一幂等键提交了不同的请求体时抛出。
 * 错误码固定为 {@code IDEMPOTENCY_MISMATCH}。
 */
public class IdempotencyException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  /** 错误码：同键异体。 */
  public static final String ERROR_CODE = "IDEMPOTENCY_MISMATCH";

  private final String idempotencyKey;

  public IdempotencyException(String message, String idempotencyKey) {
    super(message);
    this.idempotencyKey = idempotencyKey;
  }

  /** 错误码，固定为 {@code IDEMPOTENCY_MISMATCH}。 */
  public String errorCode() {
    return ERROR_CODE;
  }

  /** 冲突的幂等键。 */
  public String idempotencyKey() {
    return idempotencyKey;
  }
}
