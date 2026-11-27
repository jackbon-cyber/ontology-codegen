package com.example.border.app.runtime;

import com.example.border.app.action.ActionExecutorRegistry;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 在启动时把动作的执行入口换成运行时解释器。
 *
 * <p><b>为什么是「并排」而不是「替换」</b>：生成执行器与解释器<b>同时存在</b>，
 * 由 {@code InterpretedParityContractTest} 逐项比对两条路径的行为。
 * 只有当某个动作在解释器上跑通且与生成物等价，才把它切过去 ——
 * 切过去之后仍然保留对生成执行器的对拍能力，才敢继续切下一个。
 *
 * <p><b>为什么覆盖点在生成器里</b>：注册表是生成物，手工改会被下次生成覆盖。
 * 所以生成器里预留一个明确的覆盖入口（{@code overrideWithInterpreter}），
 * 应用侧在启动时调用它。<b>扩展点显式存在，比「生成物被手工改过」好得多</b> ——
 * 后者下次生成就悄悄没了。
 *
 * <p><b>覆盖失败要响亮</b>：解释器不认识某个动作时必须启动失败，
 * 不能静默退回生成执行器 —— 那会让「以为在跑解释器」与「实际在跑生成物」
 * 长期分叉，而症状只在行为差异里体现。
 *
 * <p><b>覆盖全部动作是热加载的前提</b>：只有走解释器的动作才会
 * 在重载后立刻按新规则执行。若只覆盖一个动作，
 * 「重载生效」就只对那一个动作成立 —— 界面上的按钮会变成半真半假。
 */
@Component
public class InterpreterOverrideRegistrar {

  private static final Logger LOG = LoggerFactory.getLogger(InterpreterOverrideRegistrar.class);

  private final ActionExecutorRegistry registry;
  private final InterpretedActionRouter router;

  public InterpreterOverrideRegistrar(
      ActionExecutorRegistry registry, InterpretedActionRouter router) {
    this.registry = registry;
    this.router = router;
  }

  @org.springframework.context.event.EventListener(
      org.springframework.boot.context.event.ApplicationReadyEvent.class)
  public void applyOverrides() {
    List<String> actionIds = router.interpretedActionIds();

    if (actionIds.isEmpty()) {
      throw new IllegalStateException(
          "运行时解释器没有认识任何动作 —— 本体里没有动作声明，拒绝静默退回生成执行器");
    }

    for (String actionId : actionIds) {
      if (!registry.contains(actionId)) {
        throw new IllegalStateException(
            "执行入口注册表里没有动作 " + actionId + " —— 覆盖无对象，拒绝静默跳过");
      }
    }

    for (String actionId : actionIds) {
      registry.overrideWithInterpreter(actionId, router);
    }
    LOG.info(
        "已把 {} 个动作切换到运行时解释器（本体 YAML 驱动，改本体重载即可生效，无需重启）",
        actionIds.size());
  }

  /**
   * 重载之后把注册表与新版本体对齐。
   *
   * <p><b>为什么需要这一步</b>：注册表里<b>已有</b>的动作，重载后由解释器接管，
   * 天然生效。但<b>本体新增</b>的动作在注册表里根本没有条目 ——
   * 它是运行时才出现的，生成期不可能有对应的执行器。
   * 不补登记的话，调用它会得到「动作不存在」，而本体里明明声明了它。
   *
   * <p>反过来，<b>本体删除</b>的动作在注册表里还留着生成执行器 ——
   * 不摘除的话，那个动作仍能调到，跑的是已被删除的旧规则。
   * <b>半生效比彻底不可用危险得多</b>：没人知道哪个动作还在按旧规则跑。
   *
   * @param addedActions 本次重载新增的动作
   * @param removedActions 本次重载移除的动作
   */
  public void syncAfterReload(List<String> addedActions, List<String> removedActions) {
    // 先摘除：删除的动作不该再有入口。
    for (String actionId : removedActions) {
      if (registry.removeAction(actionId)) {
        LOG.info("动作 {} 已从本体移除 —— 执行入口已摘除，不再按旧规则执行", actionId);
      }
    }
    // 再补登记：新增的动作此前在注册表里没有条目。
    for (String actionId : addedActions) {
      registry.overrideWithInterpreter(actionId, router);
      LOG.info("动作 {} 由本体新增 —— 已挂到运行时解释器，无需重新构建", actionId);
    }
  }
}
