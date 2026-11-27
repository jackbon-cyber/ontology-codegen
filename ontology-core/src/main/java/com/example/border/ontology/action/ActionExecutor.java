package com.example.border.ontology.action;

/**
 * Action 执行入口。
 *
 * <p>契约层只定义「执行一个 Action 需要什么、返回什么」；
 * 具体的参数校验、目标加载、规则校验、权限判定、副作用落库、事件发布与幂等
 * 由生成层（{@code ActionExecutorImpl}）按本体声明逐步实现。
 *
 * <p>失败一律以本包下的异常表达（{@link ValidationException}、
 * {@link NotFoundException}、{@link PreconditionException}、
 * {@link AuthorizationException}、{@link IdempotencyException}），
 * 便于生成层把异常映射到稳定的 HTTP 状态码与错误码。
 */
public interface ActionExecutor {

  /**
   * 执行一个 Action。
   *
   * @param request 执行请求（含 actionId、入参与幂等键）
   * @param context 执行上下文（操作人、目标对象当前属性、入参）
   * @return 执行结果
   */
  ActionResult execute(ActionRequest request, ActionContext context);
}
