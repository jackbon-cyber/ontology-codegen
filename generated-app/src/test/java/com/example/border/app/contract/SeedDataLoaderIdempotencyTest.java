package com.example.border.app.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.app.seed.SeedDataLoader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 种子装载器的幂等性与失败语义。
 *
 * <p><b>为什么单独测这两点</b>：装载器是启动路径上的代码，而启动只在演示前跑一次 ——
 * 它出错时没人能一眼看出是「装载器坏了」还是「种子本身坏了」。因此这两条必须在单测里钉死：
 *
 * <ul>
 *   <li><b>幂等</b>：重复装载不产生重复行 —— 否则重放一次演示数据就翻倍。
 *   <li><b>失败即失败</b>：种子与迁移脚本不一致时必须报错，不能静默跳过 —— 静默跳过只会让人
 *       在界面上看到空列表，却查不出原因。
 * </ul>
 */
@SpringBootTest
class SeedDataLoaderIdempotencyTest extends IsolatedDatabaseTest {

  /** 本测试类使用独立的内存库 —— 避免与其它测试类的数据互相污染。 */
  @DynamicPropertySource
  static void isolateDatabase(DynamicPropertyRegistry registry) {
    IsolatedDatabaseTest.isolate(registry, "seed_idempotency");
  }

  @Autowired JdbcTemplate jdbc;
  @Autowired SeedDataLoader loader;

  @Test
  @DisplayName("重复装载种子不产生重复行 —— 演示数据不会因为重放而翻倍")
  void reloadingSeedDoesNotDuplicateRows() throws Exception {
    // 先删掉种子行，让本测试不依赖「启动时是否已装载」——
    // 依赖启动顺序的测试会在别人改动启动路径时莫名其妙地变红。
    //
    // <b>删除顺序必须按外键依赖</b>：布控指令通过 matches_vessel_id 引用船舶、
    // 通过 generates_task_id 引用查验任务 —— 先删船或先删任务都会违反外键约束
    // （报 Referential integrity constraint violation）。
    // 先删「引用方」，再删「被引用方」。
    jdbc.update("DELETE FROM otp_control_order WHERE order_code LIKE 'ORD-2026-%'");
    jdbc.update("DELETE FROM otp_inspection_task WHERE task_code LIKE 'TASK-2026-%'");
    jdbc.update("DELETE FROM otp_vessel WHERE vessel_id IN ('413567890', '412345678')");

    int first = loader.load(new ClassPathResource(SeedDataLoader.SEED_RESOURCE));
    assertThat(first).as("首次装载应写入种子记录").isPositive();

    long vesselsAfterFirst = count("otp_vessel");
    long ordersAfterFirst = count("otp_control_order");

    int second = loader.load(new ClassPathResource(SeedDataLoader.SEED_RESOURCE));

    // 判重必须真的挡住了 —— 装载器自己报「写入了 0 行」，
    // 而不只是行数碰巧没变（若判重条件被写坏，行数照样可能不变）。
    assertThat(second).as("种子已存在时不应写入任何行").isZero();

    assertThat(count("otp_vessel"))
        .as("船舶行数不应因重放而增加")
        .isEqualTo(vesselsAfterFirst);
    assertThat(count("otp_control_order"))
        .as("布控指令行数不应因重放而增加")
        .isEqualTo(ordersAfterFirst);
  }

  @Test
  @DisplayName("种子里的列在表上不存在时报错 —— 不静默丢弃数据")
  void mismatchedSeedFailsLoudly() {
    String bogus =
        """
        {
          "tenant": "default",
          "objects": {
            "otp_vessel": [
              {
                "id": "01ARZ3NDEKTSV4RRFFQ69G5FFF",
                "vessel_id": "999999999",
                "no_such_column": "x",
                "tenant_id": "default",
                "source_system": "seed",
                "source_record_id": "x",
                "valid_from": "2026-01-01T00:00:00",
                "object_version": 1,
                "created_at": "2026-01-01T00:00:00",
                "updated_at": "2026-01-01T00:00:00"
              }
            ]
          }
        }
        """;

    assertThatThrownBy(() -> loader.loadFromString(bogus))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("no_such_column")
        .hasMessageContaining("otp_vessel");
  }

  /** 某张表里的行数。 */
  private long count(String table) {
    Long value = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    return value == null ? 0L : value;
  }
}
