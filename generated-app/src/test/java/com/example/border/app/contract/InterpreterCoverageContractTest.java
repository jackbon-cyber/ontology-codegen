package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.app.action.ActionExecutorRegistry;
import com.example.border.app.runtime.InterpretedActionRouter;
import com.example.border.ontology.action.ActionExecutor;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.Ontology;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

/**
 * 契约测试：解释器接管的<b>全部</b>动作都必须行为等价。
 *
 * <p><b>为什么单独一份</b>：{@code InterpretedParityContractTest} 逐项对拍
 * {@code closeControlOrder} 一个动作 —— 它验证的是「解释器能不能正确执行一个动作」。
 * 本测试验证的是另一件事：<b>解释器接管的每一个动作都真的被接管了</b>。
 *
 * <p><b>为什么这件事重要</b>：热加载的前提是「改本体 → 重载 → 行为变」。
 * 若某个动作悄悄退回生成执行器，那么改它的 YAML 不会生效，
 * 而界面仍然会说「已重新加载」——
 * <b>那是最坏的失败模式：看起来生效了，实际没有</b>。
 *
 * <p><b>所以这里检查的是「谁在执行」，不是「执行结果对不对」</b>：
 * 结果对错由逐动作对拍负责，这里负责堵住「漏接管」这个口子。
 */
@SpringBootTest
class InterpreterCoverageContractTest extends IsolatedDatabaseTest {

  @org.springframework.test.context.DynamicPropertySource
  static void isolateDatabase(org.springframework.test.context.DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "interpreter_coverage");
  }

  @Autowired ApplicationContext appContext;

  /** 本体里声明的全部动作。 */
  private List<String> declaredActionIds() {
    Ontology ontology =
        appContext.getBean(com.example.border.app.runtime.RuntimeActionEngineFactory.class)
            .currentOntology();
    return List.copyOf(ontology.actionTypes().keySet());
  }

  @Test
  @DisplayName("本体的每一个动作都由运行时解释器接管 —— 没有任何动作悄悄退回生成执行器")
  void everyDeclaredActionIsInterpreted() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);
    List<String> declared = declaredActionIds();

    assertThat(declared).isNotEmpty();

    List<String> notInterpreted =
        declared.stream()
            .filter(actionId -> !(registry.find(actionId) instanceof InterpretedActionRouter))
            .toList();

    assertThat(notInterpreted)
        .as("这些动作没有走解释器 —— 改它们的 YAML 不会在重载后生效")
        .isEmpty();
  }

  @Test
  @DisplayName("每个动作在注册表里都有直调入口与审批通道入口")
  void everyActionHasBothEntryPoints() {
    ActionExecutorRegistry registry = appContext.getBean(ActionExecutorRegistry.class);

    for (String actionId : declaredActionIds()) {
      assertThat(registry.find(actionId)).as("%s 的直调入口", actionId).isNotNull();
      assertThat(registry.findApproved(actionId)).as("%s 的审批通道入口", actionId).isNotNull();
    }
  }

  @Test
  @DisplayName("生成执行器仍然并存 —— 对拍能力不能因为全量接管而丢失")
  void generatedExecutorsStillExist() {
    for (String actionId : declaredActionIds()) {
      String beanName =
          actionId.substring(0, 1).toLowerCase()
              + actionId.substring(1)
              + "Executor";
      ActionExecutor generated = appContext.getBean(beanName, ActionExecutor.class);
      assertThat(generated).as("%s 的生成执行器", actionId).isNotNull();
      assertThat(generated)
          .as("%s 的生成执行器不应被解释器覆盖掉", actionId)
          .isNotInstanceOf(InterpretedActionRouter.class);
    }
  }

  @Test
  @DisplayName("解释器认识的每个动作都声明了必需参数 —— 缺参数必报，而不是默默用空值")
  void everyInterpretedActionDeclaresRequiredParameters() {
    Ontology ontology =
        appContext.getBean(com.example.border.app.runtime.RuntimeActionEngineFactory.class)
            .currentOntology();
    for (Map.Entry<String, ActionTypeDef> entry : ontology.actionTypes().entrySet()) {
      ActionTypeDef definition = entry.getValue();
      assertThat(definition.hasRequest()).as("%s 声明了 request", entry.getKey()).isTrue();
      assertThat(definition.request().properties())
          .as("%s 的请求参数列表", entry.getKey())
          .isNotEmpty();
    }
  }
}
