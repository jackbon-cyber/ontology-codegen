package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.app.action.ActionApprovalPermissions;
import com.example.border.app.action.ActionExecutorRegistry;
import com.example.border.app.ontology.OntologyWorkspace;
import com.example.border.app.runtime.OntologyHotReloadService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试：本体<b>新增 / 删除动作</b>后的热加载行为。
 *
 * <h2>为什么单独一份</h2>
 *
 * <p>{@code OntologyHotReloadContractTest} 测的是「改规则」——
 * 动作还在，只是规则变了。那是最常见的场景。
 *
 * <p>本测试测的是<b>动作清单本身变了</b>。这带来一个别处没有的问题：
 * <b>执行入口注册表是生成物</b>，它的构造函数把动作清单<b>写死在编译期</b>。
 * 于是：
 * <ul>
 *   <li>本体<b>新增</b>动作 → 注册表里根本没有它的条目 → 调用方得到「动作不存在」，
 *       而本体里明明声明了它；</li>
 *   <li>本体<b>删除</b>动作 → 注册表里那个条目还在 → 它仍能调到，
 *       跑的是已被本体删除的旧规则 —— <b>半生效</b>。</li>
 * </ul>
 *
 * <p><b>半生效是最坏的失败模式</b>：没有人知道哪个动作还在按旧规则跑。
 * 本测试就是钉住「要么都跟上，要么都不动」。
 */
@SpringBootTest
class HotReloadActionSetContractTest extends IsolatedDatabaseTest {

  @org.springframework.test.context.DynamicPropertySource
  static void isolateDatabase(org.springframework.test.context.DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "hot_reload_action_set");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired ApplicationContext appContext;
  @Autowired OntologyHotReloadService hotReload;
  @Autowired OntologyWorkspace workspace;

  /** 本次测试新增的动作文件 —— 测完必须删除。 */
  private Path addedActionFile;

  /** 本次测试改动过的本体文件及其原始内容。 */
  private final Map<Path, String> touched = new LinkedHashMap<>();

  @AfterEach
  void restoreOntology() throws Exception {
    for (Map.Entry<Path, String> entry : touched.entrySet()) {
      Files.writeString(entry.getKey(), entry.getValue(), StandardCharsets.UTF_8);
    }
    touched.clear();
    if (addedActionFile != null) {
      Files.deleteIfExists(addedActionFile);
      addedActionFile = null;
    }
    // 无论成败，最后都要把运行时恢复到干净状态 ——
    // 否则下一条测试会拿到被改过的本体。
    hotReload.reload(false);
  }

  private ActionExecutorRegistry registry() {
    return appContext.getBean(ActionExecutorRegistry.class);
  }

  // ==================================================================
  // 1. 新增动作 → 立刻可调用
  // ==================================================================

  @Test
  @DisplayName("本体新增动作并重载后，该动作立刻可调用 —— 不需要重新构建")
  void newlyAddedActionIsCallableAfterReload() throws Exception {
    // 前置：注册表里没有这个动作。
    assertThat(registry().contains("probeHotAction")).isFalse();

    // 新增动作文件 + 在 ontology.yaml 里声明它。
    Path actionFile =
        workspace.root().resolve("action-types").resolve("probe-hot-action.yaml");
    Files.writeString(actionFile, PROBE_ACTION_YAML, StandardCharsets.UTF_8);
    addedActionFile = actionFile;

    Path entryFile = workspace.root().resolve("ontology.yaml");
    String entryOriginal = remember(entryFile);
    Files.writeString(
        entryFile,
        entryOriginal.replace(
            "  - mark-order-disposed.yaml",
            "  - mark-order-disposed.yaml\n  - probe-hot-action.yaml"),
        StandardCharsets.UTF_8);

    // 给角色加执行权 —— 否则本体校验会拦下（allow 与 roles 必须对齐）。
    Path rolesFile = workspace.root().resolve("roles.yaml");
    String rolesOriginal = remember(rolesFile);
    Files.writeString(
        rolesFile,
        rolesOriginal.replace(
            "execute:createInspectionTask, execute:assignInspectionTask,",
            "execute:createInspectionTask, execute:assignInspectionTask, execute:probeHotAction,"),
        StandardCharsets.UTF_8);

    // 重载。
    OntologyHotReloadService.ReloadOutcome outcome = hotReload.reload(false);
    assertThat(outcome.reload().addedActions()).contains("probeHotAction");

    // 关键断言：引擎认了它，<b>注册表也认了它</b>。
    // 只认前者的话，调用方会拿到「动作不存在」——本体声明了却调不了。
    assertThat(hotReload.status().interpretedActions()).contains("probeHotAction");
    assertThat(registry().contains("probeHotAction"))
        .as("新增动作必须被挂到执行入口注册表，否则调用方拿不到「动作不存在」")
        .isTrue();
    assertThat(registry().find("probeHotAction")).isNotNull();
    assertThat(registry().findApproved("probeHotAction")).isNotNull();
  }

  // ==================================================================
  // 2. 删除动作 → 立刻不可调用（不按旧规则继续跑）
  // ==================================================================

