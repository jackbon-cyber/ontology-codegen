package com.example.border.app.agent;

import com.example.border.app.runtime.RuntimeActionEngineFactory;
import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.dryrun.DryRunReport;
import java.time.Instant;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 动作预演服务 —— 智能体「先看后果再动手」的能力。
 *
 * <h2>它解决什么</h2>
 *
 * <p>智能体要发起一个动作时，最少需要知道三件事：
 * <b>能不能做</b>、<b>做了会改什么</b>、<b>要走哪条治理通道</b>。
 * 缺了任何一件，它要么盲目提交（撞闸门），要么不敢提交（漏掉能做的事）。
 *
 * <p>本服务把这三件事一次性算清楚返回，且<b>不改任何状态</b>。
 *
 * <h2>为什么预演走的也是解释器</h2>
 *
 * <p>预演与执行必须得出同一个结论。若预演走一套独立的求值逻辑，
 * 「预演说能做、执行却失败」就成了常态 —— 那比没有预演更糟，
 * 因为它会让智能体学会不信任预演。
 *
 * <p>所以这里<b>直接调运行时引擎的 {@code dryRun}</b>，
 * 与执行走同一份本体声明、同一套值求值器与规则求值器。
 */
@Service
public class AgentActionDryRunService {

  private final RuntimeActionEngineFactory factory;

  public AgentActionDryRunService(RuntimeActionEngineFactory factory) {
    this.factory = factory;
  }

  /**
   * 预演一个动作。
   *
   * @param actionId 动作 id
   * @param params 动作入参
   * @param role 调用方角色（请求头 {@code X-Role}）
   * @param idempotencyKey 幂等键（请求头 {@code Idempotency-Key}）
   * @return 试运行报告
   */
  public DryRunReport dryRun(
      String actionId, Map<String, Object> params, String role, String idempotencyKey) {
    Map<String, Object> effectiveParams = params == null ? Map.of() : params;
    ActionRequest request = new ActionRequest(actionId, effectiveParams, idempotencyKey);
    ActionContext context =
        new ActionContext(role, role, Instant.now(), Map.of(), effectiveParams);
    return factory.engine().dryRun(request, context);
  }
}
