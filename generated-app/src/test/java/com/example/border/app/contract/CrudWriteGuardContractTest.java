package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 契约测试：CRUD 写端点不是绕过 Action 的旁路。
 *
 * <h2>这条契约为什么存在</h2>
 *
 * <p>生成物为每个对象类型都产出 {@code POST / PUT / DELETE} 端点。
 * 若这些端点不鉴权，就存在一条<b>完整旁路</b>：直接 {@code PUT} 布控指令的状态，
 * 可以跳过 R3 人工审批闸门、跳过 Action 的规则校验、跳过审计留痕、跳过事件发布。
 *
 * <p>前面对 R3 治理做的全部工作，会在这条旁路上失效。所以它必须被关上，
 * 而且必须由测试守着 —— 旁路是那种「没人动它、它就一直在」的东西。
 *
 * <h2>两种关法</h2>
 *
 * <ol>
 *   <li><b>有写权限的对象</b>：端点存在，但调用方角色必须持有 {@code write:<对象id>}，
 *       否则返回 403 PERMISSION_DENIED。
 *   <li><b>无写权限的对象</b>（如布控指令）：端点<b>根本不存在</b>。
 *       没有端点可绕，才是真正的强制 —— 而不是「有个端点但谁都能调」。
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class CrudWriteGuardContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "crud_write_guard");
  }

  private static final Path ONTOLOGY_DIR = Path.of("..", "ontology").toAbsolutePath().normalize();

  @Autowired private MockMvc mockMvc;

  @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

  // ------------------------------------------------------------------
  // 落点一：写端点存在时，权限必须校验
  // ------------------------------------------------------------------

  @Test
  @DisplayName("直写查验任务：无 write 权限的角色返回 403")
  void writeWithoutPermissionIsRejected() throws Exception {
    String body =
        mockMvc
            .perform(
                post("/api/v1/otp-inspection-task")
                    .header("X-Role", "commander")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload()))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.errorCode").value("PERMISSION_DENIED"))
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(body).contains("PERMISSION_DENIED");
  }

  @Test
  @DisplayName("直写查验任务：无角色请求头同样被拒 —— 缺身份不等于有权限")
  void writeWithoutRoleHeaderIsRejected() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/otp-inspection-task")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload()))
        .andExpect(status().isForbidden());
  }

  @Test
  @DisplayName("直写查验任务：持有 write 权限的角色可以创建")
  void writeWithPermissionIsAllowed() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/otp-inspection-task")
                .header("X-Role", "inspector")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload("TASK-WRITE-OK-" + java.util.UUID.randomUUID())))
        .andExpect(status().isCreated());
  }

  @Test
  @DisplayName("直写查验任务：更新与删除同样要过权限校验")
  void updateAndDeleteAlsoCheckPermission() throws Exception {
    String id = createOne();

    mockMvc
        .perform(
            put("/api/v1/otp-inspection-task/{id}", id)
                .header("X-Role", "commander")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload()))
        .andExpect(status().isForbidden());

    mockMvc
        .perform(delete("/api/v1/otp-inspection-task/{id}", id).header("X-Role", "commander"))
        .andExpect(status().isForbidden());
  }

  // ------------------------------------------------------------------
  // 落点二：无写权限的对象，端点不存在
  // ------------------------------------------------------------------

  @Test
  @DisplayName("布控指令没有直写端点 —— 状态只能经 Action 变更")
  void controlOrderHasNoWriteEndpoints() throws Exception {
    // 布控指令的布控/解除布控都是 R3 动作，需人工审批 —— 直写会绕过闸门。
    mockMvc
        .perform(
            post("/api/v1/otp-control-order")
                .header("X-Role", "admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderCode\":\"X-1\",\"vesselId\":\"V-1\",\"controlType\":\"FUZAN\","
                    + "\"status\":\"ACTIVE\",\"effectiveFrom\":\"2026-11-01T00:00:00\","
                    + "\"tenantId\":\"default\",\"sourceSystem\":\"BORDER\","
                    + "\"sourceRecordId\":\"SRC-X\",\"objectVersion\":1}"))
        .andExpect(status().isMethodNotAllowed());

    mockMvc
        .perform(
            put("/api/v1/otp-control-order/{id}", "any-id")
                .header("X-Role", "admin")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderCode\":\"X-1\",\"vesselId\":\"V-1\",\"controlType\":\"FUZAN\","
                    + "\"status\":\"ACTIVE\",\"effectiveFrom\":\"2026-11-01T00:00:00\","
                    + "\"tenantId\":\"default\",\"sourceSystem\":\"BORDER\","
                    + "\"sourceRecordId\":\"SRC-X\",\"objectVersion\":1}"))
        .andExpect(status().isMethodNotAllowed());

    mockMvc
        .perform(delete("/api/v1/otp-control-order/{id}", "any-id").header("X-Role", "admin"))
        .andExpect(status().isMethodNotAllowed());
  }

  @Test
  @DisplayName("布控指令的读端点照常可用 —— 关掉的是写通道，不是查询")
  void controlOrderStillReadable() throws Exception {
    mockMvc.perform(get("/api/v1/otp-control-order")).andExpect(status().isOk());
  }

  // ------------------------------------------------------------------
  // 落点三：生成物与本体声明一致
  // ------------------------------------------------------------------

  @Test
  @DisplayName("生成物的直写权限投影与本体的 permissions.write 一致")
  void generatedProjectionMatchesOntology() {
    Ontology ontology = new OntologyLoader().load(ONTOLOGY_DIR);
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      List<String> declared = def.rolesFor(ObjectTypeDef.PERMISSION_WRITE);
      List<String> projected =
          com.example.border.app.support.ObjectWritePermissions.writersOf(def.id());

      assertThat(projected)
          .as("对象 %s 的直写角色投影应与本体一致", def.id())
          .containsExactlyInAnyOrderElementsOf(declared);
      assertThat(com.example.border.app.support.ObjectWritePermissions.isWritable(def.id()))
          .as("对象 %s 是否可直写应与本体一致", def.id())
          .isEqualTo(!declared.isEmpty());
    }
  }

  @Test
  @DisplayName("布控指令在本体里就没有写权限 —— 授权是从本体来的，不是代码里写死的")
  void controlOrderHasNoWritePermissionInOntology() {
    Ontology ontology = new OntologyLoader().load(ONTOLOGY_DIR);
    ObjectTypeDef controlOrder = ontology.objectTypes().get("otp_control_order");

    assertThat(controlOrder).isNotNull();
    assertThat(controlOrder.rolesFor(ObjectTypeDef.PERMISSION_WRITE)).isEmpty();
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 创建一条查验任务，返回其物理主键。 */
  private String createOne() throws Exception {
    String taskCode = "TASK-WRITE-GUARD-" + java.util.UUID.randomUUID();
    mockMvc
        .perform(
            post("/api/v1/otp-inspection-task")
                .header("X-Role", "inspector")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload(taskCode)))
        .andExpect(status().isCreated());
    // DTO 不含物理主键（主键由服务端生成，不回传给调用方），
    // 所以按身份键回查 —— 这也顺带验证了「创建后确实落库」。
    return jdbc.queryForObject(
        "select id from otp_inspection_task where task_code = ?", String.class, taskCode);
  }

  /** 合法的查验任务请求体 —— 必填字段齐了，才轮到权限校验说话。 */
  private String payload() {
    return payload("TASK-WRITE-GUARD");
  }

  /**
   * 构造合法的查验任务请求体。
   *
   * <p>{@code taskCode} 是身份键，库上有唯一索引 —— 同一测试类里多次创建必须用不同的值。
   */
  private String payload(String taskCode) {
    return "{\"taskCode\":\"" + taskCode + "\",\"taskType\":\"INSPECTION\","
        + "\"status\":\"PENDING\",\"tenantId\":\"default\",\"sourceSystem\":\"BORDER\","
        + "\"sourceRecordId\":\"SRC-" + taskCode + "\",\"objectVersion\":1}";
  }
}
