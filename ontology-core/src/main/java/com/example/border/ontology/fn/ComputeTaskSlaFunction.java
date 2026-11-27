package com.example.border.ontology.fn;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * 任务 SLA 计算函数（设计文档 §5.7，源文档 §21.3.2 的 {@code otp.task.created} payload）。
 *
 * <p>对应本体声明：
 *
 * <pre>{@code
 * functions:
 *   - id: computeTaskSla
 *     inputs:
 *       - {name: task, type: otp_inspection_task}
 *       - {name: windowMinutes, type: integer, default: 120}
 *     implementation:
 *       language: java
 *       ref: com.example.border.ontology.fn.ComputeTaskSlaFunction
 * }</pre>
 *
 * <p><b>语义</b>：依据任务的 {@code due_at} 与当前时间计算剩余 SLA 分钟数；
 * 已超时返回约定的超时标记。
 *
 * <p><b>边界约定</b>（刻意区分，避免歧义）：
 *
 * <ul>
 *   <li>未超时且剩余时间 ≥ 0 —— {@link SlaStatus#ON_TIME}，{@code remainingMinutes} 为剩余分钟数（向下取整）。
 *   <li>恰好在 {@code due_at} 时刻 —— 剩余 0 分钟，<b>仍算未超时</b>（{@link SlaStatus#ON_TIME}）。
 *       超时以「严格晚于 due_at」为准。
 *   <li>已超时（严格晚于 {@code due_at}）—— {@link SlaStatus#OVERDUE}，
 *       {@code remainingMinutes} 为 {@link SlaResult#OVERDUE_MARKER}（约定的超时标记，值为 {@code -1}）。
 *   <li>{@code due_at} 缺失、为空白或不可解析 —— {@link SlaStatus#UNDETERMINED}，
 *       {@code remainingMinutes} 为 {@code null}，<b>不返回 0</b>。
 *       0 会被下游误解为「刚好到期」，从而把一个无法判定的任务误报为按时完成或刚刚逾期。
 * </ul>
 *
 * <p><b>依赖边界</b>：本类不依赖任何求值器（如阶段 7 的 {@code ValueResolver}），
 * 只接收已求值好的任务状态 Map；由调用方负责把本体里的 {@code ValueExpr} 求值后再传入。
 */
public final class ComputeTaskSlaFunction {

  /** 默认 SLA 窗口（分钟），对应本体声明的 {@code windowMinutes} 默认值。 */
  public static final int DEFAULT_WINDOW_MINUTES = 120;

  /**
   * SLA 判定状态。
   *
   * <p>{@link #UNDETERMINED} 表示「输入不足以判定」，<b>不等于刚好到期</b>。
   */
  public enum SlaStatus {
    /** 未超时。 */
    ON_TIME,
    /** 已超时。 */
    OVERDUE,
    /** 无法判定（如 {@code due_at} 缺失或不可解析）。 */
    UNDETERMINED
  }

  /**
   * SLA 计算结果。
   *
   * @param status 判定状态
   * @param remainingMinutes 剩余 SLA 分钟数；超时为 {@link #OVERDUE_MARKER}；无法判定为 {@code null}
   * @param slaWindowMinutes 本次计算使用的 SLA 窗口长度（分钟）
   * @param dueAt 解析后的到期时刻；无法判定时为 {@code null}
   * @param reason 判定理由（人类可读）
   */
  public record SlaResult(
      SlaStatus status, Integer remainingMinutes, int slaWindowMinutes, Instant dueAt, String reason) {}

  /** 约定的超时标记：剩余分钟数为该值即表示已超时。 */
  public static final int OVERDUE_MARKER = -1;

  private final Clock clock;

  /** 使用系统时钟。 */
  public ComputeTaskSlaFunction() {
    this(Clock.systemUTC());
  }

  /**
   * 使用给定时钟（便于测试与回放）。
   *
   * @param clock 时钟；{@code null} 时回落为系统 UTC 时钟
   */
  public ComputeTaskSlaFunction(Clock clock) {
    this.clock = clock == null ? Clock.systemUTC() : clock;
  }

  /**
   * 计算任务的剩余 SLA。
   *
   * @param taskState 任务当前状态（属性名 → 值），须含 {@code due_at}
   * @param windowMinutes SLA 窗口长度（分钟），须为正数
   * @return SLA 计算结果
   */
  public SlaResult evaluate(Map<String, Object> taskState, int windowMinutes) {
    if (windowMinutes <= 0) {
      return new SlaResult(
          SlaStatus.UNDETERMINED,
          null,
          windowMinutes,
          null,
          "windowMinutes 必须为正数，实际为 " + windowMinutes);
    }

    Object rawDueAt = taskState == null ? null : taskState.get("due_at");
    if (rawDueAt == null) {
      return new SlaResult(
          SlaStatus.UNDETERMINED,
          null,
          windowMinutes,
          null,
          "due_at 缺失，无法计算剩余 SLA");
    }
    if (rawDueAt instanceof Instant instant) {
      return compute(instant, windowMinutes);
    }
    String text = String.valueOf(rawDueAt).trim();
    if (text.isEmpty()) {
      return new SlaResult(
          SlaStatus.UNDETERMINED,
          null,
          windowMinutes,
          null,
          "due_at 为空白，无法计算剩余 SLA");
    }
    Instant dueAt;
    try {
      dueAt = parseInstant(text);
    } catch (DateTimeParseException e) {
      return new SlaResult(
          SlaStatus.UNDETERMINED,
          null,
          windowMinutes,
          null,
          "due_at 不可解析（原始取值 \"" + text + "\"），无法计算剩余 SLA");
    }
    return compute(dueAt, windowMinutes);
  }

  /**
   * 用默认窗口（{@value #DEFAULT_WINDOW_MINUTES} 分钟）计算任务的剩余 SLA。
   *
   * @param taskState 任务当前状态
   * @return SLA 计算结果
   */
  public SlaResult evaluate(Map<String, Object> taskState) {
    return evaluate(taskState, DEFAULT_WINDOW_MINUTES);
  }

  private SlaResult compute(Instant dueAt, int windowMinutes) {
    Instant now = clock.instant();
    long remainingSeconds = Duration.between(now, dueAt).getSeconds();
    if (remainingSeconds < 0) {
      return new SlaResult(
          SlaStatus.OVERDUE,
          OVERDUE_MARKER,
          windowMinutes,
          dueAt,
          "已超时：当前时刻晚于 due_at（超时 "
              + (-remainingSeconds / 60)
              + " 分钟以上）");
    }
    // 剩余不足一分钟时向下取整为 0；恰好在 due_at 时刻同样是 0 分钟且不算超时。
    int remainingMinutes = (int) Math.floorDiv(remainingSeconds, 60L);
    return new SlaResult(
        SlaStatus.ON_TIME,
        remainingMinutes,
        windowMinutes,
        dueAt,
        "未超时：剩余 " + remainingMinutes + " 分钟");
  }

  /**
   * 解析 {@code due_at}。
   *
   * <p>接受 ISO-8601 的带偏移量写法（{@code 2026-11-05T19:30:00+08:00}）与
   * {@code Z} 结尾的 UTC 写法；不接受无时区的本地时间 —— 无时区的时间无法与当前时刻比较，
   * 猜测时区会得到错误答案。
   *
   * @param text 时间文本
   * @return 解析后的时刻
   * @throws DateTimeParseException 文本不可解析时抛出
   */
  private static Instant parseInstant(String text) {
    return OffsetDateTime.parse(text).toInstant();
  }
}
