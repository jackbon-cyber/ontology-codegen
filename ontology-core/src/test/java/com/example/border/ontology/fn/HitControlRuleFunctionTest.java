package com.example.border.ontology.fn;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.fn.HitControlRuleFunction.HitControlResult;
import com.example.border.ontology.fn.HitControlRuleFunction.Request;
import com.example.border.ontology.fn.HitControlRuleFunction.RuleExpression;
import com.example.border.ontology.fn.HitControlRuleFunction.TrackSample;
import com.example.border.ontology.fn.HitControlRuleFunction.Verdict;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.PropertyDef;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 布控命中判定函数的验证测试。
 *
 * <p>被测语义（设计文档 §5.7 / 源文档 §6.3）：
 * {@code join(vessel_id) → time_window_filter(last_Nmin) → sequence_rolling(停泊时长均值) → rule_match(规则表达式)}。
 *
 * <p>阶段 1 没有规则表达式文本（由阶段 2 的 RAG 提供），因此最后一步只能返回「无法判定」，
 * <b>不得静默返回未命中</b> —— 布控漏报是治理级问题。
 */
class HitControlRuleFunctionTest {

  private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");

  private static final ObjectTypeDef VESSEL_TYPE =
      new ObjectTypeDef(
          "otp_vessel",
          "船舶",
          null,
          "港口边检",
          List.of("vessel_id"),
          List.of(
              new PropertyDef(
                  "vessel_id", "string", true, "船舶 MMSI 或呼号", List.of(), null, false, false,
                  "object-types/vessel.yaml")),
          null,
          Map.of(),
          false,
          null,
          "object-types/vessel.yaml");

  private static final ObjectTypeDef ORDER_TYPE =
      new ObjectTypeDef(
          "otp_control_order",
          "布控指令",
          null,
          "港口边检",
          List.of("order_code", "vessel_id"),
          List.of(
              new PropertyDef(
                  "order_code", "string", true, "指令编号", List.of(), null, false, false,
                  "object-types/control-order.yaml"),
              new PropertyDef(
                  "vessel_id", "string", true, "目标船舶标识", List.of(), null, false, false,
                  "object-types/control-order.yaml")),
          null,
          Map.of(),
          false,
          null,
          "object-types/control-order.yaml");

  private static Map<String, Object> vesselState(String vesselId) {
    return Map.of("vessel_id", vesselId, "vessel_name", "海丰8号");
  }

  private static Map<String, Object> orderState(String orderCode, String vesselId) {
    return Map.of("order_code", orderCode, "vessel_id", vesselId);
  }

  /** 构造一次请求：默认窗口 120 分钟、两条窗口内轨迹（停泊 100 分钟）。 */
  private static Request request(
      String vesselId,
      String orderVesselId,
      List<TrackSample> tracks,
      RuleExpression rule,
      int windowMinutes) {
    return new Request(
        VESSEL_TYPE,
        ORDER_TYPE,
        vesselState(vesselId),
        orderState("CO-2026-0001", orderVesselId),
        tracks,
        windowMinutes,
        NOW,
        rule);
  }

  private static TrackSample track(int minutesAgo, double berthingMinutes) {
    return new TrackSample(NOW.minusSeconds(minutesAgo * 60L), berthingMinutes);
  }

  // ---------- 第 1 步：join(vessel_id) —— 关联范围 ----------

