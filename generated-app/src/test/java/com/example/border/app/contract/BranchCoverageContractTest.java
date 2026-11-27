package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.app.action.ActionBranchSpec;
import com.example.border.app.action.BranchUnmatchedException;
import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.OutcomeBranch;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试 3：{@code outcome} 的分支声明完整、可达且运行时命中正确。
 *
 * <p><b>为什么「分支完整」是契约而不是实现细节</b>：分支是本体作者对
 * 「同一个动作在不同事实下该做什么」的声明式表达。分支不可达，意味着有一类事实
 * 永远得不到处理（业务上叫「漏网」）；分支不可穷尽，意味着某类事实落到系统外
 * （业务上叫「掉地上」）。两种失效都不会抛异常 —— 它们安静地发生，
 * 因此只能靠契约测试盯住。
 *
 * <p>本测试分三层：
 * <ol>
 *   <li><b>静态层</b>：生成路由器的分支投影与本体 {@code outcome} 声明逐项一致；</li>
 *   <li><b>可达层</b>：每个分支都能被一个具体的取值命中（判定用<b>独立实现</b>，
 *       不调用生成物自己的判定方法 —— 否则测的是「实现与实现一致」）；</li>
 *   <li><b>运行时层</b>：真实执行时选中的分支就是预期的那一个。</li>
 * </ol>
 */
