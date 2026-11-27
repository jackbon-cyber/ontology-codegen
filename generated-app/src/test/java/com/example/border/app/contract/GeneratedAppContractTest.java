package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.border.app.mapper.ControlOrderMapper;
import com.example.border.app.mapper.VesselMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 生成物的运行时契约测试。
 *
 * <p>这些断言验证的是「生成物在真实运行时可用」，而不只是「生成物能编译」——
 * 编译通过但跑不起来的代码没有价值。
 *
 * <p><b>特别关注 Flyway</b>：迁移脚本落在 {@code target/classes/db/migration/}，
 * 只有真的在 classpath 上，Flyway 才能在启动时初始化数据库。若这一步失效，
 * 应用能启动但表不存在 —— 那是最难发现的失败方式。
 */
@SpringBootTest
class GeneratedAppContractTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "generated_app");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired VesselMapper vesselMapper;
  @Autowired ControlOrderMapper controlOrderMapper;

  @Test
  @DisplayName("迁移脚本在 classpath 上 —— Flyway 能找到它")
  void migrationScriptIsOnClasspath() {
    assertThat(getClass().getClassLoader().getResource("db/migration/V1__init.sql"))
        .as("迁移脚本必须能被 ClassLoader 找到，否则 Flyway 不会初始化数据库")
        .isNotNull();
  }

  @Test
  @DisplayName("Flyway 已在启动时建表 —— 本体的对象类型落成了真实表")
  void flywayCreatedTablesFromOntology() {
    // 本体声明的四个对象类型，各自一张表。
    assertThat(tableExists("otp_control_order")).as("otp_control_order 表应存在").isTrue();
    assertThat(tableExists("otp_vessel")).as("otp_vessel 表应存在").isTrue();
    assertThat(tableExists("otp_terminal")).as("otp_terminal 表应存在").isTrue();
    assertThat(tableExists("otp_disposal_task")).as("otp_disposal_task 表应存在").isTrue();
  }

  @Test
  @DisplayName("生成物在真实数据库上工作 —— 写入可读回，唯一约束生效")
  void generatedEntityPersistsAndReadsBack() {
    Long before = jdbc.queryForObject("SELECT COUNT(*) FROM otp_vessel", Long.class);

    // vesselId 必须避开种子数据里已有的取值（413567890 / 412345678）——
    // 否则唯一约束会在插入种子时先触发，测的就不是「唯一约束生效」而是「种子重放了」。
    insertVessel("01ARZ3NDEKTSV4RRFFQ69G5FAV", "999000111");

    Long after = jdbc.queryForObject("SELECT COUNT(*) FROM otp_vessel", Long.class);
    assertThat(after).isEqualTo(before + 1);

    // 唯一约束生效 —— 同一 identityKey 不得重复。
    assertThrows(
        DataIntegrityViolationException.class,
        () -> insertVessel("01ARZ3NDEKTSV4RRFFQ69G5FAW", "999000111"));
  }

  /** 插入一条 otp_vessel —— 共享属性是必填的，漏一个就会被 NOT NULL 约束拒绝。 */
  private void insertVessel(String id, String vesselId) {
    jdbc.update(
        "INSERT INTO otp_vessel (id, vessel_id, tenant_id, source_system, source_record_id,"
            + " valid_from, object_version, created_at, updated_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        id,
        vesselId,
        "default",
        "MDM",
        "SRC-" + vesselId,
        "2026-01-01T00:00:00",
        1,
        "2026-01-01T00:00:00",
        "2026-01-01T00:00:00");
  }

  @Test
  @DisplayName("MapStruct 生成的 Mapper 有 bean —— Controller 注入得到实现")
  void mapstructMappersAreBeans() {
    // 若注解处理器没生效，MapperImpl 不会生成，这两个 bean 就不存在。
    assertThat(vesselMapper).as("VesselMapper 应有实现类").isNotNull();
    assertThat(controlOrderMapper).as("ControlOrderMapper 应有实现类").isNotNull();
  }

  @Test
  @DisplayName("OpenAPI 契约在 classpath 上")
  void openApiContractIsOnClasspath() {
    assertThat(getClass().getClassLoader().getResource("openapi.yaml"))
        .as("OpenAPI 契约必须能被 ClassLoader 找到")
        .isNotNull();
  }

  /** 表是否存在。 */
  private boolean tableExists(String name) {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE UPPER(TABLE_NAME) = ?",
            Integer.class,
            name.toUpperCase());
    return count != null && count > 0;
  }
}
