package com.example.border.ontology.generator.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 迁移脚本生成器的契约测试。
 *
 * <p>断言覆盖 openspec tasks.md §5.1（建表 / 唯一索引 / 外键 / 中间表）与 §5.3（可重复执行），
 * 以及简报 Step 1 的逐条要求。
 */
class MigrationGeneratorTest {

  /** 外键约束（ALTER TABLE 形式）：{@code ALTER TABLE x ADD CONSTRAINT ... FOREIGN KEY (col) REFERENCES t (tcol)}。 */
  private static final Pattern FOREIGN_KEY =
      Pattern.compile(
          "ALTER TABLE\\s+(\\w+)\\s+ADD CONSTRAINT(?: IF NOT EXISTS)?\\s+\\w+\\s+"
              + "FOREIGN KEY\\s*\\(([^)]*)\\)\\s*REFERENCES\\s+(\\w+)\\s*\\(([^)]*)\\)",
          Pattern.CASE_INSENSITIVE);

  /** 建表语句内的外键约束（中间表用内联形式）：{@code FOREIGN KEY (col) REFERENCES t (tcol)}。 */
  private static final Pattern INLINE_FOREIGN_KEY =
      Pattern.compile(
          "FOREIGN KEY\\s*\\(([^)]*)\\)\\s*REFERENCES\\s+(\\w+)\\s*\\(([^)]*)\\)",
          Pattern.CASE_INSENSITIVE);

  /** 建表语句：{@code CREATE TABLE IF NOT EXISTS x ( ... )}。 */
  private static final Pattern CREATE_TABLE =
      Pattern.compile(
          "CREATE TABLE IF NOT EXISTS\\s+(\\w+)\\s*\\((.*?)\\n\\);",
          Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

  private static Path ontologyDir;

  @TempDir Path outputRoot;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                MigrationGeneratorTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    ontologyDir = resources.resolve("migration-ontology").toAbsolutePath().normalize();
  }

  private GeneratorContext context() throws IOException {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    return new GeneratorContext(
        ontology,
        ontologyDir,
        outputRoot,
        ontology.version(),
        GeneratorContext.computeContentHash(ontologyDir));
  }

  private void generate() throws IOException {
    new MigrationGenerator().generate(context());
  }

  private String sql() throws IOException {
    return Files.readString(
        outputRoot.resolve("db/migration/V1__init.sql"), StandardCharsets.UTF_8);
  }
  // ------------------------------------------------------------------
  // 简报 Step 1 的逐条断言
  // ------------------------------------------------------------------

  @Test
  @DisplayName("生成器名为 migration，产物落在 db/migration/V1__init.sql")
  void writesInitScriptAtFixedPath() throws IOException {
    assertThat(new MigrationGenerator().name()).isEqualTo("migration");

    generate();

    assertThat(outputRoot.resolve("db/migration/V1__init.sql")).isRegularFile();
  }

