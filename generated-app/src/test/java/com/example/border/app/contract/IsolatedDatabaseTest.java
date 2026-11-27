package com.example.border.app.contract;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 测试隔离基类 —— 给每个测试子类一个<b>独立的</b>内存数据库。
 *
 * <h2>为什么必须隔离</h2>
 *
 * <p>{@code application.yml} 里的 H2 库是 {@code jdbc:h2:mem:border;DB_CLOSE_DELAY=-1} ——
 * {@code DB_CLOSE_DELAY=-1} 让内存库在整个 JVM 生命周期内不销毁，而 Surefire 默认
 * 把所有测试类跑在<b>同一个 JVM</b> 里。于是所有测试类共享同一个库。
 *
 * <p>后果是<b>跨测试类的数据污染</b>：某个测试类为构造场景插入的辅助数据
 * （如 {@code ContractSupport.seedPerson} 插入的人员）会留在库里，
 * 被另一个测试类计数时一并算进去 ——
 * 「人员种子恰好 3 条」这类断言就会因为<b>别的测试类</b>而变红。
 *
 * <p>这类失败最难查：单跑一个测试类是绿的，全量跑是红的，且报错的断言与真正的
 * 插入点分属不同文件。
 *
 * <h2>隔离怎么做</h2>
 *
 * <p>每个测试子类用<b>自己的库名</b>。库名不同 ⇒ 表不同 ⇒ 数据不互通。
 * 代价是每个测试类都要重建一次表（Flyway 迁移），换来的是断言互不干扰。
 *
 * <p><b>不采用 {@code @DirtiesContext}</b>：它只保证上下文重建，不清理数据 ——
 * 数据仍在同一个库里，重建上下文后重新装载种子又会被唯一约束拒绝。
 *
 * <p><b>不采用「每个测试方法一个库」</b>：粒度过细，Flyway 迁移会被反复执行，
 * 测试时长翻数倍，而类级隔离已足够消除本项目实际存在的污染。
 *
 * <h2>为什么用静态方法</h2>
 *
 * <p>{@code @DynamicPropertySource} 标注的方法<b>必须是静态的</b>（Spring 的硬性要求）。
 * 静态方法拿不到 {@code getClass()}，因此库名由每个子类<b>显式声明</b> ——
 * 显式声明反而更好：一眼能看出每个测试类用哪个库，不必去猜。
 *
 * <p>子类只需写：
 *
 * <pre>{@code
 * @SpringBootTest
 * class FooTest extends IsolatedDatabaseTest {
 *   @DynamicPropertySource
 *   static void isolate(DynamicPropertyRegistry registry) {
 *     IsolatedDatabaseTest.isolate(registry, "foo");
 *   }
 * }
 * }</pre>
 */
public abstract class IsolatedDatabaseTest {

  /**
   * 把独立库名写进 Spring 属性源。
   *
   * @param registry 属性注册表
   * @param databaseName 库名（只允许字母、数字与下划线）
   */
  protected static void isolate(DynamicPropertyRegistry registry, String databaseName) {
    String name = "t_" + databaseName.replaceAll("[^a-zA-Z0-9_]", "_").toLowerCase(java.util.Locale.ROOT);
    registry.add(
        "spring.datasource.url",
        () -> "jdbc:h2:mem:" + name + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
  }
}
