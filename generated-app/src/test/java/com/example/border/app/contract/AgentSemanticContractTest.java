package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.hamcrest.Matchers;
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
 * 契约测试：智能体的完整链路 —— 发现语义 → 查数据 → 沿关系遍历 → 预演后果。
 *
 * <p><b>这个测试要回答的问题</b>：智能体接到一个意图时，
 * 平台能不能提供它需要的<b>全部四步</b>，且这四步<b>连得起来</b>？
 *
 * <ol>
 *   <li><b>语义发现</b> —— 有哪些实体、什么关系、什么规则、能做什么动作；
 *   <li><b>查数据</b> —— 按业务条件取实例；
 *   <li><b>沿关系遍历</b> —— 从一个实例走到它关联的对象；
 *   <li><b>预演后果</b> —— 这个动作能不能做、做了会改什么。
 * </ol>
 *
 * <p><b>为什么从运行期取证</b>：这四步的每一环都可能「编译通过但运行不通」——
 * 目录投影出来是空的、查询绑错了实体、关系字段名对不上、预演读不到目标。
 * 这些都不是编译期检查能发现的，只能真跑一遍。
 *
 * <p><b>为什么用种子数据</b>：种子是「确定的、可断言的」——
 * 用种子的业务身份键定位，不依赖测试执行顺序。
 */
