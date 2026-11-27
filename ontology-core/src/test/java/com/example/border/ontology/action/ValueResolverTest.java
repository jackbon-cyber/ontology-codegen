package com.example.border.ontology.action;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.ontology.action.value.FunctionInvoker;
import com.example.border.ontology.action.value.ValueResolver;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 值表达式求值器的验证测试。
 *
 * <p>覆盖五种来源（CONST / REQUEST / TARGET / CONTEXT / FN）各一例，
 * 以及「来源路径无法解析时抛 {@link ValidationException} 且消息含路径」。
 *
 * <p>{@code FN} 来源额外覆盖参数绑定：参数名 → 已求值的参数值、
 * 参数值的递归求值、参数嵌套函数调用、以及嵌套深度上限。
 */
class ValueResolverTest {

  private static final Instant NOW = Instant.parse("2026-11-06T01:00:00Z");

  private static ActionContext context(
      Map<String, Object> target, Map<String, Object> request) {
    return new ActionContext("u-1", "OPERATOR", NOW, target, request);
  }

  private static ValueExpr expr(
      ValueSource source, String path, Object literal, String transform) {
    return new ValueExpr(source, path, literal, transform, Map.of());
  }

  /** 构造一个带参数的 FN 表达式。 */
  private static ValueExpr fnExpr(String functionName, Map<String, ValueExpr> params) {
    return new ValueExpr(ValueSource.FN, functionName, null, null, params);
  }

  // ---------- CONST ----------

  @Test
  @DisplayName("CONST 取字面量")
  void resolvesConst() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    Object value = resolver.resolve(expr(ValueSource.CONST, null, "DONE", null), context(Map.of(), Map.of()), Map.of());

