package com.example.border.ontology.dryrun;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.action.ActionContext;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.NotFoundException;
import com.example.border.ontology.action.ValidationException;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.runtime.InterpretedActionExecutor;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 试运行器 —— 「如果现在执行，会发生什么」的预演。
 *
 * <p><b>这个测试要回答的问题</b>：预演器能否在不改动任何状态的前提下，
 * 给出与执行器<b>一致</b>的结论？
 *
 * <p><b>为什么用真实本体</b>：夹具是为「校验器的某条规则」设计的，
 * 可能恰好缺字段、用例不完整。真实本体是线上要跑的那份。
 *
 * <p><b>覆盖的三条路径</b>：
 * <ol>
 *   <li><b>happy path</b> —— R1 动作全部关卡通过；
 *   <li><b>失败路径</b> —— 缺必填参数 / 角色无权 / 目标不存在；
 *   <li><b>R3 闸门</b> —— 预演要报「需审批」，而不是笼统的「不能做」。
 * </ol>
 */
class DryRunExecutorTest {

  /** 真实本体目录。 */
  private static final Path REAL_ONTOLOGY = Path.of("..", "ontology").toAbsolutePath().normalize();

  private static Ontology loadRealOntology() {
    return new OntologyLoader().load(REAL_ONTOLOGY);
  }

  private static ActionTypeDef actionDef(Ontology ontology, String actionId) {
    ActionTypeDef definition = ontology.actionTypes().get(actionId);
    assertThat(definition).as("本体里应有动作 %s", actionId).isNotNull();
    return definition;
  }

  // ==================================================================
  // 内存对象访问层
  // ==================================================================

  /**
   * 内存对象访问层 —— 记录所有写操作，用来断言「预演<b>没有</b>写任何东西」。
   *
   * <p>这条断言是本测试的核心：预演的价值全在于「不动数据」，
   * 一旦它偷偷改了对象，它给出的「后果预览」就不可信了。
   */
  private static final class RecordingObjects implements InterpretedActionExecutor.ObjectAccessor {
    private final Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
    private final List<String> writes = new ArrayList<>();

    RecordingObjects seed(String objectType, String key, Map<String, Object> attributes) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.putAll(attributes);
      rows.put(objectType + "|" + key, row);
      return this;
    }

    @Override
    public Object load(String objectType, String targetKey, Map<String, Object> params) {
      Object key = params.get(targetKey);
      Map<String, Object> row = rows.get(objectType + "|" + key);
      if (row == null) {
        throw new NotFoundException(
            "目标对象不存在: " + objectType + "[" + targetKey + "=" + key + "]");
      }
      return row;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> snapshot(Object target) {
      return new LinkedHashMap<>((Map<String, Object>) target);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void setProperty(Object target, String property, Object value) {
      writes.add("set:" + property);
      ((Map<String, Object>) target).put(property, value);
    }

    @Override
    public Object convert(String objectType, String property, Object raw) {
      return raw;
    }

    @Override
    public void save(Object target) {
      writes.add("save");
    }

    @Override
    public Object create(String objectType, Map<String, Object> attributes) {
      writes.add("create:" + objectType);
      return new LinkedHashMap<>(attributes);
    }

    @Override
    public void link(
        Object source,
        String linkTypeId,
        String targetObjectType,
        String targetKeyValue,
        String cardinality,
        String identityKey) {
      writes.add("link:" + linkTypeId);
    }
  }

  private static ActionContext context(String role) {
    return new ActionContext(role, role, Instant.now(), Map.of(), Map.of());
  }

  // ==================================================================
  // 1. happy path
  // ==================================================================

  @Test
  @DisplayName("R1 动作预演：全部关卡通过，且不改动任何状态")
  void dryRunOnR1ActionPassesAllStages() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");

    RecordingObjects objects =
        new RecordingObjects()
            .seed(
                "otp_disposal_task",
                "DT-001",
                row("task_code", "DT-001", "task_type", "DISPOSAL", "status", "PENDING",
                    "assignee_id", null));

    DryRunReport report =
        DryRunExecutor.of(definition, objects)
            .dryRun(
                new ActionRequest(
                    "startDisposalTask",
                    Map.of("task_code", "DT-001", "assignee_id", "P-007"),
                    "idem-1"),
                context("commander"));

    assertThat(report.executable()).as("R1 动作在参数、目标、规则、角色都合规时应可执行").isTrue();
    assertThat(report.findings()).allMatch(DryRunFinding::passed);

    // 后果预览：状态与处置人会被改。
    assertThat(report.propertyUpdates()).hasSize(2);
    assertThat(report.propertyUpdates())
        .anySatisfy(
            update -> {
              assertThat(update.property()).isEqualTo("status");
              assertThat(update.before()).isEqualTo("PENDING");
              assertThat(update.after()).isEqualTo("IN_PROGRESS");
            });
    assertThat(report.propertyUpdates())
        .anySatisfy(
            update -> {
              assertThat(update.property()).isEqualTo("assignee_id");
              assertThat(update.after()).isEqualTo("P-007");
            });

    // 分支命中，且事件已预演。
    assertThat(report.branch()).isNotNull();
    assertThat(report.branch().matched()).isTrue();
    assertThat(report.branch().events()).hasSize(1);
    assertThat(report.branch().events().get(0).type()).isEqualTo("otp.task.changed");
    assertThat(report.branch().events().get(0).payload())
        .containsEntry("taskId", "DT-001")
        .containsEntry("status", "IN_PROGRESS");

    // <b>核心断言</b>：预演一个字节都没写。
    assertThat(objects.writes).as("预演不得改动任何状态").isEmpty();
  }