@SpringBootTest
class BranchCoverageContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "branch_coverage");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired org.springframework.context.ApplicationContext appContext;

  private ContractSupport support() {
    return new ContractSupport(jdbc, appContext);
  }

  // ==================================================================
  // 静态层：声明完整
  // ==================================================================

  @Test
  @DisplayName("每个动作都声明了分支，且分支条件只用受支持的操作符")
  void everyActionDeclaresBranches() {
    ContractSupport support = support();
    support
        .ontology()
        .actionTypes()
        .forEach(
            (actionId, def) -> {
              assertThat(def.hasOutcome())
                  .as("动作 %s 必须声明 outcome 分支", actionId)
                  .isTrue();
              assertThat(def.outcome().outcomes())
                  .as("动作 %s 至少要有一个分支", actionId)
                  .isNotEmpty();
              for (OutcomeBranch branch : def.outcome().outcomes()) {
                ConditionDef when = branch.when();
                assertThat(when).as("动作 %s 的分支必须带条件", actionId).isNotNull();
                assertThat(ConditionDef.ALLOWED_OPERATORS)
                    .as("动作 %s 使用了未支持的操作符 %s", actionId, when.operator())
                    .contains(when.operator());
              }
            });
  }

  @Test
  @DisplayName("生成路由器的分支投影与本体 outcome 声明逐项一致")
  void routerProjectionMatchesOntology() {
    ContractSupport support = support();
    for (ActionTypeDef def : support.ontology().actionTypes().values()) {
      List<ActionBranchSpec> generated = readBranches(support, def.id());
      List<OutcomeBranch> declared = def.outcome().outcomes();

      assertThat(generated)
          .as("动作 %s 的生成分支数应与本体声明一致", def.id())
          .hasSize(declared.size());

      for (int i = 0; i < declared.size(); i++) {
        OutcomeBranch branch = declared.get(i);
        ActionBranchSpec spec = generated.get(i);
        assertThat(spec.index()).as("分支序号应一致").isEqualTo(i + 1);
        assertThat(spec.operator())
            .as("动作 %s 分支 %d 的操作符应与本体一致", def.id(), i)
            .isEqualTo(branch.when().operator());
        assertThat(support.sameValue(spec.value(), branch.when().value()))
            .as("动作 %s 分支 %d 的判据取值应与本体一致", def.id(), i)
            .isTrue();
        assertThat(spec.events())
            .as("动作 %s 分支 %d 的事件数应与本体一致", def.id(), i)
            .hasSize(branch.events().size());
        assertThat(spec.pendingActions())
            .as("动作 %s 分支 %d 的待办数应与本体一致", def.id(), i)
            .hasSize(branch.pendingActions().size());
        assertThat(spec.requiredApprovals())
            .as("动作 %s 分支 %d 的审批单数应与本体一致", def.id(), i)
            .hasSize(branch.requiredApproval().size());
      }
    }
  }

  // ==================================================================
  // 可达层：每个分支都能被命中
  // ==================================================================

  @Test
  @DisplayName("每个分支都可达 —— 存在一个能命中它、且不命中前面分支的取值")
  void everyBranchIsReachable() {
    ContractSupport support = support();
    for (ActionTypeDef def : support.ontology().actionTypes().values()) {
      List<ConditionDef> earlier = new ArrayList<>();
      List<OutcomeBranch> branches = def.outcome().outcomes();
      for (int i = 0; i < branches.size(); i++) {
        ConditionDef when = branches.get(i).when();
        Object probe = support.probeValue(when, earlier);
        assertThat(probe)
            .as(
                "动作 %s 的分支 %d（%s %s）不可达 —— 没有任何取值能命中它",
                def.id(), i, when.operator(), when.value())
            .isNotNull();
        assertThat(support.matches(when.operator(), when.value(), probe)).isTrue();
        for (ConditionDef prior : earlier) {
          assertThat(support.matches(prior.operator(), prior.value(), probe))
              .as("动作 %s 的分支 %d 的探针取值被更早的分支抢走了", def.id(), i)
              .isFalse();
        }
        earlier.add(when);
      }
    }
  }

  @Test
  @DisplayName("生成路由器按独立算出的取值选中同一个分支")
  void routerSelectsTheSameBranch() {
    ContractSupport support = support();
    for (ActionTypeDef def : support.ontology().actionTypes().values()) {
      List<ConditionDef> earlier = new ArrayList<>();
      List<OutcomeBranch> branches = def.outcome().outcomes();
      for (int i = 0; i < branches.size(); i++) {
        ConditionDef when = branches.get(i).when();
        Object probe = support.probeValue(when, earlier);
        earlier.add(when);

        ActionRequest request = probeRequest(def, probe);
        ActionContext context = probeContext(def, request);

        ActionBranchSpec selected =
            (ActionBranchSpec) invokeRoute(support, def.id(), request, context);
        assertThat(selected.index())
            .as("动作 %s 的探针取值应选中分支 %d", def.id(), i)
            .isEqualTo(i + 1);
      }
    }
  }

  @Test
  @DisplayName("没有分支命中时抛 BRANCH_UNMATCHED —— 异常可被识别，不静默吞掉事实")
  void unmatchedBranchRaisesTypedError() {
    ContractSupport support = support();
    for (ActionTypeDef def : support.ontology().actionTypes().values()) {
      // 找一个任何分支都不匹配的取值：逐个分支取「它的判据不成立」的取值。
      Object unmatched = null;
      for (OutcomeBranch branch : def.outcome().outcomes()) {
        ConditionDef when = branch.when();
        if ("equals".equals(when.operator())) {
          unmatched = ContractSupport.NO_MATCH;
          break;
        }
      }
      // 分支判据全是存在性判据时，缺失取值即不命中。
      ActionRequest request = probeRequest(def, unmatched);
      ActionContext context = probeContext(def, request);

      assertThatThrownBy(() -> invokeRoute(support, def.id(), request, context))
          .as("动作 %s 的不匹配取值应抛分支未命中", def.id())
          .isInstanceOf(BranchUnmatchedException.class)
          .satisfies(
              e ->
                  assertThat(((BranchUnmatchedException) e).errorCode())
                      .isEqualTo(BranchUnmatchedException.ERROR_CODE));
    }
  }

  // ==================================================================
  // 运行时层：真实执行命中预期分支
  // ==================================================================

  @Test
  @DisplayName("运行时命中的分支与预期一致 —— 十一个动作场景逐一执行核对")
  void runtimeHitsExpectedBranch() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("BR")) {
      scenario.setups().forEach(setup -> setup.run(support));

      ActionResult result = support.execute(scenario);

      int expected = scenario.expectedBranch();
      List<OutcomeBranch> branches = support.action(scenario.actionId()).outcome().outcomes();
      OutcomeBranch expectedBranch = branches.get(expected);

      List<String> declaredEvents =
          expectedBranch.events().stream().map(event -> event.type()).toList();
      assertThat(result.emittedEvents())
          .as(
              "动作 %s（%s）应命中分支 %d，事件集合应与该分支声明一致",
              scenario.actionId(), scenario.targetKeyValue(), expected)
          .containsExactlyInAnyOrderElementsOf(declaredEvents);
    }
  }

  @Test
  @DisplayName("submitInspectionResult 的 HIT 与 MISS 两个分支在运行时都被走到")
  void hitAndMissBranchesAreBothExercised() {
    ContractSupport support = support();
    List<ContractSupport.Scenario> scenarios = support.scenarios("BR2");

    // HIT 分支：生成处置待办 + 解除布控审批单。
    ContractSupport.Scenario hit = scenarios.get(2);
    hit.setups().forEach(setup -> setup.run(support));
    ActionResult hitResult = support.execute(hit);

    assertThat(hitResult.emittedEvents())
        .as("HIT 分支应产出两个事件")
        .containsExactlyInAnyOrder("otp.task.completed", "disposal.task.created");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM pending_action WHERE source_action = ? AND action_id = ?"
                    + " AND target_key = ?",
                Integer.class,
                "submitInspectionResult",
                "createDisposalTask",
                hit.targetKeyValue()))
        .as("HIT 分支应生成处置待办")
        .isPositive();
    assertThat(
            approvalParamsContaining("closeControlOrder", "BR2-ORD-3"))
        .as("HIT 分支应生成解除布控审批单")
        .isNotEmpty();

    // MISS 分支：只产出完成事件，不生成待办与审批单。
    ContractSupport.Scenario miss = scenarios.get(3);
    miss.setups().forEach(setup -> setup.run(support));
    ActionResult missResult = support.execute(miss);

    assertThat(missResult.emittedEvents())
        .as("MISS 分支只产出完成事件")
        .containsExactly("otp.task.completed");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM pending_action WHERE source_action = ? AND action_id = ?"
                    + " AND target_key = ?",
                Integer.class,
                "submitInspectionResult",
                "createDisposalTask",
                miss.targetKeyValue()))
        .as("MISS 分支不应生成处置待办")
        .isZero();
    assertThat(
            approvalParamsContaining("closeControlOrder", "BR2-ORD-4"))
        .as("MISS 分支不应生成解除布控审批单")
        .isEmpty();
  }

  @Test
  @DisplayName("单分支动作的判据取自必填入参 —— 判据不存在时分支不可能命中")
  void singleBranchActionsJudgeOnRequiredParameter() {
    ContractSupport support = support();
    for (ActionTypeDef def : support.ontology().actionTypes().values()) {
      List<OutcomeBranch> branches = def.outcome().outcomes();
      if (branches.size() != 1) {
        continue;
      }
      ConditionDef when = branches.get(0).when();
      assertThat(when.operator())
          .as("动作 %s 的单分支判据应为存在性判据", def.id())
          .isEqualTo("exists");
      assertThat(when.value()).as("单分支的存在性判据应为 true").isEqualTo(true);
      assertThat(def.outcome().field())
          .as("单分支动作的判据应取自请求参数")
          .startsWith("request.");
    }
  }

  // ==================================================================
  // 工具
  // ==================================================================

  /**
   * 按判据路径构造探针请求。
   *
   * <p>判据路径形如 {@code request.result} / {@code target.status} ——
   * 探针取值必须放到路径所指的那个作用域里，否则路由器读到的是 null，
   * 测出来的「选中哪个分支」就没有意义。
   */
  private ActionRequest probeRequest(ActionTypeDef def, Object probe) {
    Map<String, Object> params = new HashMap<>();
    String field = def.outcome().field();
    if (field.startsWith("request.")) {
      params.put(field.substring("request.".length()), probe);
    }
    return new ActionRequest(def.id(), params, "idem-probe-" + def.id());
  }

  /** 构造探针上下文（{@code target.} 判据的取值放在目标快照里）。 */
  private ActionContext probeContext(ActionTypeDef def, ActionRequest request) {
    Map<String, Object> target = new HashMap<>();
    String field = def.outcome().field();
    if (field.startsWith("target.")) {
      target.put(field.substring("target.".length()), ContractSupport.NO_MATCH);
    }
    return new ActionContext("admin", "admin", Instant.now(), target, request.params());
  }

  /** 读生成路由器里的分支投影。 */
  private List<ActionBranchSpec> readBranches(ContractSupport support, String actionId) {
    try {
      Class<?> router = Class.forName(support.routerClassName(actionId));
      Field field = router.getDeclaredField("BRANCHES");
      field.setAccessible(true);
      @SuppressWarnings("unchecked")
      List<ActionBranchSpec> branches = (List<ActionBranchSpec>) field.get(null);
      return branches;
    } catch (ReflectiveOperationException e) {
      throw new AssertionError("无法读取动作 " + actionId + " 的分支投影", e);
    }
  }

  /**
   * 找出参数里带有指定取值的审批单 —— 审批单按动作 id 存，参数里才是具体对象。
   *
   * <p>按动作 id 统计会把别处的审批单算进来 —— 因此必须按参数里的具体对象过滤。
   */
  private List<String> approvalParamsContaining(String actionId, String value) {
    return jdbc.queryForList(
        "SELECT params_json FROM approval_request WHERE action_id = ? AND params_json LIKE ?",
        String.class,
        actionId,
        "%" + value + "%");
  }

  /** 调用生成路由器的 {@code route}。 */  private Object invokeRoute(
      ContractSupport support, String actionId, ActionRequest request, ActionContext context) {
    Object router = support.router(actionId);
    try {
      return router.getClass().getMethod("route", ActionRequest.class, ActionContext.class)
          .invoke(router, request, context);
    } catch (java.lang.reflect.InvocationTargetException e) {
      // 目标方法自己抛的异常要原样抛出 —— 包成 InvocationTargetException 会让断言看不清失败原因。
      Throwable cause = e.getCause();
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (cause instanceof Error error) {
        throw error;
      }
      throw new AssertionError("无法调用动作 " + actionId + " 的分支路由", e);
    } catch (ReflectiveOperationException e) {
      throw new AssertionError("无法调用动作 " + actionId + " 的分支路由", e);
    }
  }
}
