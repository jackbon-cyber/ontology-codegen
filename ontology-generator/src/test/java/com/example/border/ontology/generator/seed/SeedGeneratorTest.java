package com.example.border.ontology.generator.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.loader.LoadException;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.Ontology;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 种子数据生成器的契约测试。
 *
 * <p>断言覆盖 openspec tasks.md §5.2（关系标注解析、共享属性自动填充）
 * 与 §5.3（重放幂等），以及简报 Step 2 的逐条要求。
 */
class SeedGeneratorTest {

  private static Path ontologyDir;

  @TempDir Path outputRoot;

  @BeforeAll
  static void locateFixture() throws Exception {
    Path resources =
        Path.of(
                SeedGeneratorTest.class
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
    new SeedGenerator().generate(context());
  }

  private String json() throws IOException {
    return Files.readString(outputRoot.resolve("seed/seed.json"), StandardCharsets.UTF_8);
  }

  /** 极简 JSON 解析 —— 只取我们需要的字段，避免引入 JSON 库依赖。 */
  private static Map<String, Object> parseJson(String text) {
    return new MiniJson(text).parseObject();
  }

  // ------------------------------------------------------------------
  // 简报 Step 2 的逐条断言
  // ------------------------------------------------------------------

  @Test
  @DisplayName("生成器名为 seed，产物落在 seed/seed.json")
  void writesSeedAtFixedPath() throws IOException {
    assertThat(new SeedGenerator().name()).isEqualTo("seed");

    generate();

    assertThat(outputRoot.resolve("seed/seed.json")).isRegularFile();
  }

  @Test
  @DisplayName("关系标注 at_berth: T01 解析为目标 terminal 记录的物理主键 id（而非 terminal_code 本身）")
  void relationAnnotationBecomesForeignKeyValue() throws IOException {
    generate();
    Map<String, Object> root = parseJson(json());

    Map<String, Object> objects = object(root, "objects");
    List<Object> vessels = list(objects, "otp_vessel");
    Map<String, Object> first = record(vessels, 0);

    // 外键列名由 RelationPlan 给出（关系 id 转 snake + _id）。
    // 被引用列恒为目标表的主键 id ⇒ 写入的是那条 terminal 记录的 ULID，不是业务身份键 T01。
    assertThat(first).containsEntry("at_berth_id", "01ARZ3NDEKTSV4RRFFQ69G5FAV");
    // 关系标注本身不是业务属性，不应原样出现在记录里。
    assertThat(first).doesNotContainKey("at_berth");
    // 业务属性照常保留。
    assertThat(first).containsEntry("vessel_id", "413567890");
    assertThat(first).containsEntry("vessel_name", "OCEAN MERCHANT");
  }

  @Test
  @DisplayName("第二条船的外键值指向 T02 对应的 terminal 记录主键")
  void eachRelationAnnotationResolvesToItsOwnTargetPrimaryKey() throws IOException {
    generate();
    Map<String, Object> root = parseJson(json());

    Map<String, Object> objects = object(root, "objects");
    List<Object> vessels = list(objects, "otp_vessel");

    assertThat(record(vessels, 0)).containsEntry("at_berth_id", "01ARZ3NDEKTSV4RRFFQ69G5FAV");
    assertThat(record(vessels, 1)).containsEntry("at_berth_id", "01ARZ3NDEKTSV4RRFFQ69G5FAW");
  }

  @Test
  @DisplayName("source_system 固定填为 seed")
  void sourceSystemIsFixedToSeed() throws IOException {
    generate();
    Map<String, Object> root = parseJson(json());

    Map<String, Object> objects = object(root, "objects");
    for (String table : List.of("otp_terminal", "otp_vessel", "otp_inspection_task")) {
      for (Object item : list(objects, table)) {
        assertThat(record(item)).containsEntry("source_system", "seed");
      }
    }
  }

  @Test
  @DisplayName("source_record_id 为对象类型 id + 序号（从 1 起）")
  void sourceRecordIdIsObjectTypeIdPlusIndex() throws IOException {
    generate();
    Map<String, Object> root = parseJson(json());

    Map<String, Object> objects = object(root, "objects");
    List<Object> vessels = list(objects, "otp_vessel");

    assertThat(record(vessels, 0)).containsEntry("source_record_id", "otp_vessel-1");
    assertThat(record(vessels, 1)).containsEntry("source_record_id", "otp_vessel-2");
    assertThat(record(list(objects, "otp_terminal"), 0))
        .containsEntry("source_record_id", "otp_terminal-1");
  }

  @Test
  @DisplayName("object_version 默认为 1")
  void objectVersionDefaultsToOne() throws IOException {
    generate();
    Map<String, Object> root = parseJson(json());

    Map<String, Object> objects = object(root, "objects");
    for (String table : List.of("otp_terminal", "otp_vessel", "otp_inspection_task")) {
      for (Object item : list(objects, table)) {
        assertThat(record(item)).containsEntry("object_version", 1);
      }
    }
  }

  @Test
  @DisplayName("created_at 与 updated_at 为固定常量字符串")
  void timestampsAreFixedConstants() throws IOException {
    generate();
    Map<String, Object> root = parseJson(json());

    Map<String, Object> objects = object(root, "objects");
    for (String table : List.of("otp_terminal", "otp_vessel", "otp_inspection_task")) {
      for (Object item : list(objects, table)) {
        assertThat(record(item)).containsEntry("created_at", "2026-01-01T00:00:00");
        assertThat(record(item)).containsEntry("updated_at", "2026-01-01T00:00:00");
      }
    }
  }

  @Test
  @DisplayName("每条记录都带显式的合法 ULID 主键")
  void everyRecordCarriesExplicitUlidPrimaryKey() throws IOException {
    generate();
    Map<String, Object> root = parseJson(json());

    Map<String, Object> objects = object(root, "objects");
    for (String table : List.of("otp_terminal", "otp_vessel", "otp_inspection_task")) {
      for (Object item : list(objects, table)) {
        Object id = record(item).get("id");
        assertThat(id).as("%s 的记录必须带主键", table).isNotNull();
        assertThat(String.valueOf(id))
            .as("%s 的主键必须是 26 字符 Crockford Base32", table)
            .hasSize(26)
            .matches("[0123456789ABCDEFGHJKMNPQRSTVWXYZ]{26}");
      }
    }
  }

  @Test
  @DisplayName("种子文件缺 tenant 时报错")
  void missingTenantIsRejected() throws IOException {
    Path broken = writeSeed("objects:\n  otp_terminal: []\n");

    assertThatThrownBy(() -> new SeedGenerator().render(context(), broken))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("tenant");
  }

  @Test
  @DisplayName("主键缺失时报错 —— 不静默接受，也不自行生成")
  void missingPrimaryKeyIsRejected() throws IOException {
    Path broken =
        writeSeed(
            "tenant: default\n"
                + "objects:\n"
                + "  otp_terminal:\n"
                + "    - {terminal_code: T01}\n");

    assertThatThrownBy(() -> new SeedGenerator().render(context(), broken))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("主键");
  }

  @Test
  @DisplayName("主键不是合法 ULID 时报错")
  void invalidUlidPrimaryKeyIsRejected() throws IOException {
    Path broken =
        writeSeed(
            "tenant: default\n"
                + "objects:\n"
                + "  otp_terminal:\n"
                + "    - {id: not-a-ulid, terminal_code: T01}\n");

    assertThatThrownBy(() -> new SeedGenerator().render(context(), broken))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("ULID");
  }

  @Test
  @DisplayName("ULID 含被排除的字母（I/L/O/U）时报错")
  void ulidWithExcludedLettersIsRejected() throws IOException {
    Path broken =
        writeSeed(
            "tenant: default\n"
                + "objects:\n"
                + "  otp_terminal:\n"
                + "    - {id: 01ARZ3NDEKTSV4RRFFQ69G5FAI, terminal_code: T01}\n");

    assertThatThrownBy(() -> new SeedGenerator().render(context(), broken))
        .isInstanceOf(LoadException.class)
        .hasMessageContaining("ULID");
  }

  // ------------------------------------------------------------------
  // openspec §5.3：重放幂等
  // ------------------------------------------------------------------

  @Test
  @DisplayName("同一份 seed.yaml 两次生成的 seed.json 逐字节一致")
  void generatedSeedIsByteIdenticalAcrossRuns() throws IOException {
    generate();
    byte[] first = Files.readAllBytes(outputRoot.resolve("seed/seed.json"));

    // 换一个输出目录再生成一次 —— 证明不依赖输出路径、时刻或随机数。
    Path otherRoot = Files.createTempDirectory("seed-second");
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    new SeedGenerator()
        .generate(
            new GeneratorContext(
                ontology,
                ontologyDir,
                otherRoot,
                ontology.version(),
                GeneratorContext.computeContentHash(ontologyDir)));
    byte[] second = Files.readAllBytes(otherRoot.resolve("seed/seed.json"));

    assertThat(second).as("同一份种子两次生成必须逐字节一致").isEqualTo(first);
  }

  @Test
  @DisplayName("连续初始化两次，行数与内容一致，不产生重复行")
  void replayTwiceProducesIdenticalRowsWithoutDuplicates() throws Exception {
    generate();
    new com.example.border.ontology.generator.migration.MigrationGenerator().generate(context());

    String url = "jdbc:h2:mem:seed_replay;MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
    try (java.sql.Connection connection =
        java.sql.DriverManager.getConnection(url, "sa", "")) {
      // 先建表（迁移脚本），再灌种子 —— 模拟应用启动的先后顺序。
      executeScript(connection, migrationSql());

      initialize(connection);
      List<String> afterFirst = snapshot(connection);
      initialize(connection);
      List<String> afterSecond = snapshot(connection);

      assertThat(afterFirst).as("种子应当真的落库了").isNotEmpty();
      assertThat(afterSecond)
          .as("第二次初始化后的数据必须与第一次完全一致（不产生重复行）")
          .isEqualTo(afterFirst);
      assertThat(afterFirst.size())
          .as("行数不应因重放而增加")
          .isEqualTo(countRows(afterFirst));
    }
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 迁移脚本内容（建表用）。 */
  private String migrationSql() throws IOException {
    return Files.readString(
        outputRoot.resolve("db/migration/V1__init.sql"), StandardCharsets.UTF_8);
  }

  /** 按分号切分脚本并逐条执行（跳过注释与空行）。 */
  private static void executeScript(java.sql.Connection connection, String script)
      throws Exception {
    // 先剥注释再切分 —— 注释里出现分号时，先切分会把注释截成半句。
    String stripped = stripComments(script);
    try (java.sql.Statement statement = connection.createStatement()) {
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

  /** 全部行数。 */
  private static int countRows(List<String> snapshot) {
    return snapshot.size();
  }

  /** 把 seed.json 的记录灌进 H2 —— 模拟应用启动时的种子初始化。 */
  private void initialize(java.sql.Connection connection) throws Exception {
    Map<String, Object> root = parseJson(json());
    Map<String, Object> objects = object(root, "objects");
    for (Map.Entry<String, Object> entry : objects.entrySet()) {
      String table = entry.getKey();
      for (Object item : list(objects, table)) {
        Map<String, Object> record = record(item);
        List<String> columns = new ArrayList<>(record.keySet());
        List<String> placeholders = new ArrayList<>();
        for (String column : columns) {
          placeholders.add("?");
        }
        String sql =
            "INSERT INTO "
                + table
                + " ("
                + String.join(", ", columns)
                + ") SELECT "
                + String.join(", ", placeholders)
                + " FROM (SELECT 1) AS _d WHERE NOT EXISTS (SELECT 1 FROM "
                + table
                + " WHERE id = ?)";
        try (java.sql.PreparedStatement ps = connection.prepareStatement(sql)) {
          int index = 1;
          for (String column : columns) {
            ps.setObject(index++, record.get(column));
          }
          ps.setObject(index, record.get("id"));
          ps.executeUpdate();
        }
      }
    }
  }

  /** 全库行快照。 */
  private static List<String> snapshot(java.sql.Connection connection) throws Exception {
    List<String> result = new ArrayList<>();
    List<String> tables = new ArrayList<>();
    try (java.sql.Statement statement = connection.createStatement();
        java.sql.ResultSet rs =
            statement.executeQuery(
                "SELECT table_name FROM information_schema.tables "
                    + "WHERE table_schema = 'PUBLIC' ORDER BY table_name")) {
      while (rs.next()) {
        tables.add(rs.getString(1));
      }
    }
    for (String table : tables) {
      try (java.sql.Statement statement = connection.createStatement();
          java.sql.ResultSet rs = statement.executeQuery("SELECT * FROM " + table + " ORDER BY id")) {
        while (rs.next()) {
          StringBuilder row = new StringBuilder(table).append(':');
          for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
            row.append(rs.getMetaData().getColumnName(i))
                .append('=')
                .append(rs.getString(i))
                .append('|');
          }
          result.add(row.toString());
        }
      }
    }
    return result;
  }

  /** 写一份临时种子文件。 */
  private Path writeSeed(String content) throws IOException {
    Path dir = Files.createTempDirectory("seed-case");
    Path file = dir.resolve("seed.yaml");
    Files.writeString(file, content, StandardCharsets.UTF_8);
    return file;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Map<String, Object> parent, String key) {
    Object value = parent.get(key);
    assertThat(value).as("JSON 缺少字段 %s", key).isNotNull();
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Map<String, Object> parent, String key) {
    Object value = parent.get(key);
    assertThat(value).as("JSON 缺少字段 %s", key).isNotNull();
    return (List<Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> record(Object item) {
    return (Map<String, Object>) item;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> record(List<Object> items, int index) {
    return (Map<String, Object>) items.get(index);
  }

  /**
   * 极简 JSON 解析器 —— 只支持本项目生成物用到的语法（对象 / 数组 / 字符串 / 数字 / 布尔 / null）。
   *
   * <p>刻意不引入 JSON 库依赖：生成器模块的依赖面越小，下游打包越简单。
   */
  private static final class MiniJson {

    private final String text;
    private int pos;

    MiniJson(String text) {
      this.text = text;
    }

    Map<String, Object> parseObject() {
      skipWhitespace();
      Object value = parseValue();
      skipWhitespace();
      if (pos != text.length()) {
        throw new IllegalStateException("JSON 解析未消费完输入，位置 " + pos);
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> result = (Map<String, Object>) value;
      return result;
    }

    private Object parseValue() {
      skipWhitespace();
      char c = text.charAt(pos);
      return switch (c) {
        case '{' -> parseObj();
        case '[' -> parseArr();
        case '"' -> parseString();
        case 't' -> parseLiteral("true", Boolean.TRUE);
        case 'f' -> parseLiteral("false", Boolean.FALSE);
        case 'n' -> parseLiteral("null", null);
        default -> parseNumber();
      };
    }

    private Map<String, Object> parseObj() {
      Map<String, Object> result = new LinkedHashMap<>();
      expect('{');
      skipWhitespace();
      if (peek() == '}') {
        pos++;
        return result;
      }
      while (true) {
        skipWhitespace();
        String key = parseString();
        skipWhitespace();
        expect(':');
        result.put(key, parseValue());
        skipWhitespace();
        char c = text.charAt(pos++);
        if (c == '}') {
          return result;
        }
        if (c != ',') {
          throw new IllegalStateException("JSON 对象期望 ',' 或 '}'，位置 " + (pos - 1));
        }
      }
    }

    private List<Object> parseArr() {
      List<Object> result = new ArrayList<>();
      expect('[');
      skipWhitespace();
      if (peek() == ']') {
        pos++;
        return result;
      }
      while (true) {
        result.add(parseValue());
        skipWhitespace();
        char c = text.charAt(pos++);
        if (c == ']') {
          return result;
        }
        if (c != ',') {
          throw new IllegalStateException("JSON 数组期望 ',' 或 ']'，位置 " + (pos - 1));
        }
      }
    }

    private String parseString() {
      expect('"');
      StringBuilder sb = new StringBuilder();
      while (true) {
        char c = text.charAt(pos++);
        if (c == '"') {
          return sb.toString();
        }
        if (c != '\\') {
          sb.append(c);
          continue;
        }
        char escape = text.charAt(pos++);
        switch (escape) {
          case '"' -> sb.append('"');
          case '\\' -> sb.append('\\');
          case '/' -> sb.append('/');
          case 'n' -> sb.append('\n');
          case 'r' -> sb.append('\r');
          case 't' -> sb.append('\t');
          case 'b' -> sb.append('\b');
          case 'f' -> sb.append('\f');
          case 'u' -> {
            sb.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
            pos += 4;
          }
          default -> throw new IllegalStateException("未知转义 \\" + escape);
        }
      }
    }

    private Object parseNumber() {
      int start = pos;
      while (pos < text.length() && "+-0123456789.".indexOf(text.charAt(pos)) >= 0) {
        pos++;
      }
      String raw = text.substring(start, pos);
      if (raw.contains(".")) {
        return Double.parseDouble(raw);
      }
      return Integer.parseInt(raw);
    }

    private Object parseLiteral(String literal, Object value) {
      if (!text.startsWith(literal, pos)) {
        throw new IllegalStateException("JSON 字面量不匹配，位置 " + pos);
      }
      pos += literal.length();
      return value;
    }

    private void expect(char c) {
      if (text.charAt(pos) != c) {
        throw new IllegalStateException("JSON 期望 '" + c + "'，位置 " + pos);
      }
      pos++;
    }

    private char peek() {
      return text.charAt(pos);
    }

    private void skipWhitespace() {
      while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
        pos++;
      }
    }
  }
}
