package com.example.border.ontology.action;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.ontology.action.expression.RuleEvaluator;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 受限表达式求值器的验证测试。
 *
 * <p>该求值器是安全边界：本体里的 {@code validation.rules} 会被直接求值，
 * 因此<b>方法调用必须被拒绝</b>，否则等于给了本体作者一个任意代码执行的口子。
 */
class RuleEvaluatorTest {

  private static final Instant NOW = Instant.parse("2026-11-06T01:00:00Z");

  private final RuleEvaluator evaluator = RuleEvaluator.create();

  private static ActionContext context(Object status, Object assigneeId) {
    Map<String, Object> target = new LinkedHashMap<>();
    target.put("status", status);
    target.put("assignee_id", assigneeId);
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("result", "OK");
    return new ActionContext("u-1", "OPERATOR", NOW, target, request);
  }

  // ---------- 基本求值 ----------

  @Test
  @DisplayName("状态为 PENDING 或 IN_PROGRESS 时规则成立")
  void evaluatesStatusAlternatives() {
    String expr = "target.status == 'PENDING' || target.status == 'IN_PROGRESS'";

    assertThat(evaluator.evaluate(expr, context("PENDING", null))).isTrue();
    assertThat(evaluator.evaluate(expr, context("IN_PROGRESS", null))).isTrue();
    assertThat(evaluator.evaluate(expr, context("DONE", null))).isFalse();
  }

  @Test
  @DisplayName("assignee_id 为 null 时 != null 为假")
  void evaluatesNullComparison() {
    assertThat(evaluator.evaluate("target.assignee_id != null", context("PENDING", null)))
        .isFalse();
    assertThat(evaluator.evaluate("target.assignee_id == null", context("PENDING", null)))
        .isTrue();
    assertThat(evaluator.evaluate("target.assignee_id != null", context("PENDING", "u-2")))
        .isTrue();
  }

  @Test
  @DisplayName("request 与 context 作用域可求值")
  void evaluatesRequestAndContext() {
    assertThat(evaluator.evaluate("request.result == 'OK'", context("PENDING", null))).isTrue();
    assertThat(evaluator.evaluate("context.userId == 'u-1'", context("PENDING", null))).isTrue();
    assertThat(evaluator.evaluate("context.role == 'OPERATOR'", context("PENDING", null))).isTrue();
    assertThat(evaluator.evaluate("context.now != null", context("PENDING", null))).isTrue();
  }

  @Test
  @DisplayName("优先级：|| 低于 &&，! 低于比较，括号可改变结合")
  void respectsOperatorPrecedence() {
    assertThat(evaluator.evaluate("true || false && false", context("PENDING", null))).isTrue();
    assertThat(evaluator.evaluate("(true || false) && false", context("PENDING", null))).isFalse();
    assertThat(evaluator.evaluate("!(target.status == 'PENDING')", context("PENDING", null)))
        .isFalse();
  }

  // ---------- 安全边界 ----------

  @Test
  @DisplayName("方法调用被拒绝：target.x.callSomething()")
  void rejectsMethodCall() {
    assertThatThrownBy(() -> evaluator.evaluate("target.x.callSomething()", context("PENDING", null)))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  @DisplayName("方法调用被拒绝：target.x()")
  void rejectsDirectCall() {
    assertThatThrownBy(() -> evaluator.evaluate("target.x()", context("PENDING", null)))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  @DisplayName("方法调用被拒绝：带空格的 target.x . callSomething ()")
  void rejectsMethodCallWithWhitespace() {
    assertThatThrownBy(
            () -> evaluator.evaluate("target.x . callSomething ()", context("PENDING", null)))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("方法调用");
  }

  @Test
  @DisplayName("算术运算被拒绝")
  void rejectsArithmetic() {
    assertThatThrownBy(() -> evaluator.evaluate("target.count + 1 == 2", context("PENDING", null)))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  @DisplayName("赋值被拒绝")
  void rejectsAssignment() {
    assertThatThrownBy(() -> evaluator.evaluate("target.status = 'DONE'", context("PENDING", null)))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  @DisplayName("语法错误被拒绝")
  void rejectsGarbage() {
    assertThatThrownBy(() -> evaluator.evaluate("target.status == ", context("PENDING", null)))
        .isInstanceOf(ValidationException.class);
  }
}
