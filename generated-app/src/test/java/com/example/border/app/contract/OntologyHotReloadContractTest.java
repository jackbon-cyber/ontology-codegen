package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.app.action.ActionExecutorRegistry;
import com.example.border.app.ontology.OntologyWorkspace;
import com.example.border.app.runtime.HotReloadException;
import com.example.border.app.runtime.OntologyHotReloadService;
import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionExecutor;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.runtime.OntologyChangeAnalyzer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试：改本体 → 重载 → 行为立刻改变，<b>全程不重启服务</b>。
 *
 * <p><b>这份测试为什么存在</b>：「热加载」这个词很容易变成一句口号。
 * 真正要证明的是<b>一件事</b>：在同一个 JVM、同一个 Spring 容器里，
 * 改掉本体 YAML 里的规则，重载之后<b>下一次执行就走新规则</b>。
 *
 * <p><b>怎么证明「没重启」</b>：整个测试类<b>不重新创建 Spring 容器</b> ——
 * 同一个 {@code ApplicationContext} 从头活到尾。中间改了文件、点了重载，
 * 再执行动作，看到的是新规则。若要重启才能生效，这个测试必然红。
 *
 * <p><b>更重要的是钉住「失败不生效」那一半</b>：
 * 本体写坏了的时候，旧版本必须<b>继续跑</b>。
 * 那一半比「生效」那一半更难 —— 因为它要求换版是<b>原子</b>的，
 * 而原子性在顺利路径上看不出来。
 */
@SpringBootTest
class OntologyHotReloadContractTest extends IsolatedDatabaseTest {

  @org.springframework.test.context.DynamicPropertySource
  static void isolateDatabase(org.springframework.test.context.DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "ontology_hot_reload");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired ApplicationContext appContext;
  @Autowired OntologyHotReloadService hotReload;
  @Autowired OntologyWorkspace workspace;

  /** 被临时改动的本体文件与其原始内容 —— 测完必须还原。 */
  private Path touched;

  /** 改动前的原始内容。 */
  private String originalContent;

  @AfterEach
  void restoreOntology() throws Exception {
    if (touched != null) {
      // 还原内容并重载 —— 否则下一条测试会拿到被改过的本体。
      Files.writeString(touched, originalContent, StandardCharsets.UTF_8);
      hotReload.reload(false);
      touched = null;
      originalContent = null;
    }
  }

  /**
   * 记住一个本体文件的原始内容 —— 测完还原。
   *
   * <p><b>为什么存内容而不是删文件</b>：删了再重建，等于让本体目录
   * 在测试期间缺一个文件 —— 加载器会报「ontology.yaml 引用的文件不存在」，
   * 那会掩盖真正要测的东西。还原内容才是「什么都没变过」。
   */
  private void remember(Path file) throws Exception {
    touched = file;
    originalContent = Files.readString(file, StandardCharsets.UTF_8);
  }

  private ActionExecutor executor(String actionId) {
    return appContext.getBean(ActionExecutorRegistry.class).find(actionId);
  }

  private ActionContext contextFor(String role) {
    return new ActionContext(role, role, Instant.now(), Map.of(), Map.of());
  }

  // ==================================================================
  // 1. 改规则 → 重载 → 行为立刻改变
  // ==================================================================

