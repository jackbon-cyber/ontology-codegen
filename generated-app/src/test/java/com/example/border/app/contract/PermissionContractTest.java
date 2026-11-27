package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.Ontology;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 契约测试 5：各角色的可执行 Action 集合与本体的 {@code authorization} 声明一致。
 *
 * <p><b>为什么这条必须成立</b>：权限是「谁能在什么条件下改动什么」的声明式表达。
 * 生成物若放宽或收窄了允许角色，治理规则就与本体分家 —— 而本体的角色声明是从
 * 源文档 §10.3 的 IAM 模型冻结下来的，分家等于绕过治理。
 *
 * <p>这里读的是生成执行器里的<b>声明投影</b>（{@code ALLOWED_ROLES} / {@code DENIED_ROLES}），
 * 而不是实际调用一遍 —— 调用一遍只能验一个角色一种情况，验不完。
 */
class PermissionContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "permission");
  }

  private static final Path ONTOLOGY_DIR = Path.of("..", "ontology").toAbsolutePath().normalize();

  @Test
  @DisplayName("每个动作的允许角色集合与本体 authorization 声明完全一致")
  void allowedRolesMatchOntology() {
    Ontology ontology = load();
    for (ActionTypeDef action : ontology.actionTypes().values()) {
      Class<?> executor = executorClass(action.id());
      assertThat(executor).as("动作 %s 应有对应的执行器类", action.id()).isNotNull();

      List<String> allowed = readStringList(executor, "ALLOWED_ROLES");
      List<String> denied = readStringList(executor, "DENIED_ROLES");

      List<String> declared = new ArrayList<>();
      List<String> declaredDenied = new ArrayList<>();
      if (action.hasAuthorization()) {
        declared.addAll(action.authorization().allow());
        declaredDenied.addAll(action.authorization().deny());
      }

      assertThat(allowed)
          .as("动作 %s 的允许角色应与本体声明一致", action.id())
          .containsExactlyInAnyOrderElementsOf(declared);
      assertThat(denied)
          .as("动作 %s 的拒绝角色应与本体声明一致", action.id())
          .containsExactlyInAnyOrderElementsOf(declaredDenied);
    }
  }

  @Test
  @DisplayName("R3 动作的 requireApproval 声明为真 —— 不可逆动作必须走审批通道")
  void r3ActionsRequireApproval() {
    Ontology ontology = load();
    for (ActionTypeDef action : ontology.actionTypes().values()) {
      if (!"R3".equals(action.riskLevel())) {
        continue;
      }
      assertThat(action.hasAuthorization())
          .as("R3 动作 %s 必须声明 authorization", action.id())
          .isTrue();
      assertThat(action.authorization().requireApproval())
          .as("R3 动作 %s 必须声明 requireApproval=true", action.id())
          .isTrue();
    }
  }

  @Test
  @DisplayName("非 R3 动作不声明 requireApproval —— 审批门只开在不可逆动作上")
  void nonR3ActionsDoNotRequireApproval() {
    Ontology ontology = load();
    for (ActionTypeDef action : ontology.actionTypes().values()) {
      if ("R3".equals(action.riskLevel()) || !action.hasAuthorization()) {
        continue;
      }
      assertThat(action.authorization().requireApproval())
          .as("非 R3 动作 %s 不应要求审批", action.id())
          .isFalse();
    }
  }

  /** 加载本体。 */
  private Ontology load() {
    return new OntologyLoader().load(ONTOLOGY_DIR);
  }

  /** 动作 id 到执行器类的映射。 */
  private Class<?> executorClass(String actionId) {
    String simple = capitalize(camel(actionId)) + "Executor";
    try {
      return Class.forName("com.example.border.app.action." + simple);
    } catch (ClassNotFoundException e) {
      return null;
    }
  }

  /** 首字母大写。 */
  private String capitalize(String value) {
    if (value == null || value.isEmpty()) {
      return value;
    }
    return Character.toUpperCase(value.charAt(0)) + value.substring(1);
  }

  /** 读生成执行器里的字符串列表常量。 */
  private List<String> readStringList(Class<?> type, String fieldName) {
    try {
      Field field = type.getDeclaredField(fieldName);
      field.setAccessible(true);
      Object value = field.get(null);
      assertThat(value).as("%s.%s 应是列表", type.getSimpleName(), fieldName).isInstanceOf(List.class);
      @SuppressWarnings("unchecked")
      List<String> list = (List<String>) value;
      return list;
    } catch (NoSuchFieldException e) {
      throw new AssertionError(type.getSimpleName() + " 缺少字段 " + fieldName, e);
    } catch (IllegalAccessException e) {
      throw new AssertionError("无法读取 " + type.getSimpleName() + "." + fieldName, e);
    }
  }

  /** 驼峰化。 */
  private String camel(String snake) {
    StringBuilder out = new StringBuilder();
    boolean upper = false;
    for (char c : snake.toCharArray()) {
      if (c == '_') {
        upper = true;
        continue;
      }
      out.append(upper ? Character.toUpperCase(c) : c);
      upper = false;
    }
    return out.toString();
  }
}