    assertThat(value).isEqualTo("DONE");
  }

  @Test
  @DisplayName("CONST 保留字面量的原始标量类型，不做字符串化")
  void keepsLiteralScalarType() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    ActionContext ctx = context(Map.of(), Map.of());

    assertThat(resolver.resolve(expr(ValueSource.CONST, null, 120, null), ctx, Map.of()))
        .isEqualTo(120)
        .isInstanceOf(Integer.class);
    assertThat(resolver.resolve(expr(ValueSource.CONST, null, 1.5d, null), ctx, Map.of()))
        .isEqualTo(1.5d)
        .isInstanceOf(Double.class);
    assertThat(resolver.resolve(expr(ValueSource.CONST, null, true, null), ctx, Map.of()))
        .isEqualTo(true)
        .isInstanceOf(Boolean.class);
  }

  // ---------- REQUEST ----------

  @Test
  @DisplayName("REQUEST 从传入的 Map 取值")
  void resolvesRequest() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("result", "OK");

    Object value =
        resolver.resolve(expr(ValueSource.REQUEST, "result", null, null), context(Map.of(), request), request);

    assertThat(value).isEqualTo("OK");
  }

  @Test
  @DisplayName("REQUEST 支持点号路径逐段下钻")
  void resolvesRequestNestedPath() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("payload", new LinkedHashMap<>(Map.of("code", "C-77")));

    Object value =
        resolver.resolve(
            expr(ValueSource.REQUEST, "payload.code", null, null), context(Map.of(), request), request);

    assertThat(value).isEqualTo("C-77");
  }

  // ---------- TARGET ----------

  @Test
  @DisplayName("TARGET 从目标对象属性取值")
  void resolvesTarget() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    Map<String, Object> target = new LinkedHashMap<>();
    target.put("order_code", "OC-001");

    Object value =
        resolver.resolve(
            expr(ValueSource.TARGET, "order_code", null, null), context(target, Map.of()), Map.of());

    assertThat(value).isEqualTo("OC-001");
  }

  // ---------- CONTEXT ----------

  @Test
  @DisplayName("CONTEXT 取 userId / role / now")
  void resolvesContext() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    ActionContext ctx = context(Map.of(), Map.of());

    assertThat(resolver.resolve(expr(ValueSource.CONTEXT, "userId", null, null), ctx, Map.of()))
        .isEqualTo("u-1");
    assertThat(resolver.resolve(expr(ValueSource.CONTEXT, "role", null, null), ctx, Map.of()))
        .isEqualTo("OPERATOR");
    assertThat(resolver.resolve(expr(ValueSource.CONTEXT, "now", null, null), ctx, Map.of()))
        .isEqualTo(NOW);
  }

  @Test
  @DisplayName("CONTEXT 字段非法时抛 ValidationException 且消息含路径")
  void rejectsUnknownContextField() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    ActionContext ctx = context(Map.of(), Map.of());

    assertThatThrownBy(
            () -> resolver.resolve(expr(ValueSource.CONTEXT, "tenant", null, null), ctx, Map.of()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("tenant");
  }

  // ---------- FN ----------

  @Test
  @DisplayName("FN 由注入的函数表解析")
  void resolvesFunction() {
    FunctionInvoker computeSla = params -> "SLA-OK";
    ValueResolver resolver = ValueResolver.of(Map.of("computeSla", computeSla));

    Object value =
        resolver.resolve(
            expr(ValueSource.FN, "computeSla", null, null), context(Map.of(), Map.of()), Map.of());

    assertThat(value).isEqualTo("SLA-OK");
  }

  @Test
  @DisplayName("FN 未注册时抛 ValidationException 且消息含路径")
  void rejectsUnknownFunction() {
    ValueResolver resolver = ValueResolver.of(Map.of());

    assertThatThrownBy(
            () ->
                resolver.resolve(
                    expr(ValueSource.FN, "missingFn", null, null), context(Map.of(), Map.of()), Map.of()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("missingFn");
  }

  @Test
  @DisplayName("FN 无参数时收到空 Map 而非 null")
  void passesEmptyParamsWhenNoneDeclared() {
    List<Map<String, Object>> seen = new ArrayList<>();
    ValueResolver resolver = ValueResolver.of(Map.of("computeSla", params -> seen.add(params)));

    resolver.resolve(expr(ValueSource.FN, "computeSla", null, null), context(Map.of(), Map.of()), Map.of());

    assertThat(seen).hasSize(1);
    assertThat(seen.get(0)).isNotNull().isEmpty();
  }

  @Test
  @DisplayName("FN 收到的参数是已求值后的值 —— 常量参数保留原始标量类型")
  void passesEvaluatedParamsToFunction() {
    Map<String, Object> received = new LinkedHashMap<>();
    FunctionInvoker capture =
        params -> {
          received.putAll(params);
          return null;
        };
    ValueResolver resolver = ValueResolver.of(Map.of("computeSla", capture));

    Map<String, ValueExpr> params = new LinkedHashMap<>();
    params.put("windowMinutes", expr(ValueSource.CONST, null, 120, null));
    params.put("taskState", expr(ValueSource.CONST, null, "PENDING", null));

    Object value =
        resolver.resolve(fnExpr("computeSla", params), context(Map.of(), Map.of()), Map.of());

    assertThat(value).isNull();
    assertThat(received).containsExactlyInAnyOrderEntriesOf(
        Map.of("windowMinutes", 120, "taskState", "PENDING"));
    assertThat(received.get("windowMinutes")).isInstanceOf(Integer.class);
  }

  @Test
  @DisplayName("FN 的参数本身是值表达式时递归求值 —— target.foo 的值传给函数")
  void resolvesParamValuesRecursively() {
    Map<String, Object> received = new LinkedHashMap<>();
    FunctionInvoker capture =
        params -> {
          received.putAll(params);
          return null;
        };
    ValueResolver resolver = ValueResolver.of(Map.of("computeSla", capture));

    Map<String, Object> target = new LinkedHashMap<>();
    target.put("foo", "FOO-VALUE");

    Map<String, ValueExpr> params = new LinkedHashMap<>();
    params.put("x", expr(ValueSource.TARGET, "foo", null, null));

    resolver.resolve(fnExpr("computeSla", params), context(target, Map.of()), Map.of());

    assertThat(received).containsEntry("x", "FOO-VALUE");
  }

  @Test
  @DisplayName("FN 的参数可以是嵌套的函数调用，且嵌套函数的参数同样被求值")
  void resolvesNestedFunctionParams() {
    Map<String, Object> received = new LinkedHashMap<>();
    FunctionInvoker inner = params -> "INNER:" + params.get("value");
    FunctionInvoker outer =
        params -> {
          received.putAll(params);
          return null;
        };
    ValueResolver resolver = ValueResolver.of(Map.of("outer", outer, "inner", inner));

    Map<String, Object> target = new LinkedHashMap<>();
    target.put("foo", "FOO-VALUE");

    Map<String, ValueExpr> innerParams = new LinkedHashMap<>();
    innerParams.put("value", expr(ValueSource.TARGET, "foo", null, null));

    Map<String, ValueExpr> outerParams = new LinkedHashMap<>();
    outerParams.put("nested", fnExpr("inner", innerParams));

    resolver.resolve(fnExpr("outer", outerParams), context(target, Map.of()), Map.of());

    assertThat(received).containsEntry("nested", "INNER:FOO-VALUE");
  }

  @Test
  @DisplayName("FN 参数嵌套深度超限时抛 ValidationException —— 防止参数图自引用导致无限递归")
  void rejectsExcessiveParamNesting() {
    ValueResolver resolver = ValueResolver.of(Map.of("recursive", params -> null));

    // 构造一条超深的嵌套参数链：每层的参数是下一层的函数调用。
    ValueExpr deepest = new ValueExpr(ValueSource.FN, "recursive", null, null, Map.of());
    ValueExpr chain = deepest;
    for (int i = 0; i < 12; i++) {
      chain = new ValueExpr(ValueSource.FN, "recursive", null, null, Map.of("nested", chain));
    }
    ValueExpr root = chain;

    assertThatThrownBy(() -> resolver.resolve(root, context(Map.of(), Map.of()), Map.of()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("嵌套");
  }

  @Test
  @DisplayName("FN 参数嵌套深度在上限之内时正常求值")
  void resolvesParamsWithinDepthLimit() {
    Map<String, Object> received = new LinkedHashMap<>();
    FunctionInvoker capture =
        params -> {
          received.putAll(params);
          return null;
        };
    ValueResolver resolver = ValueResolver.of(Map.of("recursive", capture));

    ValueExpr deepest = new ValueExpr(ValueSource.FN, "recursive", null, null, Map.of());
    ValueExpr chain = deepest;
    for (int i = 0; i < 3; i++) {
      chain = new ValueExpr(ValueSource.FN, "recursive", null, null, Map.of("nested", chain));
    }
    ValueExpr root = chain;

    resolver.resolve(root, context(Map.of(), Map.of()), Map.of());

    assertThat(received).containsKey("nested");
  }

  // ---------- 路径无法解析 ----------

  @Test
  @DisplayName("来源路径无法解析时抛 ValidationException 且消息含路径")
  void reportsUnresolvablePath() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("other", "x");

    assertThatThrownBy(
            () ->
                resolver.resolve(
                    expr(ValueSource.REQUEST, "result", null, null),
                    context(Map.of(), request),
                    request))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("result");

    assertThatThrownBy(
            () ->
                resolver.resolve(
                    expr(ValueSource.TARGET, "order_code", null, null), context(Map.of(), Map.of()), Map.of()))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("order_code");
  }

  // ---------- transform ----------

  @Test
  @DisplayName("transform 支持模板插值")
  void appliesTransformTemplate() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("orderCode", "OC-001");

    Object value =
        resolver.resolve(
            expr(ValueSource.REQUEST, "orderCode", null, "TASK-{orderCode}"),
            context(Map.of(), request),
            request);

    assertThat(value).isEqualTo("TASK-OC-001");
  }

  @Test
  @DisplayName("transform 占位符可取自目标对象与上下文")
  void appliesTransformAcrossScopes() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    Map<String, Object> target = new LinkedHashMap<>();
    target.put("order_code", "OC-002");
    ActionContext ctx = context(target, Map.of());

    assertThat(
            resolver.resolve(
                expr(ValueSource.TARGET, "order_code", null, "T-{order_code}"), ctx, Map.of()))
        .isEqualTo("T-OC-002");
    assertThat(
            resolver.resolve(
                expr(ValueSource.CONTEXT, "userId", null, "U-{userId}"), ctx, Map.of()))
        .isEqualTo("U-u-1");
  }

  @Test
  @DisplayName("transform 占位符无法解析时抛 ValidationException 且消息含占位符名")
  void reportsUnresolvablePlaceholder() {
    ValueResolver resolver = ValueResolver.of(Map.of());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("orderCode", "OC-001");

    assertThatThrownBy(
            () ->
                resolver.resolve(
                    expr(ValueSource.REQUEST, "orderCode", null, "TASK-{missing}"),
                    context(Map.of(), request),
                    request))
        .isInstanceOf(ValidationException.class)
        .hasMessageContaining("missing");
  }
}
