package com.example.border.ontology.fn;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.fn.ComputeTaskSlaFunction.SlaResult;
import com.example.border.ontology.fn.ComputeTaskSlaFunction.SlaStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 任务 SLA 计算函数的验证测试。
 *
 * <p>语义（源文档 §21.3.2 的 {@code otp.task.created} payload 里的 {@code due_at}）：
 * 依据 {@code due_at} 与当前时间计算剩余 SLA 分钟数，超时返回约定的超时标记。
 *
 * <p><b>{@code due_at} 缺失或不可解析时必须明确标记</b> —— 静默返回 0 会被误解为「刚好到期」。
 */
class ComputeTaskSlaFunctionTest {

  private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");

  private static ComputeTaskSlaFunction functionAt(Instant now) {
    return new ComputeTaskSlaFunction(
        Clock.fixed(now, ZoneOffset.UTC));
  }

  // ---------- 未超时 ----------

  @Test
  @DisplayName("未超时时返回剩余分钟数")
  void reportsRemainingMinutes() {
    SlaResult result =
        functionAt(NOW)
            .evaluate(Map.of("due_at", "2026-11-05T11:30:00Z"), 120);

    assertThat(result.status()).isEqualTo(SlaStatus.ON_TIME);
    assertThat(result.remainingMinutes()).isEqualTo(90);
    assertThat(result.slaWindowMinutes()).isEqualTo(120);
  }

  @Test
  @DisplayName("剩余时间不足一分钟时向下取整，不返回小数")
  void roundsDownRemainingMinutes() {
    SlaResult result =
        functionAt(NOW).evaluate(Map.of("due_at", "2026-11-05T10:00:59Z"), 120);

    assertThat(result.remainingMinutes()).isEqualTo(0);
    assertThat(result.status()).isEqualTo(SlaStatus.ON_TIME);
  }

  // ---------- 边界：恰好在 due_at ----------

  @Test
  @DisplayName("恰好在 due_at 时刻时剩余 0 分钟且尚未超时")
  void handlesExactDueMoment() {
    SlaResult result =
        functionAt(NOW).evaluate(Map.of("due_at", "2026-11-05T10:00:00Z"), 120);

    assertThat(result.status()).isEqualTo(SlaStatus.ON_TIME);
    assertThat(result.remainingMinutes()).isEqualTo(0);
  }

  // ---------- 已超时 ----------

  @Test
  @DisplayName("已超时时返回约定的超时标记")
  void reportsOverdueMarker() {
    SlaResult result =
        functionAt(NOW).evaluate(Map.of("due_at", "2026-11-05T09:00:00Z"), 120);

    assertThat(result.status()).isEqualTo(SlaStatus.OVERDUE);
    assertThat(result.remainingMinutes()).isEqualTo(ComputeTaskSlaFunction.OVERDUE_MARKER);
    assertThat(result.remainingMinutes()).isNotZero();
  }

  @Test
  @DisplayName("超时后一分钟同样返回超时标记")
  void reportsOverdueMarkerJustAfterDue() {
    SlaResult result =
        functionAt(NOW).evaluate(Map.of("due_at", "2026-11-05T09:59:00Z"), 120);

    assertThat(result.status()).isEqualTo(SlaStatus.OVERDUE);
    assertThat(result.remainingMinutes()).isEqualTo(ComputeTaskSlaFunction.OVERDUE_MARKER);
  }

  // ---------- due_at 缺失或不可解析 ----------

  @Test
  @DisplayName("due_at 缺失时明确标记为无法判定，不静默返回 0")
  void reportsUndeterminedWhenDueAtMissing() {
    SlaResult result = functionAt(NOW).evaluate(Map.of("task_code", "TSK-1"), 120);

    assertThat(result.status()).isEqualTo(SlaStatus.UNDETERMINED);
    assertThat(result.remainingMinutes()).isNull();
    assertThat(result.reason()).contains("due_at");
  }

  @Test
  @DisplayName("due_at 为空串时明确标记为无法判定")
  void reportsUndeterminedWhenDueAtBlank() {
    SlaResult result = functionAt(NOW).evaluate(Map.of("due_at", "   "), 120);

    assertThat(result.status()).isEqualTo(SlaStatus.UNDETERMINED);
    assertThat(result.remainingMinutes()).isNull();
  }

  @Test
  @DisplayName("due_at 不可解析时明确标记为无法判定，并说明原始取值")
  void reportsUndeterminedWhenDueAtUnparseable() {
    SlaResult result =
        functionAt(NOW).evaluate(Map.of("due_at", "不是时间"), 120);

    assertThat(result.status()).isEqualTo(SlaStatus.UNDETERMINED);
    assertThat(result.remainingMinutes()).isNull();
    assertThat(result.reason()).contains("不是时间");
  }

  @Test
  @DisplayName("无法判定时绝不返回 0（0 会被误解为刚好到期）")
  void neverSilentlyReturnsZeroWhenUndetermined() {
    SlaResult missing = functionAt(NOW).evaluate(Map.of(), 120);
    SlaResult broken = functionAt(NOW).evaluate(Map.of("due_at", "2026-13-45"), 120);

    assertThat(missing.remainingMinutes()).isNull();
    assertThat(broken.remainingMinutes()).isNull();
  }

  // ---------- 其他 ----------

  @Test
  @DisplayName("due_at 支持带偏移量的 ISO-8601 写法")
  void acceptsOffsetDateTime() {
    SlaResult result =
        functionAt(NOW).evaluate(Map.of("due_at", "2026-11-05T19:30:00+08:00"), 120);

    assertThat(result.status()).isEqualTo(SlaStatus.ON_TIME);
    assertThat(result.remainingMinutes()).isEqualTo(90);
  }

  @Test
  @DisplayName("窗口分钟数非法时明确标记为无法判定，不静默按默认值继续")
  void rejectsInvalidWindow() {
    SlaResult result =
        functionAt(NOW).evaluate(Map.of("due_at", "2026-11-05T11:00:00Z"), 0);

    assertThat(result.status()).isEqualTo(SlaStatus.UNDETERMINED);
    assertThat(result.remainingMinutes()).isNull();
    assertThat(result.reason()).contains("windowMinutes");
  }
}
