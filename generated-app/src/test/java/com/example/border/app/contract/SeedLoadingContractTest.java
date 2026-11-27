package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 契约测试 9：种子数据在应用启动时真的进了数据库，且可经接口读出。
 *
 * <p><b>为什么这一条不能省</b>：OpenSpec §5.4 与 {@code ontology-codegen} 的
 * 「生成物可编译可启动」Requirement 都要求「启动后数据库中含已初始化的种子数据」
 * 并「可通过接口读取这些对象」。
 *
 * <p>种子 JSON 生成出来只是<b>半程</b> —— 没有人把它灌进库，界面就是空的，
 * 演示走不下去。而这种缺口不会被任何编译期检查发现：
 * 生成器产出 {@code seed/seed.json}、迁移脚本建好表，两边都「成功」，
 * 只有真正启动应用才暴露「表是空的」。
 *
 * <p><b>因此本测试从运行期取证</b>：不读文件，直接查库、直接调接口。
 *
 * <h2>为什么断言「种子行」而不是「总行数」</h2>
 *
 * <p>所有契约测试共享同一个 Spring 上下文与同一个内存 H2 库 ——
 * 别的测试类插入的行与种子行混在同一张表里。断言总行数就会随测试执行顺序漂移，
 * 变成一个「谁先跑谁倒霉」的脆弱测试。因此这里按<b>种子的业务身份键</b>定位，
 * 只断言属于种子的那几行。
 */
@SpringBootTest
@AutoConfigureMockMvc
class SeedLoadingContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "seed_loading");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired MockMvc mockMvc;

  @Test
  @DisplayName("启动后数据库里已有种子数据 —— 演示链路的第一段不是空的")
  void seedDataIsLoadedIntoDatabaseOnStartup() {
    assertThat(countWhere("otp_ward", "ward_code = 'W001'")).as("辖区种子").isEqualTo(1);
    assertThat(countWhere("otp_terminal", "terminal_code = 'T01'")).as("码头种子").isEqualTo(1);
    assertThat(countWhere("otp_person", "person_id IN ('P001','P002','P003')"))
        .as("人员种子")
        .isEqualTo(3);
    assertThat(countWhere("otp_vessel", "vessel_id IN ('413567890','412345678')"))
        .as("船舶种子")
        .isEqualTo(2);
    assertThat(countWhere("otp_control_order", "order_code IN ('ORD-2026-001','ORD-2026-002')"))
        .as("布控指令种子")
        .isEqualTo(2);
    assertThat(
            countWhere(
                "otp_inspection_task",
                "task_code IN ('TASK-2026-001','TASK-2026-002','TASK-2026-003')"))
        .as("查验任务种子")
        .isEqualTo(3);
    assertThat(countWhere("otp_disposal_task", "task_code = 'DISP-2026-001'"))
        .as("处置任务种子")
        .isEqualTo(1);
  }

  @Test
  @DisplayName("种子数据的字段值与本体声明一致 —— 不是随便塞进去的占位")
  void seededRowsCarryRealValues() {
    String vesselName =
        jdbc.queryForObject(
            "SELECT vessel_name FROM otp_vessel WHERE vessel_id = ?", String.class, "413567890");
    assertThat(vesselName).as("种子的船舶名应落库").isEqualTo("OCEAN MERCHANT");

    String orderStatus =
        jdbc.queryForObject(
            "SELECT status FROM otp_control_order WHERE order_code = ?",
            String.class,
            "ORD-2026-001");
    assertThat(orderStatus).as("种子的布控状态应落库").isEqualTo("ACTIVE");

    // 时间字段经类型转换后落库 —— 种子里的 ISO 文本不是字符串就该原样塞进 TIMESTAMP 列。
    Object verifiedAt =
        jdbc.queryForObject(
            "SELECT verified_at FROM otp_inspection_task WHERE task_code = ?",
            Object.class,
            "TASK-2026-003");
    assertThat(verifiedAt)
        .as("种子的时间字段应落成时间类型")
        .isInstanceOf(java.sql.Timestamp.class);
  }

  @Test
  @DisplayName("种子数据可通过接口读出 —— OpenSpec §5.4 明确要求的「可经接口读取」")
  void seedDataIsReadableThroughTheApi() throws Exception {
    // 断言种子的具体记录出现在列表里，而不是断言列表长度 ——
    // 列表里还有别的测试类插入的行，长度不是稳定判据。
    // 列表接口返回 Page —— 数据在 content 数组里。
    // （分页前是裸数组，分页后是 Page 形状；断言跟着接口契约走。）
    mockMvc
        .perform(get("/api/v1/otp-vessel"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[?(@.vesselId=='413567890')].vesselName")
            .value(org.hamcrest.Matchers.hasItem("OCEAN MERCHANT")));

    mockMvc
        .perform(get("/api/v1/otp-inspection-task"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[?(@.taskCode=='TASK-2026-003')].status")
            .value(org.hamcrest.Matchers.hasItem("DONE")));
  }

  /** 按条件统计行数。 */
  private long countWhere(String table, String condition) {
    Long value = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + condition, Long.class);
    return value == null ? 0L : value;
  }
}
