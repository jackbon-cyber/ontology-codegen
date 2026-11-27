package com.example.border.ontology.dryrun;

/**
 * 试运行（dry-run）的一条检查结论。
 *
 * <p><b>它为什么存在</b>：智能体在真正触发一个动作之前，必须先知道
 * 「这个动作现在能不能执行」。答案不是一句话 —— 它由若干道关卡共同决定：
 * 参数齐不齐、目标在不在、规则过不过、角色有没有权、R3 要不要审批、
 * 幂等键给没给。任何一道不过，这个动作就不能执行。
 *
 * <p><b>为什么要逐条列出而不是只给一个布尔值</b>：
 * 一个 {@code false} 对智能体没有用 —— 它不知道该改参数、该换目标、
 * 还是该去申请审批。逐条列出，智能体才能据此调整自己的下一步。
 *
 * @param stage 关卡名（见本类的 {@code STAGE_*} 常量）
 * @param passed 该关卡是否通过
 * @param code 失败时的错误码（通过时为 {@code null}）
 * @param message 人可读的结论
 */
public record DryRunFinding(String stage, boolean passed, String code, String message) {

  /** 关卡：参数校验。 */
  public static final String STAGE_PARAMETER = "PARAMETER";

  /** 关卡：目标加载。 */
  public static final String STAGE_TARGET = "TARGET";

  /** 关卡：业务规则。 */
  public static final String STAGE_RULE = "RULE";

  /** 关卡：角色授权。 */
  public static final String STAGE_AUTHORIZATION = "AUTHORIZATION";

  /** 关卡：R3 风险闸门。 */
  public static final String STAGE_RISK_GATE = "RISK_GATE";

  /** 关卡：幂等键。 */
  public static final String STAGE_IDEMPOTENCY = "IDEMPOTENCY";

  /** 关卡：副作用求值。 */
  public static final String STAGE_EFFECT = "EFFECT";

  /** 关卡：分支路由。 */
  public static final String STAGE_BRANCH = "BRANCH";

  /** 构造一条通过的结论。 */
  public static DryRunFinding passed(String stage, String message) {
    return new DryRunFinding(stage, true, null, message);
  }

  /** 构造一条失败的结论。 */
  public static DryRunFinding failed(String stage, String code, String message) {
    return new DryRunFinding(stage, false, code, message);
  }
}
