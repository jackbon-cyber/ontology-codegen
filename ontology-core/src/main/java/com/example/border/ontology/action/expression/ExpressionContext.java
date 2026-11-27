package com.example.border.ontology.action.expression;

import com.example.border.ontology.action.ActionContext;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 表达式求值上下文。
 *
 * <p>把 {@link ActionContext} 拆成三个命名作用域，供受限表达式与模板插值使用：
 *
 * <ul>
 *   <li>{@code target} —— 目标对象当前属性的快照
 *   <li>{@code request} —— Action 入参
 *   <li>{@code context} —— 运行时上下文，仅含 {@code userId} / {@code role} / {@code now}
 * </ul>
 *
 * <p>三个作用域都是<b>只读</b>的：求值过程绝不允许改写上下文。
 */
public record ExpressionContext(
    Map<String, Object> target, Map<String, Object> request, Map<String, Object> context) {

  /** 上下文作用域中允许出现的字段。 */
  public static final String USER_ID = "userId";

  /** 上下文作用域中允许出现的字段。 */
  public static final String ROLE = "role";

  /** 上下文作用域中允许出现的字段。 */
  public static final String NOW = "now";

  public ExpressionContext {
    target = copyOrdered(target);
    request = copyOrdered(request);
    context = copyOrdered(context);
  }

  /**
   * 由 {@link ActionContext} 构造。
   *
   * @param ctx 执行上下文；{@code null} 时得到三个空作用域
   * @return 表达式上下文
   */
  public static ExpressionContext of(ActionContext ctx) {
    if (ctx == null) {
      return new ExpressionContext(Map.of(), Map.of(), Map.of());
    }
    Map<String, Object> contextScope = new LinkedHashMap<>();
    contextScope.put(USER_ID, ctx.userId());
    contextScope.put(ROLE, ctx.role());
    contextScope.put(NOW, ctx.now());
    return new ExpressionContext(ctx.target(), ctx.request(), contextScope);
  }

  /**
   * 按作用域名与路径片段取值。
   *
   * <p>路径片段逐段下钻：中间层必须是 Map；缺失或类型不符时返回 {@code null}。
   * 在规则求值里「属性不存在」与「属性为 null」是同一件事（都是「不满足非空条件」）。
   *
   * @param scope 作用域名（{@code target} / {@code request} / {@code context}）
   * @param segments 路径片段
   * @return 取到的值；取不到为 {@code null}
   */
  public Object lookup(String scope, List<String> segments) {
    Map<String, Object> base = baseScope(scope);
    return drill(base, segments);
  }

  /**
   * 路径是否存在（与「存在但取值为 null」区分开）。
   *
   * @param scope 作用域名
   * @param segments 路径片段
   * @return 路径完整存在则返回 {@code true}
   */
  public boolean contains(String scope, List<String> segments) {
    Object current = baseScope(scope);
    for (String segment : segments) {
      if (!(current instanceof Map<?, ?> map) || !map.containsKey(segment)) {
        return false;
      }
      current = map.get(segment);
    }
    return true;
  }

  /**
   * 合并后的扁平作用域，供模板插值（{@code transform}）的占位符取值使用。
   *
   * <p>查找优先级：request → target → context。占位符绝大多数情况下引用的是入参，
   * 因此入参优先；低优先级作用域不会覆盖已存在的同名键。
   *
   * @return 合并后的作用域
   */
  public Map<String, Object> mergedScope() {
    Map<String, Object> merged = new LinkedHashMap<>();
    merged.putAll(request);
    putIfAbsent(merged, target);
    putIfAbsent(merged, context);
    return merged;
  }

  private static void putIfAbsent(Map<String, Object> target, Map<String, Object> source) {
    source.forEach(
        (key, value) -> {
          if (!target.containsKey(key)) {
            target.put(key, value);
          }
        });
  }

  private Map<String, Object> baseScope(String scope) {
    return switch (scope) {
      case "target" -> target;
      case "request" -> request;
      case "context" -> context;
      default -> Map.of();
    };
  }

  private static Object drill(Map<String, Object> base, List<String> segments) {
    Object current = base;
    for (String segment : segments) {
      if (!(current instanceof Map<?, ?> map)) {
        return null;
      }
      if (!map.containsKey(segment)) {
        return null;
      }
      current = map.get(segment);
    }
    return current;
  }

  private static Map<String, Object> copyOrdered(Map<String, Object> source) {
    if (source == null || source.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(source));
  }
}