@SpringBootTest
@AutoConfigureMockMvc
class AgentSemanticContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "agent_semantic");
  }

  @Autowired MockMvc mockMvc;

  // ==================================================================
  // 1. 语义发现
  // ==================================================================

  @Test
  @DisplayName("语义目录带出实体、关系、动作 —— 智能体的第一个问题有答案")
  void schemaEndpointExposesFullSemanticCatalog() throws Exception {
    mockMvc
        .perform(get("/api/v1/agent/schema"))
        .andExpect(status().isOk())
        // 实体：带身份键、属性与状态机。
        .andExpect(jsonPath("$.objectTypes").isArray())
        .andExpect(jsonPath("$.objectTypes[?(@.id=='otp_vessel')].identityKeys[0]")
            .value("vessel_id"))
        .andExpect(jsonPath("$.objectTypes[?(@.id=='otp_vessel')].description").isNotEmpty())
        .andExpect(jsonPath("$.objectTypes[?(@.id=='otp_inspection_task')].lifecycle.transitions")
            .isArray())
        // 关系：带方向、基数与语义说明。
        .andExpect(jsonPath("$.linkTypes[?(@.id=='MATCHES_VESSEL')].source")
            .value("otp_control_order"))
        .andExpect(jsonPath("$.linkTypes[?(@.id=='MATCHES_VESSEL')].cardinality")
            .value("many_to_one"))
        .andExpect(jsonPath("$.linkTypes[?(@.id=='MATCHES_VESSEL')].description").isNotEmpty())
        // 动作：带入参、规则、授权与副作用。
        .andExpect(jsonPath("$.actions[?(@.id=='startDisposalTask')].parameters").isArray())
        .andExpect(jsonPath("$.actions[?(@.id=='startDisposalTask')].authorization.allow[0]")
            .value("commander"))
        .andExpect(jsonPath("$.actions[?(@.id=='closeControlOrder')].riskLevel").value("R3"))
        .andExpect(jsonPath("$.actions[?(@.id=='closeControlOrder')].requiresApproval").value(true))
        // 函数与角色 —— 「规则由哪个函数算出」「谁可以做」。
        .andExpect(jsonPath("$.functions[?(@.id=='hitControlRule')]").exists())
        .andExpect(jsonPath("$.roles[?(@.id=='commander')]").exists());
  }

  @Test
  @DisplayName("单个对象类型的语义视图带出它的关系与可执行动作")
  void objectTypeEndpointExposesLinksAndActions() throws Exception {
    mockMvc
        .perform(get("/api/v1/agent/object-types/otp_control_order"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.objectType.id").value("otp_control_order"))
        .andExpect(jsonPath("$.links[?(@.id=='MATCHES_VESSEL')]").exists())
        .andExpect(jsonPath("$.links[?(@.id=='GENERATES_TASK')]").exists())
        .andExpect(jsonPath("$.actions[?(@.id=='closeControlOrder')]").exists());
  }

  @Test
  @DisplayName("查不到的对象类型返回 404，不是空结果")
  void unknownObjectTypeReturnsNotFound() throws Exception {
    mockMvc
        .perform(get("/api/v1/agent/object-types/otp_not_exist"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.errorCode").value("NOT_FOUND"));
  }

  // ==================================================================
  // 2. 查数据
  // ==================================================================

  @Test
  @DisplayName("按业务属性筛选对象 —— 智能体不需要知道有哪个专用端点")
  void queryEndpointFiltersByBusinessProperty() throws Exception {
    mockMvc
        .perform(get("/api/v1/agent/objects/otp_control_order").param("status", "ACTIVE"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.objectType").value("otp_control_order"))
        .andExpect(jsonPath("$.results").isArray())
        .andExpect(jsonPath("$.results[0].properties.status").value("ACTIVE"))
        .andExpect(jsonPath("$.results[0].properties.order_code").isNotEmpty());
  }

  @Test
  @DisplayName("筛选无结果时返回空列表，不是报错")
  void queryWithNoMatchReturnsEmptyList() throws Exception {
    mockMvc
        .perform(get("/api/v1/agent/objects/otp_control_order").param("status", "NOT_A_STATUS"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.count").value(0))
        .andExpect(jsonPath("$.results").isEmpty());
  }

  @Test
  @DisplayName("按不存在的属性筛选直接报错 —— 静默忽略会让智能体以为「筛过了、没有」")
  void queryWithUnknownPropertyFails() throws Exception {
    mockMvc
        .perform(get("/api/v1/agent/objects/otp_control_order").param("no_such_field", "x"))
        .andExpect(status().isBadRequest());
  }

  // ==================================================================
  // 3. 沿关系遍历
  // ==================================================================

  @Test
  @DisplayName("沿关系遍历到关联对象 —— 「实体之间有什么关系」在运行时可走通")
  void traverseEndpointFollowsRelation() throws Exception {
    // 先取一条 ACTIVE 的布控指令。
    String orderId =
        mockMvc
            .perform(get("/api/v1/agent/objects/otp_control_order").param("status", "ACTIVE"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    // 从响应里取第一条记录的 id（种子数据是确定的，但用查询结果取更稳）。
    String id = extractFirstId(orderId);

    mockMvc
        .perform(get("/api/v1/agent/objects/otp_control_order/{id}/links/MATCHES_VESSEL", id))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.link").value("MATCHES_VESSEL"))
        .andExpect(jsonPath("$.results").isArray())
        .andExpect(jsonPath("$.results[0].objectType").value("otp_vessel"))
        .andExpect(jsonPath("$.results[0].properties.vessel_id").isNotEmpty());
  }

  @Test
  @DisplayName("遍历未绑定的关系报错 —— 不静默返回空列表")
  void traverseWithUnknownLinkFails() throws Exception {
    mockMvc
        .perform(get("/api/v1/agent/objects/otp_control_order/{id}/links/NOT_A_LINK", "X"))
        .andExpect(status().isBadRequest());
  }

  @Test
  @DisplayName("一对多关系也能遍历通 —— 外键在 source 侧，反向集合在 target 侧")
  void traverseFollowsOneToManyRelation() throws Exception {
    // GENERATES_TASK 是 one_to_many（source=control_order 多、target=inspection_task 一），
    // 外键落在 otp_control_order.generates_task_id 上。
    //
    // <b>这条断言守的是「种子里标了这条关系」</b>：外键列没被填充时，
    // 遍历接口不会报错，只会返回空列表 —— 那是「静默地没连上」，
    // 智能体会以为「这条指令没有派生出任务」，而真相是数据没建关系。
    String orderId = queryId("otp_control_order", "status", "ACTIVE");

    mockMvc
        .perform(get("/api/v1/agent/objects/otp_control_order/{id}/links/GENERATES_TASK", orderId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.link").value("GENERATES_TASK"))
        .andExpect(jsonPath("$.count").value(1))
        .andExpect(jsonPath("$.results[0].objectType").value("otp_inspection_task"))
        .andExpect(jsonPath("$.results[0].properties.task_code").isNotEmpty());
  }

  @Test
  @DisplayName("配对的反向关系也能遍历通 —— 同一份双向映射的另一端")
  void traverseFollowsPairedInverseRelation() throws Exception {
    // DERIVED_FROM_ORDER 与 GENERATES_TASK 互为 inverse，描述的是同一条边。
    // 反向侧不持外键，靠的是 source 侧的 @OneToMany 反向集合 ——
    // 所以反向遍历返回的是「所有指向它的指令」，可能多于一条。
    String taskId = queryId("otp_inspection_task", "task_code", "TASK-2026-001");

    mockMvc
        .perform(get("/api/v1/agent/objects/otp_inspection_task/{id}/links/DERIVED_FROM_ORDER", taskId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.link").value("DERIVED_FROM_ORDER"))
        .andExpect(jsonPath("$.count").value(1))
        .andExpect(jsonPath("$.results[0].objectType").value("otp_control_order"))
        .andExpect(jsonPath("$.results[0].properties.order_code").value("ORD-2026-001"));
  }

  @Test
  @DisplayName("一条指令的三条出边都走通 —— 智能体拿到的是完整的邻域，不是一条")
  void traverseReachesAllOutgoingRelations() throws Exception {
    // 一条布控指令的邻域有三条出边：命中船舶、属于辖区、派生任务。
    // 只通一条的话，智能体看到的上下文就是残缺的。
    String orderId = queryId("otp_control_order", "order_code", "ORD-2026-001");

    for (String link : new String[] {"MATCHES_VESSEL", "BELONGS_TO_WARD", "GENERATES_TASK"}) {
      mockMvc
          .perform(get("/api/v1/agent/objects/otp_control_order/{id}/links/{link}", orderId, link))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.count").value(org.hamcrest.Matchers.greaterThan(0)));
    }
  }

  // ==================================================================
  // 4. 预演后果
  // ==================================================================

  @Test
  @DisplayName("预演报告：能不能做、做了会改什么、走哪条分支")
  void dryRunEndpointReportsConsequences() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/agent/actions/startDisposalTask/dry-run")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Role", "commander")
                .header("Idempotency-Key", "agent-dry-run-1")
                .content(
                    """
                    {"params":{"task_code":"DISP-2026-001","assignee_id":"P001"}}"""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.executable").value(true))
        // 关卡结论：每一条 finding 都有 stage / passed / message。
        // 用「过滤结果数组」断言，而不是「过滤 + 标量下标」——
        // Jayway JsonPath 在 `$.findings[?(@.stage=='X')].passed[0]`
        // 这种「过滤后再取标量下标」的写法下会返回空数组（实测），
        // 断言会失败并报「No matching value」，看不出真实原因。
        .andExpect(jsonPath("$.findings[?(@.stage=='PARAMETER')]").isArray())
        .andExpect(jsonPath("$.findings[?(@.stage=='PARAMETER')].passed").value(true))
        .andExpect(jsonPath("$.findings[?(@.stage=='AUTHORIZATION')].passed").value(true))
        // 后果预览：状态会被改。
        .andExpect(jsonPath("$.propertyUpdates").isArray())
        .andExpect(jsonPath("$.propertyUpdates[?(@.property=='status')].after")
            .value("IN_PROGRESS"))
        // 分支命中，事件已预演。
        .andExpect(jsonPath("$.branch.matched").value(true))
        .andExpect(jsonPath("$.branch.events[0].type").value("otp.task.changed"));
  }

  @Test
  @DisplayName("预演不改动任何状态 —— 预演后再查，状态还是原样")
  void dryRunDoesNotMutateState() throws Exception {
    String before =
        mockMvc
            .perform(
                get("/api/v1/agent/objects/otp_disposal_task")
                    .param("task_code", "DISP-2026-001"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    mockMvc
        .perform(
            post("/api/v1/agent/actions/startDisposalTask/dry-run")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Role", "commander")
                .header("Idempotency-Key", "agent-dry-run-2")
                .content(
                    """
                    {"params":{"task_code":"DISP-2026-001","assignee_id":"P001"}}"""))
        .andExpect(status().isOk());

    String after =
        mockMvc
            .perform(
                get("/api/v1/agent/objects/otp_disposal_task")
                    .param("task_code", "DISP-2026-001"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(after).as("预演不得改动状态").isEqualTo(before);
  }

  @Test
  @DisplayName("角色无权时预演报 PERMISSION_DENIED，并列出允许的角色")
  void dryRunReportsUnauthorizedRole() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/agent/actions/startDisposalTask/dry-run")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Role", "inspector")
                .header("Idempotency-Key", "agent-dry-run-3")
                .content(
                    """
                    {"params":{"task_code":"DISP-2026-001","assignee_id":"P001"}}"""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.executable").value(false))
        .andExpect(jsonPath("$.findings[?(@.stage=='AUTHORIZATION')].code").value("PERMISSION_DENIED"))
        // 用 hasItem 而不是 containsString：jsonPath 的「标量期望值」写法会自动
        // 拆开单元素数组，但「匹配器」写法拿到的是原始数组 —— 对数组用
        // containsString 必然不匹配，报错还看不出是这个语义差异。
        .andExpect(jsonPath("$.findings[?(@.stage=='AUTHORIZATION')].message")
            .value(Matchers.hasItem(Matchers.containsString("commander"))));
  }

  @Test
  @DisplayName("R3 动作预演报「需审批」，但仍给出后果预览 —— 审批人要看的就是这个")
  void dryRunOnR3ActionReportsApprovalRequirement() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/agent/actions/closeControlOrder/dry-run")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Role", "commander")
                .header("Idempotency-Key", "agent-dry-run-4")
                .content(
                    """
                    {"params":{"order_code":"ORD-2026-001","reason":"误布控"}}"""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.executable").value(false))
        .andExpect(jsonPath("$.requiresApproval").value(true))
        .andExpect(jsonPath("$.findings[?(@.stage=='RISK_GATE')].code")
            .value("RISK_REQUIRES_APPROVAL"))
        // 后果照样算出来。
        .andExpect(jsonPath("$.propertyUpdates[?(@.property=='status')].after")
            .value("RELEASED"));
  }

  // ==================================================================
  // 辅助
  // ==================================================================

  /**
   * 从查询响应里取出第一条记录的 id。
   *
   * <p>用正则而不是 JSON 解析器 —— 避免为这一个断言引入依赖。
   * 响应结构是固定的（{@code results[0].properties.id}），正则够用。
   */
  private String extractFirstId(String json) {
    java.util.regex.Matcher matcher =
        java.util.regex.Pattern.compile("\"id\":\"([^\"]+)\"").matcher(json);
    assertThat(matcher.find()).as("查询结果里应至少有一条记录").isTrue();
    return matcher.group(1);
  }

  /**
   * 按属性筛选查一条记录，取它的主键。
   *
   * @param objectTypeId 对象类型 id
   * @param property 筛选属性名
   * @param value 筛选值
   * @return 主键（ULID）
   */
  private String queryId(String objectTypeId, String property, String value) throws Exception {
    String body =
        mockMvc
            .perform(get("/api/v1/agent/objects/{objectTypeId}", objectTypeId).param(property, value))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return extractFirstId(body);
  }
}