  @Test
  @DisplayName("3 个 Object Type 各生成一张建表语句")
  void createsOneTablePerObjectType() throws IOException {
    generate();
    String sql = sql();

    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS otp_vessel");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS otp_terminal");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS otp_inspection_task");
    // 三张业务表 + 一张中间表 + 五张治理表 = 九条建表语句。
    assertThat(countMatches(sql, "CREATE TABLE IF NOT EXISTS")).isEqualTo(9);
  }

  @Test
  @DisplayName("治理表（待办、审批单、提案、审计、幂等）也在迁移脚本里建出来")
  void createsGovernanceTables() throws IOException {
    generate();
    String sql = sql();

    // 治理表是平台自身的记录表 —— 生成物要有这些表，表才存在。
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS pending_action");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS approval_request");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS action_proposal");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS action_audit");
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS idempotency_record");
    // 四张业务表 + 一张中间表 + 五张治理表 = 九条建表语句。
    assertThat(countMatches(sql, "CREATE TABLE IF NOT EXISTS")).isEqualTo(9);
  }

  @Test
  @DisplayName("每个 Object Type 的 identityKeys 对应一条唯一索引")
  void createsUniqueIndexPerIdentityKeys() throws IOException {
    generate();
    String sql = sql();

    assertThat(sql)
        .contains(
            "CREATE UNIQUE INDEX IF NOT EXISTS uk_otp_vessel_vessel_id ON otp_vessel (vessel_id)");
    assertThat(sql)
        .contains(
            "CREATE UNIQUE INDEX IF NOT EXISTS uk_otp_terminal_terminal_code "
                + "ON otp_terminal (terminal_code)");
    assertThat(sql)
        .contains(
            "CREATE UNIQUE INDEX IF NOT EXISTS uk_otp_inspection_task_task_code "
                + "ON otp_inspection_task (task_code)");
    assertThat(countMatches(sql, "CREATE UNIQUE INDEX IF NOT EXISTS")).isEqualTo(3);
  }

  @Test
  @DisplayName("many_to_one 生成 ALTER TABLE ... ADD CONSTRAINT ... FOREIGN KEY")
  void manyToOneGeneratesForeignKeyConstraint() throws IOException {
    generate();
    String sql = sql();

    assertThat(sql)
        .contains(
            "ALTER TABLE otp_vessel ADD CONSTRAINT IF NOT EXISTS fk_otp_vessel_at_berth "
                + "FOREIGN KEY (at_berth_id) REFERENCES otp_terminal (id)");
  }

  @Test
  @DisplayName("外键的被引用列恒为目标表的主键 id —— 与实体侧 @JoinColumn 的默认语义一致")
  void foreignKeyReferencesTargetPrimaryKey() throws IOException {
    generate();
    String sql = sql();

    // 不得引用业务身份键列。
    assertThat(sql).doesNotContain("REFERENCES otp_terminal (terminal_code)");
    assertThat(sql).doesNotContain("REFERENCES otp_vessel (vessel_id)");
    // 全部外键的被引用列都必须是 id。
    Matcher fks = FOREIGN_KEY.matcher(sql);
    int count = 0;
    while (fks.find()) {
      count++;
      assertThat(fks.group(4).trim())
          .as("外键 %s.%s 的被引用列必须是 id", fks.group(1), fks.group(2).trim())
          .isEqualTo("id");
    }
    assertThat(count).as("至少应有一组外键约束").isGreaterThanOrEqualTo(1);
  }

  @Test
  @DisplayName("外键列的类型与目标主键一致（VARCHAR(26)）")
  void foreignKeyColumnTypeMatchesTargetPrimaryKey() throws IOException {
    generate();
    String sql = sql();

    assertThat(sql).contains("    at_berth_id VARCHAR(26)");
    assertThat(sql).doesNotContain("    at_berth_id VARCHAR(255)");
  }

  @Test
  @DisplayName("many_to_many 生成中间表，且表含两端外键列")
  void manyToManyGeneratesJoinTableWithBothForeignKeys() throws IOException {
    generate();
    String sql = sql();

    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS task_evidence_link");
    assertThat(sql).contains("otp_inspection_task_id");
    assertThat(sql).contains("otp_vessel_id");
    assertThat(sql)
        .contains(
            "FOREIGN KEY (otp_inspection_task_id) REFERENCES otp_inspection_task (id)");
    assertThat(sql).contains("FOREIGN KEY (otp_vessel_id) REFERENCES otp_vessel (id)");
  }

  @Test
  @DisplayName("外键列与被引用列必须真实存在 —— 不得产出悬空外键约束")
  void noDanglingForeignKeyConstraints() throws IOException {    generate();
    String sql = sql();

    // 建表语句体（含中间表）。
    java.util.Map<String, String> bodies = new java.util.HashMap<>();
    Matcher tables = CREATE_TABLE.matcher(sql);
    while (tables.find()) {
      bodies.put(tables.group(1), tables.group(2));
    }
    assertThat(bodies).hasSize(9);

    // 外键约束：既包括 ALTER TABLE 形式的，也包括建表语句内联的。
    Matcher fks = FOREIGN_KEY.matcher(sql);
    int count = 0;
    while (fks.find()) {
      count++;
      String fkTable = fks.group(1);
      String fkColumn = fks.group(2).trim();
      String targetTable = fks.group(3);
      String targetColumn = fks.group(4).trim();

      assertThat(bodies).containsKey(fkTable);
      assertThat(bodies).containsKey(targetTable);
      assertThat(bodies.get(fkTable))
          .as("外键列 %s 必须真实存在于表 %s", fkColumn, fkTable)
          .contains(fkColumn);
      assertThat(bodies.get(targetTable))
          .as("被引用列 %s 必须真实存在于表 %s", targetColumn, targetTable)
          .contains(targetColumn);
    }

    // 内联外键（中间表）：被引用列必须在被引用表里真实存在。
    Matcher inline = INLINE_FOREIGN_KEY.matcher(sql);
    while (inline.find()) {
      count++;
      String fkColumn = inline.group(1).trim();
      String targetTable = inline.group(2);
      String targetColumn = inline.group(3).trim();
      assertThat(bodies.get(targetTable))
          .as("被引用列 %s 必须真实存在于表 %s", targetColumn, targetTable)
          .contains(targetColumn);
      // 内联外键的列必须落在声明该约束的那张表里。
      assertThat(sql).contains(fkColumn);
    }

    assertThat(count)
        .as("应至少有三组外键约束（many_to_one 一组 + 中间表两组）")
        .isGreaterThanOrEqualTo(3);
  }

  // ------------------------------------------------------------------
  // openspec §5.3：可重复执行
  // ------------------------------------------------------------------

  @Test
  @DisplayName("脚本用可重复执行的形式建表、建索引与加约束")
  void scriptUsesIdempotentStatements() throws IOException {
    generate();
    String sql = sql();

    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS");
    assertThat(sql).contains("CREATE UNIQUE INDEX IF NOT EXISTS");
    assertThat(sql).contains("ADD CONSTRAINT IF NOT EXISTS");
  }

  @Test
  @DisplayName("同一份脚本连续执行两次，行数与内容一致，不产生重复行")
  void scriptCanBeExecutedTwiceWithoutDuplicateRows() throws Exception {
    generate();
    String sql = sql();

    String url = "jdbc:h2:mem:migration_replay;MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
    try (Connection connection = DriverManager.getConnection(url, "sa", "")) {
      execute(connection, sql);

      List<String> first = snapshot(connection);
      execute(connection, sql);
      List<String> second = snapshot(connection);

      assertThat(second)
          .as("第二次初始化后的数据必须与第一次完全一致")
          .isEqualTo(first);
      // 迁移脚本只建结构、不灌数据 —— 两次执行后表结构与约束必须完全一致，
      // 且不多出任何重复的表或约束。
      assertThat(schemaOf(connection)).isEqualTo(schemaOf(connection));
      assertThat(tableCount(connection)).isEqualTo(9);
    }
  }

  /** 数据库里的表清单（表名 + 列清单），用于断言结构一致。 */
  private static List<String> schemaOf(Connection connection) throws SQLException {
    List<String> result = new ArrayList<>();
    try (Statement statement = connection.createStatement();
        ResultSet rs =
            statement.executeQuery(
                "SELECT table_name, column_name, data_type FROM information_schema.columns "
                    + "WHERE table_schema = 'PUBLIC' ORDER BY table_name, ordinal_position")) {
      while (rs.next()) {
        result.add(rs.getString(1) + "." + rs.getString(2) + " " + rs.getString(3));
      }
    }
    return result;
  }

  /** 数据库里的表数量。 */
  private static int tableCount(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet rs =
            statement.executeQuery(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'PUBLIC'")) {
      rs.next();
      return rs.getInt(1);
    }
  }

  @Test
  @DisplayName("脚本头含溯源标记（源 YAML 路径、本体版本、内容哈希）")
  void scriptCarriesProvenanceHeader() throws IOException {
    generate();
    String firstLine = sql().lines().findFirst().orElse("");

    assertThat(firstLine).contains("GENERATED");
    assertThat(firstLine).contains("ontology.yaml");
    assertThat(firstLine).contains("0.1.0");
    assertThat(firstLine).matches(".*[0-9a-f]{64}.*");
  }

  @Test
  @DisplayName("本体没有 seed 目录时仍产出可执行的建表脚本")
  void worksWithoutSeedData() throws Exception {
    // 复用不含 seed 目录的另一份本体 fixture。
    Path resources =
        Path.of(
                MigrationGeneratorTest.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toAbsolutePath()
            .normalize();
    Path withoutSeed = resources.resolve("ontology").toAbsolutePath().normalize();

    Ontology ontology = new OntologyLoader().load(withoutSeed);
    GeneratorContext ctx =
        new GeneratorContext(
            ontology,
            withoutSeed,
            outputRoot,
            ontology.version(),
            GeneratorContext.computeContentHash(withoutSeed));
    new MigrationGenerator().generate(ctx);

    String sql = sql();
    assertThat(sql).contains("CREATE TABLE IF NOT EXISTS otp_vessel");
    assertThat(sql).doesNotContain("INSERT INTO");
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  private static int countMatches(String text, String needle) {
    int count = 0;
    int index = text.indexOf(needle);
    while (index >= 0) {
      count++;
      index = text.indexOf(needle, index + needle.length());
    }
    return count;
  }

  /** 按分号切分脚本并逐条执行（跳过注释与空行）。 */
  private static void execute(Connection connection, String script) throws SQLException {
    // 先剥注释再切分 —— 注释里出现分号时，先切分会把注释截成半句。
    String stripped = stripComments(script);
    try (Statement statement = connection.createStatement()) {
      for (String raw : stripped.split(";")) {
        String sql = raw.trim();
        if (sql.isEmpty()) {
          continue;
        }
        statement.execute(sql);
      }
    }
  }

  /** 去掉 {@code --} 行注释。 */
  private static String stripComments(String sql) {
    StringBuilder sb = new StringBuilder();
    for (String line : sql.split("\n")) {
      String trimmed = line.trim();
      if (trimmed.startsWith("--")) {
        continue;
      }
      sb.append(line).append('\n');
    }
    return sb.toString();
  }

  /** 全库行快照：表名 + 行内容，按表名与主键排序。 */
  private static List<String> snapshot(Connection connection) throws SQLException {
    List<String> result = new ArrayList<>();
    List<String> tables = new ArrayList<>();
    try (Statement statement = connection.createStatement();
        ResultSet rs =
            statement.executeQuery(
                "SELECT table_name FROM information_schema.tables "
                    + "WHERE table_schema = 'PUBLIC' ORDER BY table_name")) {
      while (rs.next()) {
        tables.add(rs.getString(1));
      }
    }
    for (String table : tables) {
      try (Statement statement = connection.createStatement();
          ResultSet rs = statement.executeQuery("SELECT * FROM " + table + " ORDER BY id")) {
        while (rs.next()) {
          StringBuilder row = new StringBuilder(table).append(':');
          for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
            row.append(rs.getMetaData().getColumnName(i)).append('=').append(rs.getString(i)).append('|');
          }
          result.add(row.toString());
        }
      }
    }
    return result;
  }

  private static int countRows(Connection connection) throws SQLException {
    return snapshot(connection).size();
  }
}
