package com.example.border.app.runtime;

import com.example.border.app.action.ActionExecutorRegistry;
import com.example.border.app.action.ApprovedActionExecutor;
import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionExecutor;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.runtime.RuntimeActionEngine;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 让一个动作改走运行时解释器 —— 「渐进替换」的路由开关。
 *
 * <p><b>为什么需要它</b>：执行入口注册表 {@code ActionExecutorRegistry} 是
 * <b>生成物</b>，手工改它会被下次生成覆盖。要让某个动作从「生成执行器」
 * 换成「运行时解释器」，必须有一个生成器之外的介入点。
 *
 * <p><b>做法</b>：本类实现 {@link ActionExecutor} 与 {@link ApprovedActionExecutor}，
 * 内部转调运行时引擎。注册表是生成物，但注册表<b>查找的是接口</b> ——
 * 只要本 bean 在注册表构造时能被注入，就可以在注册表里占据那个位置。
 *
 * <p><b>两条路径必须行为一致</b>：同一动作、同一入参，
 * 生成执行器与解释器必须给出相同的结果、相同的事件、相同的审计。
 * 这条由 {@code InterpretedParityContractTest} 钉死 ——
 * 没有它，两条路径迟早漂移，而漂移的症状是「有时候能解控、有时候不能」，
 * 极难定位。
 *
 * <p><b>接管范围是「当前本体声明的全部动作」</b>，不是某一个。
 * 接管范围由 {@link #interpretedActionIds()} 从<b>当前生效版本</b>的本体取，
 * 而不是硬编码某几个 id ——
 * 本体新增了动作，重载之后它会自动进入接管范围；
 * 只接管固定几个 id 的话，「改了哪条规则，那条规则立刻按新的跑」就只对那几个 id 成立，
 * 界面上的「重载」按钮会变成半真半假。
 */
@Component
public class InterpretedActionRouter implements ActionExecutor, ApprovedActionExecutor {

  private final RuntimeActionEngineFactory factory;

  public InterpretedActionRouter(RuntimeActionEngineFactory factory) {
    this.factory = factory;
  }

  /**
   * 引擎实例 —— <b>每次都取当前生效的那一版</b>。
   *
   * <p><b>为什么不是缓存一个</b>：缓存就等于「热加载不生效」——
   * 换版后拿到的还是旧引擎，而界面上显示「已重新加载」，
   * 那是最坏的情况：看起来生效了，实际没有。
   *
   * <p>取当前版本是一次无锁读（{@code AtomicReference.get()}），
   * 代价可以忽略。
   */
  private RuntimeActionEngine engine() {
    return factory.engine();
  }

  @Override
  public ActionResult execute(ActionRequest request, ActionContext context) {
    return engine().execute(request, context);
  }

  @Override
  public ActionResult executeApproved(
      ActionRequest request, ActionContext context, String approvedBy) {
    return engine().executeApproved(request, context, approvedBy);
  }

  /**
   * 解释器接管的全部动作 id。
   *
   * <p><b>为什么是「全部」而不是「一个」</b>：热加载的价值在于
   * 「改了哪条规则，那条规则立刻按新的跑」。只接管一个动作的话，
   * 重载只对那一个动作有效 —— 界面上的「重载」按钮就变成半真半假。
   *
   * <p>取的是<b>当前生效版本</b>里本体声明的动作 ——
   * 本体新增了动作，重载之后它会自动进入这个集合。
   */
  public List<String> interpretedActionIds() {
    return engine().actionIds();
  }

  /**
   * 该动作是否由解释器接管。
   *
   * <p>判据是「<b>当前生效版本</b>的本体里有没有声明它」，
   * 而不是「它是不是某个写死的 id」——
   * 接管范围随本体变，硬编码会让这个方法给出与实际不符的答案。
   */
  public boolean handles(String actionId) {
    return engine().contains(actionId);
  }

  /** 供注册表检查：解释器是否认识这个动作。 */
  public boolean knows(String actionId) {
    return engine().contains(actionId);
  }

  /** 便于测试与排查：当前接管的解释器是否可用。 */
  public boolean ready() {
    RuntimeActionEngine current = engine();
    return current != null && !current.actionIds().isEmpty();
  }
}
