package com.example.border.ontology.action.value;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ValidationException;
import com.example.border.ontology.action.expression.ExpressionContext;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 值表达式求值器。
 *
 * <p>把本体里的 {@link ValueExpr} 求成一个具体值。支持的来源共五种：
 *
 * <ul>
 *   <li>{@code CONST} —— 取 {@code literal}，<b>保留原始标量类型</b>（不做字符串化）
 *   <li>{@code REQUEST} —— 从传入的入参 Map 取，点号路径逐段下钻
 *   <li>{@code TARGET} —— 从目标对象当前属性 Map 取，点号路径逐段下钻
 *   <li>{@code CONTEXT} —— 取 {@code userId} / {@code role} / {@code now}
 *   <li>{@code FN} —— 取构造时注入的函数表里的函数并调用，<b>参数在调用前先求值</b>
 * </ul>
 *
 * <p><b>函数参数绑定</b>：{@code FN} 来源可声明 {@link ValueExpr#params()} ——
 * 键是参数名（与本体里该 {@code FunctionDef} 的 {@code inputs[].name} 对应），
 * 值是<b>嵌套的值表达式</b>。求值器先递归求出每个参数的值，再把
 * 「参数名 → 已求值结果」的 Map 交给 {@link FunctionInvoker}。
 *
 * <p><b>嵌套深度上限</b>：参数可以嵌套函数调用（{@code fn.A} 的参数里再有 {@code fn.B}），
 * 但递归深度受 {@link #MAX_PARAM_DEPTH} 限制 —— 超过即抛 {@link ValidationException}。
 * 这是<b>唯一</b>的无限递归防护：本体里的参数图必须是有限树，
 * 若声明成自引用（{@code fn.A} 的参数又是 {@code fn.A}），求值器在深度超限处停下并报错，
 * 而不是栈溢出。
 *
 * <p>{@code transform} 支持 {@code "TASK-{orderCode}"} 形式的模板插值。
 *
 * <p><b>失败策略</b>：来源路径无法解析一律抛 {@link ValidationException}，
 * 且消息里必须带出路径 —— 本体作者需要知道自己写错了哪个路径，
 * 而不是看到一个「求值失败」却不知道是哪一处。
 */
public interface ValueResolver {

  /**
   * 函数参数的最大嵌套深度。
   *
   * <p>超过该深度即判定为「参数图自引用 / 无限递归」，抛 {@link ValidationException}。
   */
  int MAX_PARAM_DEPTH = 8;

  /**
   * 求值一个值表达式。
   *
   * @param expr 值表达式
   * @param ctx 执行上下文
   * @param request Action 入参；为空时回落到 {@code ctx.request()}
   * @return 求出的值；表达式指向的值为空时返回 {@code null}
   * @throws ValidationException 来源路径无法解析、函数未注册或模板占位符无法解析时抛出
   */
  Object resolve(ValueExpr expr, ActionContext ctx, Map<String, Object> request);

  /**
   * 创建带函数表的求值器。
   *
   * @param functions 函数名 → 函数实现；键与本体的 {@code fn.<name>} 对应
   * @return 求值器
   */
  static ValueResolver of(Map<String, FunctionInvoker> functions) {
    return new FunctionTableValueResolver(functions);
  }

  /**
   * 默认实现。
   *
   * <p>作为接口的静态嵌套类存在，保证本模块只新增简报列出的文件。
   */
  final class FunctionTableValueResolver implements ValueResolver {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]+)}");

    private final Map<String, FunctionInvoker> functions;

    FunctionTableValueResolver(Map<String, FunctionInvoker> functions) {
      this.functions = functions == null ? Map.of() : Map.copyOf(functions);
    }

    @Override
    public Object resolve(ValueExpr expr, ActionContext ctx, Map<String, Object> request) {
      return resolve(expr, ctx, request, 0);
    }

    /**
     * 带深度计数的求值。
     *
     * <p>深度只在<b>函数参数</b>这条路径上增加：普通表达式（CONST / REQUEST / TARGET / CONTEXT）
     * 不引入新的嵌套层级，因此它们的深度恒为当前值。
     */
    private Object resolve(ValueExpr expr, ActionContext ctx, Map<String, Object> request, int depth) {
      if (expr == null) {
        throw new ValidationException("值表达式不能为空");
      }
      ActionContext safeCtx = ctx == null ? new ActionContext(null, null, null, Map.of(), Map.of()) : ctx;
      ExpressionContext scope = scopeOf(safeCtx, request);
      Object value = rawValue(expr, safeCtx, scope, request, depth);
      String transform = expr.transform();
      if (transform == null) {
        return value;
      }
      return interpolate(transform, scope);
    }

    /**
     * 组装求值作用域。
     *
     * <p>入参 Map 与 {@code ctx.request()} <b>合并</b>（外部传入的入参优先），
     * 而不是二选一 —— 契约层不假设调用方把入参放在哪一处，
     * 合并能避免「两边都放了同一个 key，结果取决于哪边优先」的隐性歧义。
     */
    private ExpressionContext scopeOf(ActionContext ctx, Map<String, Object> request) {
      Map<String, Object> effectiveRequest = new LinkedHashMap<>(ctx.request());
      if (request != null) {
        effectiveRequest.putAll(request);
      }
      Map<String, Object> contextScope = new LinkedHashMap<>();
      contextScope.put(ExpressionContext.USER_ID, ctx.userId());
      contextScope.put(ExpressionContext.ROLE, ctx.role());
      contextScope.put(ExpressionContext.NOW, ctx.now());
      return new ExpressionContext(ctx.target(), effectiveRequest, contextScope);
    }

    private Object rawValue(
        ValueExpr expr,
        ActionContext ctx,
        ExpressionContext scope,
        Map<String, Object> request,
        int depth) {
      ValueSource source = expr.source();
      if (source == null) {
        throw new ValidationException("值表达式缺少来源");
      }
      return switch (source) {
        case CONST -> expr.literal();
        case REQUEST -> mapValue(expr.path(), scope, "request");
        case TARGET -> mapValue(expr.path(), scope, "target");
        case CONTEXT -> contextValue(expr.path(), ctx);
        case FN -> functionValue(expr, ctx, request, depth);
      };
    }

    /**
     * 从 Map 型作用域取值。
     *
     * <p>路径<b>不存在</b>与「存在但值为 null」是两回事：前者是本体写错了路径，
     * 抛 {@link ValidationException}；后者是合法的空值，返回 {@code null}。
     */
    private Object mapValue(String path, ExpressionContext scope, String scopeName) {
      List<String> parts = segments(path);
      if (parts.isEmpty()) {
        throw new ValidationException("无法解析来源路径: " + path, path);
      }
      if (!scope.contains(scopeName, parts)) {
        throw new ValidationException("无法解析来源路径: " + path, path);
      }
      return scope.lookup(scopeName, parts);
    }

    private Object contextValue(String path, ActionContext ctx) {
      String key = path == null ? "" : path;
      return switch (key) {
        case ExpressionContext.USER_ID -> ctx.userId();
        case ExpressionContext.ROLE -> ctx.role();
        case ExpressionContext.NOW -> ctx.now();
        default ->
            throw new ValidationException(
                "无法解析上下文路径: " + key + "，允许的字段为 userId / role / now", key);
      };
    }

    /**
     * 调用函数：先把参数逐个求值，再把已求值的参数 Map 交给函数实现。
     *
     * <p>参数求值用的是<b>同一个 resolver</b>，因此参数本身可以是任意来源的表达式，
     * 也可以是嵌套的函数调用。
     */
    private Object functionValue(
        ValueExpr expr, ActionContext ctx, Map<String, Object> request, int depth) {
      String name = expr.path() == null ? "" : expr.path();
      FunctionInvoker function = functions.get(name);
      if (function == null) {
        throw new ValidationException("无法解析函数路径: " + name + "，该函数未注册", name);
      }
      if (depth >= MAX_PARAM_DEPTH) {
        throw new ValidationException(
            "函数参数嵌套深度超过上限 " + MAX_PARAM_DEPTH + " 层，函数 " + name + " 的参数图可能自引用", name);
      }
      return function.apply(resolveParams(expr, ctx, request, depth));
    }

    /**
     * 求出全部参数值。
     *
     * @return 参数名 → 已求值结果；保持声明顺序；无参数时为空 Map（永不为 {@code null}）
     */
    private Map<String, Object> resolveParams(
        ValueExpr expr, ActionContext ctx, Map<String, Object> request, int depth) {
      Map<String, ValueExpr> declared = expr.params();
      if (declared == null || declared.isEmpty()) {
        return Map.of();
      }
      Map<String, Object> resolved = new LinkedHashMap<>();
      for (Map.Entry<String, ValueExpr> entry : declared.entrySet()) {
        resolved.put(entry.getKey(), resolve(entry.getValue(), ctx, request, depth + 1));
      }
      return resolved;
    }

    private static List<String> segments(String path) {
      if (path == null || path.isEmpty()) {
        return List.of();
      }
      return List.of(path.split("\\."));
    }

    /**
     * 模板插值：把 {@code {name}} 占位符替换成合并作用域里的取值。
     *
     * <p>合并作用域的查找优先级为 request → target → context。
     * 占位符在作用域中不存在时抛 {@link ValidationException}（消息含占位符名）；
     * 存在但取值为 {@code null} 时替换为空串。
     */
    private static String interpolate(String template, ExpressionContext scope) {
      Map<String, Object> merged = scope.mergedScope();
      Matcher matcher = PLACEHOLDER.matcher(template);
      StringBuilder out = new StringBuilder();
      while (matcher.find()) {
        String name = matcher.group(1).trim();
        if (!merged.containsKey(name)) {
          throw new ValidationException("无法解析模板占位符: " + name, name);
        }
        Object value = merged.get(name);
        matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : String.valueOf(value)));
      }
      matcher.appendTail(out);
      return out.toString();
    }
  }
}