  @Test
  @DisplayName("本体删除动作并重载后，该动作立刻不可调用 —— 不会继续按旧规则执行")
  void removedActionIsNoLongerCallableAfterReload() throws Exception {
    // 用<b>探针动作</b>做删除测试，而不是删本体里的既有动作。
    //
    // <p><b>为什么</b>：删既有动作会连带打断别处的引用 ——
    // 生命周期流转（{@code lifecycle.transitions[].action}）会指向它，
    // 校验器会报「引用的 Action 未声明」，重载根本走不到换版那一步。
    // 探针动作没有任何人引用，删它只测「清单变了」这一件事。
    assertThat(registry().contains("probeHotAction")).isFalse();

    // 先加进来。
    Path actionFile =
        workspace.root().resolve("action-types").resolve("probe-hot-action.yaml");
    Files.writeString(actionFile, PROBE_ACTION_YAML, StandardCharsets.UTF_8);
    addedActionFile = actionFile;

    Path entryFile = workspace.root().resolve("ontology.yaml");
    String entryOriginal = remember(entryFile);
    Files.writeString(
        entryFile,
        entryOriginal.replace(
            "  - mark-order-disposed.yaml",
            "  - mark-order-disposed.yaml\n  - probe-hot-action.yaml"),
        StandardCharsets.UTF_8);

    Path rolesFile = workspace.root().resolve("roles.yaml");
    String rolesOriginal = remember(rolesFile);
    Files.writeString(
        rolesFile,
        rolesOriginal.replace(
            "execute:createInspectionTask, execute:assignInspectionTask,",
            "execute:createInspectionTask, execute:assignInspectionTask, execute:probeHotAction,"),
        StandardCharsets.UTF_8);

    hotReload.reload(false);
    assertThat(registry().contains("probeHotAction")).isTrue();

    // 再删掉它 —— 声明与文件一起消失。
    //
    // <p><b>文件也必须一起移走</b>：加载器会检查「本体目录里有未被 ontology.yaml
    // 声明的文件」—— 留着文件只摘声明，加载直接失败，那测的就不是「删除动作」了。
    String entryWithProbe = Files.readString(entryFile, StandardCharsets.UTF_8);
    Files.writeString(
        entryFile,
        entryWithProbe.replace("  - probe-hot-action.yaml", "  # removed-by-test"),
        StandardCharsets.UTF_8);
    Files.delete(actionFile);
    addedActionFile = null;

    OntologyHotReloadService.ReloadOutcome outcome = hotReload.reload(false);
    assertThat(outcome.reload().removedActions()).contains("probeHotAction");

    // 关键断言：注册表里的条目被摘除了。
    // 不摘除的话，它仍能调到，跑的是已被本体删除的旧规则 —— 半生效。
    assertThat(registry().contains("probeHotAction"))
        .as("被本体删除的动作必须从注册表摘除，否则仍按旧规则执行")
        .isFalse();
    assertThat(registry().find("probeHotAction")).isNull();
  }

  // ==================================================================
  // 3. 审批权限投影随热加载同步
  // ==================================================================

  @Test
  @DisplayName("热加载后审批权投影同步更新 —— 新增的审批权立刻生效")
  void approvalPermissionsFollowHotReload() throws Exception {
    // 前置：commander 没有 closeDisposalTask 的审批权（它是 R2，不需要审批）。
    assertThat(ActionApprovalPermissions.of("commander"))
        .doesNotContain("approve:closeDisposalTask");

    // 在本体里给它加一条审批权，然后重载。
    //
    // <p><b>为什么用「加」而不是「删」</b>：审批权清单由本体校验器守着 ——
    // 删掉某个 R3 动作唯一的审批权，会被「审批通道不可达」拦下，
    // 重载根本走不到换版那一步。加一条则不受影响，且同样验证了同步通路。
    Path rolesFile = workspace.root().resolve("roles.yaml");
    String rolesOriginal = remember(rolesFile);
    Files.writeString(
        rolesFile,
        rolesOriginal.replace(
            "approve:closeControlOrder,", "approve:closeControlOrder, approve:closeDisposalTask,"),
        StandardCharsets.UTF_8);

    hotReload.reload(false);

    assertThat(ActionApprovalPermissions.of("commander"))
        .as("审批权是热加载的一部分 —— 加了之后必须立刻生效")
        .contains("approve:closeDisposalTask");
  }

  // ==================================================================
  // 辅助
  // ==================================================================

  /** 记住一个本体文件的原始内容 —— 测完还原，并返回该内容供改写使用。 */
  private String remember(Path file) throws Exception {
    String content = Files.readString(file, StandardCharsets.UTF_8);
    touched.putIfAbsent(file, content);
    return content;
  }

  /** 探针动作的本体声明。 */
  private static final String PROBE_ACTION_YAML =
      """
      id: probeHotAction
      name: 热加载探针动作
      target: otp_control_order
      targetKey: order_code
      riskLevel: R1
      summary: >
        用于验证热加载新增的动作能否被调用。
      request:
        properties:
          - {name: order_code, type: string, required: true, description: 布控指令编号}
      authorization:
        allow: [duty_officer]
        deny: []
        requireApproval: false
      effects:
        update:
          object: otp_control_order
          set:
            status: {const: ACTIVE}
        create: []
        links: []
      outcome:
        field: request.order_code
        outcomes:
          - when: {exists: true}
            then:
              pendingActions: []
              requiredApproval: []
              events:
                - {type: otp.workflow.changed,
                   payload: {orderCode: {from: request.order_code}, status: {const: ACTIVE}}}
      audit:
        logFields: [order_code]
      """;
}