  @Test
  @DisplayName("目标船舶不在布控指令关联范围内时判定为未命中")
  void reportsMissWhenVesselOutOfScope() {
    Request request =
        request(
            "VESSEL-1",
            "VESSEL-2",
            List.of(track(10, 100.0)),
            new RuleExpression("berthing_minutes >= 60", 60.0),
            120);

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.MISS);
    assertThat(result.reason()).contains("关联范围");
  }

  @Test
  @DisplayName("船舶身份键缺失导致关联范围无法判定时返回无法判定，而不是未命中")
  void reportsIndeterminateWhenVesselIdentityMissing() {
    Request request =
        new Request(
            VESSEL_TYPE,
            ORDER_TYPE,
            Map.of(),
            orderState("CO-2026-0001", "VESSEL-1"),
            List.of(track(10, 100.0)),
            120,
            NOW,
            new RuleExpression("berthing_minutes >= 60", 60.0));

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.INDETERMINATE);
    assertThat(result.verdict()).isNotEqualTo(Verdict.MISS);
  }

  // ---------- 第 3 步：sequence_rolling(停泊时长均值) ----------

  @Test
  @DisplayName("停泊时长均值低于布控阈值时判定为未命中")
  void reportsMissWhenAverageBelowThreshold() {
    Request request =
        request(
            "VESSEL-1",
            "VESSEL-1",
            List.of(track(10, 30.0), track(20, 50.0)),
            new RuleExpression("berthing_minutes >= 60", 60.0),
            120);

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.MISS);
    assertThat(result.reason()).contains("低于");
  }

  @Test
  @DisplayName("停泊时长均值达到布控阈值时判定为命中")
  void reportsHitWhenAverageReachesThreshold() {
    Request request =
        request(
            "VESSEL-1",
            "VESSEL-1",
            List.of(track(10, 100.0)),
            new RuleExpression("berthing_minutes >= 60", 60.0),
            120);

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.HIT);
  }

  @Test
  @DisplayName("停泊时长均值恰好等于布控阈值时判定为命中（闭区间下界）")
  void reportsHitWhenAverageEqualsThreshold() {
    Request request =
        request(
            "VESSEL-1",
            "VESSEL-1",
            List.of(track(10, 60.0)),
            new RuleExpression("berthing_minutes >= 60", 60.0),
            120);

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.HIT);
  }

  @Test
  @DisplayName("时间窗口外的轨迹不参与停泊时长均值计算")
  void excludesTracksOutsideWindow() {
    // 窗口内只有 30 分钟与 50 分钟两条轨迹（均值 40 < 60），窗口外的 1000 分钟轨迹被过滤掉。
    Request request =
        request(
            "VESSEL-1",
            "VESSEL-1",
            List.of(track(10, 30.0), track(20, 50.0), track(200, 1000.0)),
            new RuleExpression("berthing_minutes >= 60", 60.0),
            120);

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.MISS);
  }

  @Test
  @DisplayName("窗口内没有任何轨迹时返回无法判定，而不是未命中")
  void reportsIndeterminateWhenNoTracksInWindow() {
    Request request =
        request(
            "VESSEL-1",
            "VESSEL-1",
            List.of(track(200, 1000.0)),
            new RuleExpression("berthing_minutes >= 60", 60.0),
            120);

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.INDETERMINATE);
  }

  // ---------- 第 4 步：rule_match —— 阶段 1 的扩展点 ----------

  @Test
  @DisplayName("规则表达式缺失时返回无法判定，绝不静默返回未命中")
  void reportsIndeterminateWhenRuleExpressionMissing() {
    Request request =
        request(
            "VESSEL-1",
            "VESSEL-1",
            List.of(track(10, 100.0)),
            null,
            120);

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.INDETERMINATE);
    assertThat(result.verdict()).isNotEqualTo(Verdict.MISS);
    assertThat(result.reason()).contains("规则表达式");
  }

  @Test
  @DisplayName("规则表达式只有阶段 2 的文本、没有阶段 1 可判定的谓词时返回无法判定")
  void reportsIndeterminateWhenRuleExpressionHasNoSupportedPredicate() {
    Request request =
        request(
            "VESSEL-1",
            "VESSEL-1",
            List.of(track(10, 100.0)),
            new RuleExpression("berthing_minutes >= 60 and cargo_type in ('煤炭','矿石')", null),
            120);

    HitControlResult result = new HitControlRuleFunction().evaluate(request);

    assertThat(result.verdict()).isEqualTo(Verdict.INDETERMINATE);
  }

  @Test
  @DisplayName("阶段 1 的规则匹配扩展点返回明确结果而不是假值")
  void exposesNamedRuleMatchExtensionPoint() {
    RuleExpression missing = null;

    HitControlRuleFunction.RuleMatch match =
        new HitControlRuleFunction().matchRuleExpression(missing, 100.0);

    assertThat(match.verdict()).isEqualTo(Verdict.INDETERMINATE);
    assertThat(match.reason()).isNotBlank();
  }
}