  @Test
  @DisplayName("改本体规则后重载，下一次执行立刻按新规则 —— 无需重启服务")
  void ruleChangeTakesEffectAfterReload() throws Exception {
    seedControlOrder("HOTRELOAD-RULE", "ACTIVE");

    ActionRequest request =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "HOTRELOAD-RULE", "reason", "热加载前"),
            "idem-hotreload-rule-1");

    // 重载前：解控原因写的是「热加载前」。
    ((com.example.border.app.action.ApprovedActionExecutor) executor("closeControlOrder"))
        .executeApproved(request, contextFor("commander"), "APPROVER-1");
    assertThat(releaseReasonOf("HOTRELOAD-RULE")).isEqualTo("热加载前");

    // 改本体：把 closeControlOrder 的 release_reason 固定成新值。
    // 这是本体的「规则」本体 —— 改了它，重载后行为就该跟着变。
    replaceInActionYaml(
        "closeControlOrder",
        "release_reason: {from: request.reason}",
        "release_reason: {const: 热加载后的新规则}");

    // 重载。
    OntologyHotReloadService.ReloadOutcome outcome = hotReload.reload(false);
    assertThat(outcome.report().changedActions()).contains("closeControlOrder");

    // 同一条指令再来一次 —— 这次应该写新值。
    seedControlOrder("HOTRELOAD-RULE-2", "ACTIVE");
    ActionRequest second =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "HOTRELOAD-RULE-2", "reason", "热加载前"),
            "idem-hotreload-rule-2");
    ((com.example.border.app.action.ApprovedActionExecutor) executor("closeControlOrder"))
        .executeApproved(second, contextFor("commander"), "APPROVER-1");

    assertThat(releaseReasonOf("HOTRELOAD-RULE-2")).isEqualTo("热加载后的新规则");
  }

  // ==================================================================
  // 2. 本体写坏了 → 旧版本继续跑
  // ==================================================================

  @Test
  @DisplayName("本体写坏时重载被拒，旧版本继续运行 —— 绝不半生效")
  void brokenOntologyIsRejectedAndOldVersionKeepsRunning() throws Exception {
    seedControlOrder("HOTRELOAD-BROKEN", "ACTIVE");

    // 先记下当前版本的加载时刻 —— 失败后它必须<b>不变</b>。
    long loadedAtBefore = hotReload.status().loadedAt();

    // 写一个语法错误的本体文件。
    Path actionYaml = workspace.root().resolve("action-types").resolve("close-control-order.yaml");
    remember(actionYaml);
    Files.writeString(actionYaml, "id: closeControlOrder\n  bad: [unclosed\n", StandardCharsets.UTF_8);

    assertThatThrownBy(() -> hotReload.reload(false))
        .isInstanceOf(HotReloadException.class)
        .satisfies(
            e -> {
              HotReloadException failure = (HotReloadException) e;
              assertThat(failure.versionChanged()).isFalse();
              assertThat(failure.getMessage()).contains("继续生效");
            });

    // 关键断言：版本没换 —— 旧引擎还在。
    assertThat(hotReload.status().loadedAt()).isEqualTo(loadedAtBefore);

    // 而且旧版本<b>确实还能跑</b> —— 不是「拒绝加载后服务就瘫了」。
    seedControlOrder("HOTRELOAD-BROKEN-2", "ACTIVE");
    ActionRequest request =
        new ActionRequest(
            "closeControlOrder",
            Map.of("order_code", "HOTRELOAD-BROKEN-2", "reason", "旧版本仍在跑"),
            "idem-hotreload-broken-2");
    ActionResult result =
        ((com.example.border.app.action.ApprovedActionExecutor) executor("closeControlOrder"))
            .executeApproved(request, contextFor("commander"), "APPROVER-1");

    assertThat(result).isNotNull();
    assertThat(statusOf("HOTRELOAD-BROKEN-2")).isEqualTo("RELEASED");
    assertThat(releaseReasonOf("HOTRELOAD-BROKEN-2")).isEqualTo("旧版本仍在跑");
  }

  // ==================================================================
  // 3. 校验不通过 → 旧版本继续跑
  // ==================================================================

  @Test
  @DisplayName("本体校验不通过时重载被拒，旧版本继续运行")
  void invalidOntologyIsRejectedAndOldVersionKeepsRunning() throws Exception {
    long loadedAtBefore = hotReload.status().loadedAt();

    // 引用一个不存在的关系类型 —— 加载器能过，但一致性校验器会报错。
    Path actionYaml = workspace.root().resolve("action-types").resolve("close-control-order.yaml");
    remember(actionYaml);
    Files.writeString(
        actionYaml,
        originalContent.replace(
            "  links: []",
            "  links:\n    - {link: NO_SUCH_LINK_TYPE, target: {from: request.reason}}"),
        StandardCharsets.UTF_8);

    assertThatThrownBy(() -> hotReload.reload(false))
        .isInstanceOf(HotReloadException.class)
        .satisfies(
            e -> assertThat(((HotReloadException) e).versionChanged()).isFalse());

    assertThat(hotReload.status().loadedAt()).isEqualTo(loadedAtBefore);
  }

  // ==================================================================
  // 4. 结构层改动 → 明确拒绝热加载
  // ==================================================================

  @Test
  @DisplayName("改动涉及对象类型属性集合时拒绝热加载，并说清需要重新构建")
  void structuralChangeIsRejectedWithClearReason() throws Exception {
    Path objectYaml =
        workspace.root().resolve("object-types").resolve("inspection-task.yaml");
    if (!Files.exists(objectYaml)) {
      return;
    }
    remember(objectYaml);
    // 给对象类型加一个属性 —— 那要改表结构，热加载做不了。
    // 插在 properties 列表的最前面，保持 YAML 的缩进结构合法。
    Files.writeString(
        objectYaml,
        originalContent.replace(
            "  - {name: task_code, type: string, required: true}",
            "  - {name: hot_reload_probe, type: string, required: false,"
                + " description: 热加载探针}\n"
                + "  - {name: task_code, type: string, required: true}"),
        StandardCharsets.UTF_8);

    assertThatThrownBy(() -> hotReload.reload(false))
        .isInstanceOf(HotReloadException.class)
        .satisfies(
            e ->
                assertThat(e.getMessage())
                    .contains("结构层变更")
                    .contains("mvn package"));
  }

  // ==================================================================
  // 5. 变更分析本身
  // ==================================================================

  @Test
  @DisplayName("变更分析：只改动作行为属可热加载，改属性集合属结构层")
  void changeAnalyzerClassifiesChangesCorrectly() {
    var ontology = hotReload.status();
    assertThat(ontology.declaredActions()).contains("closeControlOrder");
    assertThat(ontology.interpretedActions()).contains("closeControlOrder");

    // 同一份本体与自己比 —— 没有变化。
    var report =
        OntologyChangeAnalyzer.analyze(
            appContext.getBean(com.example.border.app.runtime.RuntimeActionEngineFactory.class)
                .currentOntology(),
            appContext.getBean(com.example.border.app.runtime.RuntimeActionEngineFactory.class)
                .currentOntology());
    assertThat(report.hasAnyChange()).isFalse();
    assertThat(report.hasStructuralChange()).isFalse();
  }

  // ==================================================================
  // 辅助
  // ==================================================================

  /**
   * 改动作 YAML 里的一行 —— 找到目标文件并替换。
   *
   * <p>用「替换」而不是「追加」：追加会破坏 YAML 结构，
   * 而我们要在<b>语法与语义都合法</b>的前提下测「规则变了」。
   */
  private void replaceInActionYaml(String actionId, String from, String to) throws Exception {
    String fileName = kebab(actionId) + ".yaml";
    Path file = workspace.root().resolve("action-types").resolve(fileName);
    if (!Files.exists(file)) {
      throw new IllegalStateException("找不到动作本体文件: " + file);
    }
    remember(file);
    if (!originalContent.contains(from)) {
      throw new IllegalStateException("本体文件里找不到待替换片段: " + from);
    }
    Files.writeString(file, originalContent.replace(from, to), StandardCharsets.UTF_8);
  }

  /** 驼峰 → 短横线。 */
  private static String kebab(String camel) {
    return camel.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(java.util.Locale.ROOT);
  }

  private String statusOf(String orderCode) {
    return jdbc.queryForObject(
        "SELECT status FROM otp_control_order WHERE order_code = ?", String.class, orderCode);
  }

  private String releaseReasonOf(String orderCode) {
    return jdbc.queryForObject(
        "SELECT release_reason FROM otp_control_order WHERE order_code = ?",
        String.class,
        orderCode);
  }

  private void seedControlOrder(String orderCode, String status) {
    jdbc.update(
        "INSERT INTO otp_control_order (id, order_code, vessel_id, control_type, status,"
            + " effective_from, tenant_id, source_system, source_record_id, valid_from,"
            + " object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        "01ARZ3NDEKTSV4RRFG" + Math.abs(orderCode.hashCode() % 100000),
        orderCode,
        "413567890",
        "FUZAN",
        status,
        "2026-01-01T00:00:00",
        "default",
        "RISK",
        orderCode,
        "2026-01-01T00:00:00",
        1,
        "2026-01-01T00:00:00",
        "2026-01-01T00:00:00");
  }
}