  // ==================================================================
  // 2. 失败路径
  // ==================================================================

  @Test
  @DisplayName("缺必填参数：预演报 INVALID_ARGUMENT，且不抛异常")
  void dryRunReportsMissingRequiredParameter() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");
    RecordingObjects objects = new RecordingObjects();

    DryRunReport report =
        DryRunExecutor.of(definition, objects)
            .dryRun(
                new ActionRequest("startDisposalTask", Map.of("task_code", "DT-001"), "idem-1"),
                context("commander"));

    assertThat(report.executable()).isFalse();
    assertThat(report.firstFailure()).isPresent();
    assertThat(report.firstFailure().get().stage())
        .isEqualTo(DryRunFinding.STAGE_PARAMETER);
    assertThat(report.firstFailure().get().code()).isEqualTo("INVALID_ARGUMENT");
    assertThat(report.firstFailure().get().message()).contains("assignee_id");
    assertThat(objects.writes).isEmpty();
  }

  @Test
  @DisplayName("角色无权：预演报 PERMISSION_DENIED 并列出允许的角色")
  void dryRunReportsUnauthorizedRole() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");
    RecordingObjects objects =
        new RecordingObjects()
            .seed(
                "otp_disposal_task",
                "DT-001",
                row("task_code", "DT-001", "status", "PENDING"));

    DryRunReport report =
        DryRunExecutor.of(definition, objects)
            .dryRun(
                new ActionRequest(
                    "startDisposalTask",
                    Map.of("task_code", "DT-001", "assignee_id", "P-007"),
                    "idem-1"),
                context("inspector"));

    assertThat(report.executable()).isFalse();
    DryRunFinding failure =
        report.findings().stream()
            .filter(finding -> DryRunFinding.STAGE_AUTHORIZATION.equals(finding.stage()))
            .findFirst()
            .orElseThrow();
    assertThat(failure.passed()).isFalse();
    assertThat(failure.code()).isEqualTo("PERMISSION_DENIED");
    assertThat(failure.message()).contains("commander");
  }

  @Test
  @DisplayName("目标不存在：预演报 NOT_FOUND")
  void dryRunReportsMissingTarget() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");
    RecordingObjects objects = new RecordingObjects();

    DryRunReport report =
        DryRunExecutor.of(definition, objects)
            .dryRun(
                new ActionRequest(
                    "startDisposalTask",
                    Map.of("task_code", "DT-NOT-EXIST", "assignee_id", "P-007"),
                    "idem-1"),
                context("commander"));

    assertThat(report.executable()).isFalse();
    DryRunFinding failure =
        report.findings().stream()
            .filter(finding -> DryRunFinding.STAGE_TARGET.equals(finding.stage()))
            .findFirst()
            .orElseThrow();
    assertThat(failure.code()).isEqualTo("NOT_FOUND");
  }

  @Test
  @DisplayName("缺幂等键：写操作预演报 INVALID_ARGUMENT")
  void dryRunReportsMissingIdempotencyKey() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "startDisposalTask");
    RecordingObjects objects =
        new RecordingObjects()
            .seed(
                "otp_disposal_task",
                "DT-001",
                row("task_code", "DT-001", "status", "PENDING"));

    DryRunReport report =
        DryRunExecutor.of(definition, objects)
            .dryRun(
                new ActionRequest(
                    "startDisposalTask",
                    Map.of("task_code", "DT-001", "assignee_id", "P-007"),
                    null),
                context("commander"));

    assertThat(report.executable()).isFalse();
    DryRunFinding failure =
        report.findings().stream()
            .filter(finding -> DryRunFinding.STAGE_IDEMPOTENCY.equals(finding.stage()))
            .findFirst()
            .orElseThrow();
    assertThat(failure.code()).isEqualTo("INVALID_ARGUMENT");
    assertThat(failure.message()).contains("Idempotency-Key");
  }

  // ==================================================================
  // 3. R3 闸门
  // ==================================================================

  @Test
  @DisplayName("R3 动作预演：报「需审批」而不是笼统的「不能做」，但仍给出后果预览")
  void dryRunOnR3ActionReportsApprovalRequirement() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "closeControlOrder");

    RecordingObjects objects =
        new RecordingObjects()
            .seed(
                "otp_control_order",
                "CO-001",
                row("order_code", "CO-001", "status", "ACTIVE"));

    DryRunReport report =
        DryRunExecutor.of(definition, objects)
            .dryRun(
                new ActionRequest(
                    "closeControlOrder",
                    Map.of("order_code", "CO-001", "reason", "误布控"),
                    "idem-r3"),
                context("commander"));

    // R3 需要审批 → 直调不可执行。
    assertThat(report.executable()).isFalse();
    assertThat(report.requiresApproval()).isTrue();

    DryRunFinding riskGate =
        report.findings().stream()
            .filter(finding -> DryRunFinding.STAGE_RISK_GATE.equals(finding.stage()))
            .findFirst()
            .orElseThrow();
    assertThat(riskGate.passed()).isFalse();
    assertThat(riskGate.code()).isEqualTo("RISK_REQUIRES_APPROVAL");

    // <b>但后果照样算出来</b> —— 这正是审批人需要看的东西。
    assertThat(report.propertyUpdates())
        .anySatisfy(
            update -> {
              assertThat(update.property()).isEqualTo("status");
              assertThat(update.before()).isEqualTo("ACTIVE");
              assertThat(update.after()).isEqualTo("RELEASED");
            });
    assertThat(objects.writes).isEmpty();
  }

  // ==================================================================
  // 4. 创建型动作
  // ==================================================================

  @Test
  @DisplayName("创建型动作预演：不加载目标，预演出将新建的对象")
  void dryRunOnCreateActionPreviewsCreatedObject() {
    Ontology ontology = loadRealOntology();
    ActionTypeDef definition = actionDef(ontology, "createInspectionTask");
    RecordingObjects objects = new RecordingObjects();

    DryRunReport report =
        DryRunExecutor.of(definition, objects)
            .dryRun(
                new ActionRequest(
                    "createInspectionTask",
                    Map.of("task_code", "IT-001"),
                    "idem-create"),
                context("duty_officer"));

    assertThat(report.executable()).isTrue();
    assertThat(report.objectCreations()).hasSize(1);
    assertThat(report.objectCreations().get(0).objectType()).isEqualTo("otp_inspection_task");
    assertThat(report.objectCreations().get(0).attributes())
        .containsEntry("task_code", "IT-001")
        .containsEntry("status", "PENDING");
    assertThat(objects.writes).isEmpty();
  }

  // ==================================================================
  // 辅助
  // ==================================================================

  /** 构造一行可变属性（{@code Map.of} 不接受 null 值）。 */
  private static Map<String, Object> row(Object... keyValues) {
    Map<String, Object> row = new LinkedHashMap<>();
    for (int i = 0; i + 1 < keyValues.length; i += 2) {
      row.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
    }
    return row;
  }
}
