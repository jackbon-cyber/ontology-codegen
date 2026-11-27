package com.example.border.ontology.action.value;

import java.util.Map;

/**
 * 函数调用器：被 {@code fn.<name>} 来源调用的函数实现。
 *
 * <p><b>入参是「已求值」的具体值</b>，不是值表达式 —— 参数的求值由 {@link ValueResolver}
 * 在调用之前完成，函数实现只负责业务计算。这与本体的两个既有函数实现
 * （{@code HitControlRuleFunction} / {@code ComputeTaskSlaFunction}）「只接收已求值好的具体类型入参」
 * 的依赖边界一致。
 *
 * <p>参数 Map 的键是<b>参数名</b>（与本体里该 {@code FunctionDef} 的 {@code inputs[].name} 对应），
 * 值是对应参数求值后的结果；未声明的参数不出现在 Map 里。
 */
@FunctionalInterface
public interface FunctionInvoker {

  /**
   * 调用函数。
   *
   * @param params 已求值的参数（参数名 → 值）；无参数时为空 Map，永不为 {@code null}
   * @return 函数返回值
   */
  Object apply(Map<String, Object> params);
}
