package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.OutcomeBranch;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 契约测试 4：事件集合与分支声明严格一致，且事件类型都在事件目录内。
 *
 * <p><b>为什么事件「多一个」和「少一个」都是事故</b>：事件是跨系统协作的唯一凭证。
 * 多发一个，下游会收到它没准备处理的事实（例如把「未命中」当成「命中」去建处置任务）；
 * 少发一个，下游会一直等一个永远不会来的事实（待办不推进、单子挂着）。
 * 两种失效都不会报错 —— 事件只是没发或多发了。因此本测试要求
 * <b>完全相等</b>，而不是「包含」。
 *
 * <p>另有一条治理线：事件类型必须落在冻结目录或待新增申请区内。
 * 自造一个事件类型等于绕过了 EventHub 的变更评审 ——
 * 契约测试在这里把住这条线，评审通过的申请单也由它盯着别漏交付。
 */
@SpringBootTest
class EventContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "event");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired org.springframework.context.ApplicationContext appContext;

  private ContractSupport support() {
    return new ContractSupport(jdbc, appContext);
  }

  // ==================================================================
  // 静态层：事件目录一致性
  // ==================================================================

  @Test
  @DisplayName("本体用到的每个事件类型都在冻结目录或待新增申请区内")
  void everyDeclaredEventIsInCatalog() {
    ContractSupport support = support();
    Set<String> known = knownEventTypes(support);

    for (ActionTypeDef def : support.ontology().actionTypes().values()) {
      for (OutcomeBranch branch : def.outcome().outcomes()) {
        for (var event : branch.events()) {
          assertThat(known)
              .as(
                  "动作 %s 的分支引用了事件 %s，但事件目录里没有 —— "
                      + "要么补进待新增申请区，要么改用既有事件类型",
                  def.id(), event.type())
              .contains(event.type());
        }
      }
    }
  }

  @Test
  @DisplayName("事件目录内部无重复 —— 冻结区与申请区的事件类型不重叠")
  void catalogHasNoDuplicates() {
    ContractSupport support = support();
    Set<String> frozen = new LinkedHashSet<>();
    for (var event : support.ontology().events().frozen()) {
      assertThat(frozen.add(event.eventType()))
          .as("冻结目录里事件 %s 重复了", event.eventType())
          .isTrue();
    }
    Set<String> pending = new LinkedHashSet<>();
    for (var event : support.ontology().events().pendingAddition()) {
      assertThat(pending.add(event.eventType()))
          .as("待新增申请区里事件 %s 重复了", event.eventType())
          .isTrue();
      assertThat(frozen)
          .as("事件 %s 同时出现在冻结区与申请区", event.eventType())
          .doesNotContain(event.eventType());
    }
  }

  @Test
  @DisplayName("待新增事件的申请理由不为空 —— 变更评审需要理由")
  void pendingEventsHaveReason() {
    ContractSupport support = support();
    for (var event : support.ontology().events().pendingAddition()) {
      assertThat(event.reason())
          .as("事件 %s 的申请理由不能为空", event.eventType())
          .isNotBlank();
      assertThat(event.proposedProducer())
          .as("事件 %s 必须指定拟定生产方", event.eventType())
          .isNotBlank();
      assertThat(event.proposedConsumers())
          .as("事件 %s 必须至少有一个消费者", event.eventType())
          .isNotEmpty();
    }
  }

  // ==================================================================
  // 静态层：变更申请单的交付
  // ==================================================================

  @Test
  @DisplayName("每个待新增事件都出现在变更申请单里 —— 申请单不能漏事件")
  void changeRequestDocumentCoversAllPendingEvents() {
    ContractSupport support = support();
    String document = readDocument(ContractSupport.DELIVERED_EVENT_DOC);
    for (var event : support.ontology().events().pendingAddition()) {
      assertThat(document)
          .as("变更申请单应包含事件 %s", event.eventType())
          .contains(event.eventType());
    }
  }

  @Test
  @DisplayName("交付到 docs/ 的变更申请单与生成物内容一致 —— 交付不是手抄")
  void deliveredDocumentMatchesGeneratedArtifact() {
    ContractSupport support = support();
    String generated = readDocument(ContractSupport.GENERATED_EVENT_DOC);
    String delivered = readDocument(ContractSupport.DELIVERED_EVENT_DOC);
    assertThat(delivered)
        .as("docs/event-change-requests.md 应与生成物一致（交付物过期了）")
        .isEqualTo(generated);
  }

  @Test
  @DisplayName("变更申请单列出的事件都在待新增申请区内 —— 不多不少")
  void changeRequestDocumentHasNoExtraEvents() {
    ContractSupport support = support();
    Set<String> pending = new TreeSet<>();
    for (var event : support.ontology().events().pendingAddition()) {
      pending.add(event.eventType());
    }

    String document = readDocument(ContractSupport.DELIVERED_EVENT_DOC);
    Set<String> mentioned = new LinkedHashSet<>();
    for (String line : document.split("\n")) {
      String trimmed = line.trim();
      if (trimmed.startsWith("- 事件类型（eventType）：")) {
        mentioned.add(trimmed.substring("- 事件类型（eventType）：".length()).trim());
      }
    }
    assertThat(mentioned).as("变更申请单里的事件清单应与待新增申请区一致").isEqualTo(pending);
  }

  // ==================================================================
  // 运行时层：实际发出的事件与分支声明严格相等
  // ==================================================================

  @Test
  @DisplayName("实际发出的事件与分支声明完全一致 —— 不多不少、顺序一致")
  void emittedEventsMatchBranchDeclaration() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("EV")) {
      scenario.setups().forEach(setup -> setup.run(support));

      ActionResult result = support.execute(scenario);

      List<OutcomeBranch> branches = support.action(scenario.actionId()).outcome().outcomes();
      OutcomeBranch branch = branches.get(scenario.expectedBranch());
      List<String> declared = new ArrayList<>();
      for (var event : branch.events()) {
        declared.add(event.type());
      }

      assertThat(result.emittedEvents())
          .as("动作 %s（%s）实际发出的事件应与分支声明完全一致",
              scenario.actionId(), scenario.targetKeyValue())
          .containsExactlyElementsOf(declared);
    }
  }

  @Test
  @DisplayName("事件类型在一次执行内不重复 —— 同名事件两次发出等于契约没写清")
  void emittedEventsHaveNoDuplicates() {
    ContractSupport support = support();
    for (ContractSupport.Scenario scenario : support.scenarios("EV2")) {
      scenario.setups().forEach(setup -> setup.run(support));

      ActionResult result = support.execute(scenario);

      assertThat(new LinkedHashSet<>(result.emittedEvents()))
          .as("动作 %s 的一次执行里出现了重复事件类型", scenario.actionId())
          .hasSameSizeAs(result.emittedEvents());
    }
  }

  @Test
  @DisplayName("所有动作的事件类型都能追溯到事件目录 —— 没有游离的事件")
  void allEmittedEventTypesTraceToCatalog() {
    ContractSupport support = support();
    Set<String> known = knownEventTypes(support);
    for (ContractSupport.Scenario scenario : support.scenarios("EV3")) {
      scenario.setups().forEach(setup -> setup.run(support));
      ActionResult result = support.execute(scenario);
      for (String type : result.emittedEvents()) {
        assertThat(known).as("事件 %s 不在事件目录内", type).contains(type);
      }
    }
  }

  // ==================================================================
  // 工具
  // ==================================================================

  /** 事件目录里所有已知的事件类型（冻结区 ∪ 待新增区）。 */
  private Set<String> knownEventTypes(ContractSupport support) {
    Set<String> known = new LinkedHashSet<>();
    for (var event : support.ontology().events().frozen()) {
      known.add(event.eventType());
    }
    for (var event : support.ontology().events().pendingAddition()) {
      known.add(event.eventType());
    }
    return known;
  }

  /** 读文本文件；不存在时给出明确的失败原因。 */
  private String readDocument(Path path) {
    Path resolved = path.toAbsolutePath().normalize();
    assertThat(Files.exists(resolved)).as("文件不存在: " + resolved).isTrue();
    try {
      return Files.readString(resolved, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new AssertionError("读取文件失败: " + resolved, e);
    }
  }
}
