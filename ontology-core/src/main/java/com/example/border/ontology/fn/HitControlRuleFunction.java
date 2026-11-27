package com.example.border.ontology.fn;

import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.PropertyDef;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 布控命中判定函数（设计文档 §5.7，源文档 §6.3 布控命中模型）。
 *
 * <p>对应本体声明：
 *
 * <pre>{@code
 * functions:
 *   - id: hitControlRule
 *     inputs:
 *       - {name: vessel, type: otp_vessel}
 *       - {name: controlOrder, type: otp_control_order}
 *       - {name: windowMinutes, type: integer, default: 120}
 *     implementation:
 *       language: java
 *       ref: com.example.border.ontology.fn.HitControlRuleFunction
 * }</pre>
 *
 * <p><b>执行流水线</b>（每一步对应源文档 §6.3 的一个算子）：
 *
 * <ol>
 *   <li>{@code join(vessel_id)} —— 用目标船舶的身份键与布控指令上的关联字段做等值关联。
 *   <li>{@code time_window_filter(last_Nmin)} —— 只保留观测时刻落在 {@code [now - windowMinutes, now]} 内的轨迹。
 *   <li>{@code sequence_rolling(停泊时长均值)} —— 对窗口内轨迹的停泊时长取算术平均。
 *   <li>{@code rule_match(布控规则表达式)} —— 见下方「阶段 2 扩展点」。
 * </ol>
 *
 * <p><b>阶段 2 扩展点（规则表达式匹配）</b>：规则表达式的文本由阶段 2 的 RAG 提供，
 * 阶段 1 没有规则文本，因此本类<b>不内置任何规则</b>。规则匹配这一步由
 * {@link #matchRuleExpression(RuleExpression, double)} 承担 —— 它是<b>有名字的扩展点</b>：
 *
 * <ul>
 *   <li>当调用方传入的 {@link RuleExpression} 带有阶段 1 可判定的数值谓词
 *       （{@link RuleExpression#thresholdMinutes()}，即「停泊时长均值 ≥ 阈值」）时，
 *       本方法可判定，返回 {@link Verdict#HIT} 或 {@link Verdict#MISS}。
 *   <li>当规则表达式缺失、只有阶段 2 的自由文本、或谓词超出阶段 1 可判定范围时，
 *       本方法返回 {@link Verdict#INDETERMINATE} —— <b>绝不返回 {@link Verdict#MISS}</b>。
 * </ul>
 *
 * <p>阶段 2 接入方式：RAG 解析出规则表达式后，把其中的数值谓词填入
 * {@link RuleExpression#thresholdMinutes()}，并把自由文本留在 {@link RuleExpression#expression()}；
 * 若 RAG 能提供更完整的谓词集合，则扩展 {@link RuleExpression} 与
 * {@link #matchRuleExpression(RuleExpression, double)} 的判定分支即可，
 * 本类的其余三个算子（关联 / 窗口 / 均值）无需改动。
 *
 * <p><b>「无法判定」是治理级语义</b>：布控命中判定一旦被误判为未命中，会造成布控漏报。
 * 因此任何「输入不足以判定」的情形（身份键缺失、窗口内无轨迹、规则表达式缺失）
 * 一律返回 {@link Verdict#INDETERMINATE}，由调用方决定是转人工还是挂起，<b>不得静默降级为未命中</b>。
 *
 * <p><b>依赖边界</b>：本类不依赖任何求值器（如阶段 7 的 {@code ValueResolver}），
 * 只接收已求值好的具体类型入参（对象类型定义 + 状态 Map + 轨迹列表），
 * 由调用方负责把本体里的 {@code ValueExpr} 求值后再传入。
 */
public final class HitControlRuleFunction {

  /** 默认时间窗口（分钟），对应本体声明的 {@code windowMinutes} 默认值。 */
  public static final int DEFAULT_WINDOW_MINUTES = 120;

  /**
   * 判定结果。
   *
   * <p>{@link Verdict#INDETERMINATE} 表示「输入不足以判定」，<b>不等于未命中</b>。
   */
  public enum Verdict {
    /** 命中布控。 */
    HIT,
    /** 未命中布控（可判定地不满足条件）。 */
    MISS,
    /** 无法判定 —— 需要人工介入或补充数据，不得当作未命中。 */
    INDETERMINATE
  }

  /**
   * 一次布控判定所需的数据。
   *
   * @param vesselType 目标船舶的对象类型定义（用于定位身份键）
   * @param controlOrderType 布控指令的对象类型定义
   * @param vesselState 目标船舶当前状态（属性名 → 值）
   * @param controlOrderState 布控指令当前状态（属性名 → 值）
   * @param tracks 船舶轨迹采样点
   * @param windowMinutes 时间窗口长度（分钟），须为正数
   * @param now 判定基准时刻（调用方注入，便于测试与回放）
   * @param ruleExpression 布控规则表达式；阶段 1 可为 {@code null}（表示规则尚未由 RAG 提供）
   */
  public record Request(
      ObjectTypeDef vesselType,
      ObjectTypeDef controlOrderType,
      Map<String, Object> vesselState,
      Map<String, Object> controlOrderState,
      List<TrackSample> tracks,
      int windowMinutes,
      Instant now,
      RuleExpression ruleExpression) {

    /** 防御性拷贝：状态 Map 与轨迹列表不接受 {@code null}。 */
    public Request {
      vesselState =
          vesselState == null
              ? Map.of()
              : Collections.unmodifiableMap(new LinkedHashMap<>(vesselState));
      controlOrderState =
          controlOrderState == null
              ? Map.of()
              : Collections.unmodifiableMap(new LinkedHashMap<>(controlOrderState));
      tracks = tracks == null ? List.of() : List.copyOf(tracks);
      now = now == null ? Instant.now() : now;
    }
  }

  /**
   * 一次轨迹采样。
   *
   * @param observedAt 观测时刻
   * @param berthingMinutes 该采样点对应的停泊时长（分钟）
   */
  public record TrackSample(Instant observedAt, double berthingMinutes) {}

  /**
   * 布控规则表达式。
   *
   * @param expression 规则文本；阶段 2 由 RAG 提供，阶段 1 可以为空串或 {@code null}
   * @param thresholdMinutes 阶段 1 可判定的数值谓词「停泊时长均值 ≥ 阈值（分钟）」；
   *     为 {@code null} 表示规则尚未解析出该谓词
   */
  public record RuleExpression(String expression, Double thresholdMinutes) {

    /** 规则是否带阶段 1 可判定的数值谓词。 */
    public boolean hasSupportedPredicate() {
      return thresholdMinutes != null && !thresholdMinutes.isNaN();
    }
  }

  /**
   * 规则匹配的结果。
   *
   * @param verdict 判定结果
   * @param reason 判定理由（人类可读）
   */
  public record RuleMatch(Verdict verdict, String reason) {}

  /**
   * 布控命中判定的完整结果。
   *
   * @param verdict 判定结果
   * @param reason 判定理由（人类可读）
   * @param averageBerthingMinutes 窗口内停泊时长均值；无法判定时为 {@code null}
   * @param thresholdMinutes 本次比较用的阈值；无法判定时为 {@code null}
   * @param samplesInWindow 参与均值计算的轨迹点数
   * @param ruleExpressionText 本次判定所用的规则文本（可能为空）
   */
  public record HitControlResult(
      Verdict verdict,
      String reason,
      Double averageBerthingMinutes,
      Double thresholdMinutes,
      int samplesInWindow,
      String ruleExpressionText) {}

  /**
   * 执行布控命中判定。
   *
   * @param request 判定输入
   * @return 判定结果；输入不足以判定时返回 {@link Verdict#INDETERMINATE}
   */
  public HitControlResult evaluate(Request request) {
    if (request == null) {
      throw new IllegalArgumentException("request 不能为 null");
    }

    // 算子 1：join(vessel_id) —— 目标船舶必须在布控指令的关联范围内。
    String vesselKeyName = joinKey(request);
    if (vesselKeyName == null) {
      return indeterminate(
          "船舶与布控指令之间没有可用的关联键，无法执行 join(vessel_id)", null, null, 0, request);
    }
    String vesselId = stringValue(request.vesselState(), vesselKeyName);
    if (vesselId == null) {
      return indeterminate(
          "目标船舶缺少身份键 " + vesselKeyName + "，无法确定布控关联范围",
          null,
          null,
          0,
          request);
    }
    String orderVesselId = stringValue(request.controlOrderState(), vesselKeyName);
    if (orderVesselId == null) {
      return indeterminate(
          "布控指令缺少关联字段 " + vesselKeyName + "，无法确定布控关联范围",
          null,
          null,
          0,
          request);
    }
    if (!vesselId.equals(orderVesselId)) {
      return new HitControlResult(
          Verdict.MISS,
          "目标船舶 " + vesselId + " 不在布控指令关联范围（指令关联 " + orderVesselId + "）内",
          null,
          null,
          0,
          ruleText(request));
    }

    // 算子 2：time_window_filter(last_Nmin)
    int windowMinutes = request.windowMinutes();
    if (windowMinutes <= 0) {
      return indeterminate(
          "windowMinutes 必须为正数，实际为 " + windowMinutes, null, null, 0, request);
    }
    Instant windowStart = request.now().minus(Duration.ofMinutes(windowMinutes));
    List<TrackSample> inWindow = new ArrayList<>();
    for (TrackSample track : request.tracks()) {
      if (track.observedAt() == null) {
        return indeterminate(
            "存在没有观测时刻的轨迹采样点，无法执行 time_window_filter", null, null, 0, request);
      }
      if (!track.observedAt().isBefore(windowStart) && !track.observedAt().isAfter(request.now())) {
        inWindow.add(track);
      }
    }

    // 算子 3：sequence_rolling(停泊时长均值)
    if (inWindow.isEmpty()) {
      return indeterminate(
          "最近 " + windowMinutes + " 分钟内没有轨迹采样点，无法计算停泊时长均值",
          null,
          null,
          0,
          request);
    }
    double sum = 0.0d;
    for (TrackSample track : inWindow) {
      sum += track.berthingMinutes();
    }
    double average = sum / inWindow.size();

    // 算子 4：rule_match —— 阶段 1 的扩展点
    RuleMatch match = matchRuleExpression(request.ruleExpression(), average);
    Double threshold =
        request.ruleExpression() == null ? null : request.ruleExpression().thresholdMinutes();
    return new HitControlResult(
        match.verdict(),
        match.reason(),
        average,
        threshold,
        inWindow.size(),
        ruleText(request));
  }

  /**
   * 规则表达式匹配 —— <b>阶段 2 扩展点</b>。
   *
   * <p>本方法名是刻意给出的：它就是「规则表达式匹配」这一算子的落点。
   * 阶段 1 没有规则文本（规则由阶段 2 的 RAG 提供），因此本实现只处理
   * 「停泊时长均值 ≥ 阈值」这一个可判定的数值谓词；其余情形一律返回
   * {@link Verdict#INDETERMINATE}。
   *
   * <p>阶段 2 接入方式：RAG 解析规则表达式后，把数值谓词填入
   * {@link RuleExpression#thresholdMinutes()}，自由文本填入 {@link RuleExpression#expression()}；
   * 若 RAG 能提供更多谓词，则在本方法内扩展判定分支，
   * 并保持「无法判定时不返回 MISS」的约定。
   *
   * @param rule 规则表达式，可为 {@code null}
   * @param averageBerthingMinutes 窗口内停泊时长均值（分钟）
   * @return 规则匹配结果
   */
  public RuleMatch matchRuleExpression(RuleExpression rule, double averageBerthingMinutes) {
    if (rule == null) {
      return new RuleMatch(
          Verdict.INDETERMINATE,
          "布控规则表达式缺失：规则由阶段 2 的 RAG 提供，阶段 1 无法判定是否命中");
    }
    if (!rule.hasSupportedPredicate()) {
      return new RuleMatch(
          Verdict.INDETERMINATE,
          "布控规则表达式 "
              + quote(rule.expression())
              + " 未包含阶段 1 可判定的数值谓词（停泊时长均值阈值），无法判定是否命中");
    }
    double threshold = rule.thresholdMinutes();
    if (averageBerthingMinutes >= threshold) {
      return new RuleMatch(
          Verdict.HIT,
          "停泊时长均值 " + format(averageBerthingMinutes) + " 分钟达到布控阈值 "
              + format(threshold) + " 分钟");
    }
    return new RuleMatch(
        Verdict.MISS,
        "停泊时长均值 " + format(averageBerthingMinutes) + " 分钟低于布控阈值 "
            + format(threshold) + " 分钟");
  }

  // ------------------------------------------------------------------
  // 内部工具
  // ------------------------------------------------------------------

  private HitControlResult indeterminate(
      String reason, Double average, Double threshold, int samples, Request request) {
    return new HitControlResult(
        Verdict.INDETERMINATE, reason, average, threshold, samples, ruleText(request));
  }

  private static String ruleText(Request request) {
    if (request.ruleExpression() == null) {
      return null;
    }
    return request.ruleExpression().expression();
  }

  /**
   * 选出 join(vessel_id) 使用的关联键。
   *
   * <p>优先取「船舶身份键 ∩ 布控指令身份键」中的第一个（布控指令的身份键含 {@code order_code} 与
   * {@code vessel_id}，交集即 {@code vessel_id}）；交集为空时，退而取「船舶身份键中同时是布控指令属性名」
   * 的第一个；再不行返回 {@code null}（无法执行关联，判定为无法判定）。
   */
  private static String joinKey(Request request) {
    ObjectTypeDef vesselType = request.vesselType();
    ObjectTypeDef orderType = request.controlOrderType();
    if (vesselType == null || orderType == null) {
      return null;
    }
    for (String vesselKey : vesselType.identityKeys()) {
      if (vesselKey == null || vesselKey.isBlank()) {
        continue;
      }
      if (orderType.identityKeys().contains(vesselKey)
          || hasProperty(orderType, vesselKey)) {
        return vesselKey;
      }
    }
    return null;
  }

  /** 对象类型是否声明了某个属性。 */
  private static boolean hasProperty(ObjectTypeDef objectType, String name) {
    for (PropertyDef property : objectType.properties()) {
      if (name.equals(property.name())) {
        return true;
      }
    }
    return false;
  }

  /** 从状态 Map 里取非空字符串值；不存在或为空白时返回 {@code null}。 */
  private static String stringValue(Map<String, Object> state, String key) {
    if (state == null || key == null) {
      return null;
    }
    Object value = state.get(key);
    if (value == null) {
      return null;
    }
    String text = String.valueOf(value).trim();
    return text.isEmpty() ? null : text;
  }

  private static String quote(String text) {
    return text == null || text.isBlank() ? "(空)" : "\"" + text + "\"";
  }

  private static String format(double value) {
    if (value == Math.floor(value) && !Double.isInfinite(value)) {
      return String.valueOf((long) value);
    }
    return String.valueOf(value);
  }
}
