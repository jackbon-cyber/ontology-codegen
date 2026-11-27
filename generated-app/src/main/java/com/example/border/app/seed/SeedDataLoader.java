package com.example.border.app.seed;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 种子数据装载器 —— 启动时把 {@code classpath:seed/seed.json} 灌进数据库。
 *
 * <p><b>为什么需要它</b>：生成器产出种子 JSON、迁移脚本建好表，两边都「成功」，
 * 但<b>没有人把种子灌进库</b> —— 应用启动后表是空的，演示链路的第一段就断了。
 * 这种缺口不会被任何编译期检查发现，只有真正启动应用才暴露。
 *
 * <p><b>为什么它不需要认识本体</b>：种子 JSON 里已经有每条记录的<b>最终列名与取值</b>
 * （外键已由生成器解析成目标主键、共享属性已补齐）。装载器只需按两种规则落库：
 *
 * <ul>
 *   <li><b>标量</b> → 写主表对应的列；
 *   <li><b>数组</b> → 集合属性，写元素表 {@code <主表名>_<属性名>}（列 {@code owner_id} + 属性名）。
 * </ul>
 *
 * 列类型从<b>数据库自身的元数据</b>读取 —— 表是迁移脚本建的，类型以库里的为准，
 * 不在装载器里另抄一份类型表（抄一份就多一处会漂移的地方）。
 *
 * <h2>幂等</h2>
 *
 * <p>插入语句自带 {@code WHERE NOT EXISTS}：同一条种子重复装载不产生重复行，
 * 内容也不变。种子里的主键是确定的 ULID，因此「同一条」有稳定判据。
 *
 * <h2>失败即失败</h2>
 *
 * <p>装载失败<b>不吞异常</b> —— 启动直接失败。静默跳过只会让人在界面上看到空列表，
 * 却查不出原因；而「库里有种子数据」是演示与验收的前提，前提不成立就该立刻停。
 */
@Component
public class SeedDataLoader implements ApplicationRunner {

  private static final Logger LOG = LoggerFactory.getLogger(SeedDataLoader.class);

  /** 种子文件在 classpath 上的位置 —— 与生成器的产物路径一致。 */
  public static final String SEED_RESOURCE = "seed/seed.json";

  /** 集合元素表的属主外键列名 —— 与生成器的 {@code EntityTemplate} 一致。 */
  private static final String OWNER_COLUMN = "owner_id";

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final ObjectMapper mapper = new ObjectMapper();

  /** 是否启用装载 —— 便于在不希望预置数据的场景关掉。 */
  private final boolean enabled;

  public SeedDataLoader(
      JdbcTemplate jdbc,
      TransactionTemplate transactions,
      @org.springframework.beans.factory.annotation.Value("${app.seed.enabled:true}")
          boolean enabled) {
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.enabled = enabled;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!enabled) {
      LOG.info("种子装载已关闭 —— 跳过");
      return;
    }
    ClassPathResource resource = new ClassPathResource(SEED_RESOURCE);
    if (!resource.exists()) {
      // 本体没有种子数据时不报错 —— 「没有种子」是合法状态，不是失败。
      LOG.info("classpath 上没有 {} —— 本体未定义种子数据，跳过装载", SEED_RESOURCE);
      return;
    }
    try {
      load(resource);
    } catch (IOException e) {
      throw new IllegalStateException("读取种子文件 " + SEED_RESOURCE + " 失败", e);
    }
  }

  /** 装载种子。包可见，便于测试直接调用（幂等性验证需要重复调用）。 */
  public int load(ClassPathResource resource) throws IOException {
    try (InputStream in = resource.getInputStream()) {
      return loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    }
  }

  /**
   * 从 JSON 文本装载种子。
   *
   * <p>与 {@link #load(ClassPathResource)} 分开，是为了能在测试里喂一份<b>故意坏的</b>种子
   * —— 「装载器遇到不一致时会不会报错」这条契约，只能用坏输入验。
   *
   * @return 本次实际写入的行数 —— 重复装载时为 0（判重后无行可写）
   */
  public int loadFromString(String json) {
    Map<String, Object> document;
    try {
      document =
          mapper.readValue(
              json, new TypeReference<LinkedHashMap<String, Object>>() {});
    } catch (IOException e) {
      throw new IllegalStateException("种子文件不是合法 JSON —— " + SEED_RESOURCE, e);
    }
    Object objects = document.get("objects");
    if (!(objects instanceof Map<?, ?> objectMap)) {
      throw new IllegalStateException("种子文件缺少 objects 段 —— " + SEED_RESOURCE);
    }

    Integer inserted = transactions.execute(status -> insertAll(objectMap));
    int count = inserted == null ? 0 : inserted;
    LOG.info("种子装载完成 —— 写入 {} 条记录", count);
    return count;
  }

  /** 逐个对象类型灌入。返回写入的行数。 */
  private int insertAll(Map<?, ?> objects) {
    int inserted = 0;
    // seed.json 的对象类型已按外键依赖排序（被引用的表在前）——
    // 按文件里的顺序插入即可满足外键约束，不需要额外排序。
    for (Map.Entry<?, ?> entry : objects.entrySet()) {
      String table = String.valueOf(entry.getKey());
      for (Object item : asList(entry.getValue())) {
        inserted += insertRecord(table, asMap(item));
      }
    }
    return inserted;
  }

  /** 写入一条记录（主表 + 集合元素表）。 */
  private int insertRecord(String table, Map<String, Object> record) {
    Object id = record.get("id");
    if (id == null) {
      throw new IllegalStateException("种子记录缺少主键 id —— 表 " + table);
    }

    Map<String, Integer> columnTypes = columnTypes(table);
    Map<String, Object> scalars = new LinkedHashMap<>();
    Map<String, List<Object>> collections = new LinkedHashMap<>();

    for (Map.Entry<String, Object> entry : record.entrySet()) {
      Object value = entry.getValue();
      if (value instanceof List<?> items) {
        collections.put(entry.getKey(), new ArrayList<>(items));
        continue;
      }
      if (!columnTypes.containsKey(entry.getKey())) {
        // 列不存在说明生成器与迁移脚本对不上 —— 明确报错，不静默丢弃。
        throw new IllegalStateException(
            "种子里的列 "
                + entry.getKey()
                + " 在表 "
                + table
                + " 上不存在 —— 本体与迁移脚本不一致");
      }
      scalars.put(entry.getKey(), value);
    }

    int inserted = insertRow(table, scalars, columnTypes, id);

    for (Map.Entry<String, List<Object>> entry : collections.entrySet()) {
      String elementTable = table + "_" + entry.getKey();
      Map<String, Integer> elementTypes = columnTypes(elementTable);
      for (Object element : entry.getValue()) {
        Map<String, Object> elementRow = new LinkedHashMap<>();
        elementRow.put(OWNER_COLUMN, id);
        elementRow.put(entry.getKey(), element);
        inserted += insertRow(elementTable, elementRow, elementTypes, null);
      }
    }
    return inserted;
  }

  /**
   * 插入一行（存在则跳过）。
   *
   * @param key 主键值；元素表没有单一主键，传 {@code null} 表示按全部列判重。
   */
  private int insertRow(
      String table,
      Map<String, Object> row,
      Map<String, Integer> columnTypes,
      Object key) {
    if (row.isEmpty()) {
      return 0;
    }
    List<String> columns = new ArrayList<>(row.keySet());
    StringBuilder placeholders = new StringBuilder();
    for (int i = 0; i < columns.size(); i++) {
      placeholders.append(i == 0 ? "?" : ", ?");
    }

    StringBuilder sql = new StringBuilder("INSERT INTO ").append(table).append(" (");
    sql.append(String.join(", ", columns)).append(") SELECT ").append(placeholders);
    sql.append(" FROM (SELECT 1) AS _seed WHERE NOT EXISTS (SELECT 1 FROM ").append(table);
    sql.append(" WHERE ");
    if (key != null) {
      sql.append("id = ?");
    } else {
      // 元素表的主键是 (owner_id, 元素列) 的组合 —— 按全部列判重。
      List<String> conditions = new ArrayList<>();
      for (String column : columns) {
        conditions.add(column + " = ?");
      }
      sql.append(String.join(" AND ", conditions));
    }
    sql.append(")");

    List<Object> arguments = new ArrayList<>();
    for (String column : columns) {
      arguments.add(convert(row.get(column), columnTypes.get(column)));
    }
    if (key != null) {
      arguments.add(key);
    } else {
      for (String column : columns) {
        arguments.add(convert(row.get(column), columnTypes.get(column)));
      }
    }

    return jdbc.update(sql.toString(), arguments.toArray());
  }

  /**
   * 按列的 SQL 类型把种子里的取值转成可写入的形态。
   *
   * <p>时间列在 JSON 里是 ISO-8601 文本 —— 直接塞给驱动会让类型转换失败，
   * 且报错点在驱动内部、看不出是哪个字段。转换放在这里，错就错在看得见的地方。
   */
  private Object convert(Object value, Integer sqlType) {
    if (value == null) {
      return null;
    }
    if (sqlType == null) {
      return value;
    }
    switch (sqlType) {
      case Types.TIMESTAMP:
      case Types.TIMESTAMP_WITH_TIMEZONE:
        return toTimestamp(String.valueOf(value));
      case Types.BOOLEAN:
      case Types.BIT:
        return value instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(value));
      case Types.INTEGER:
      case Types.SMALLINT:
        return value instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(value));
      case Types.BIGINT:
        return value instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(value));
      case Types.DECIMAL:
      case Types.NUMERIC:
        return value instanceof Number n ? BigDecimal.valueOf(n.doubleValue())
            : new BigDecimal(String.valueOf(value));
      default:
        return value;
    }
  }

  /** ISO-8601 文本 → 时间戳。支持不带时区、带时区与秒级小数三种写法。 */
  private Timestamp toTimestamp(String text) {
    try {
      return Timestamp.valueOf(LocalDateTime.parse(text));
    } catch (DateTimeParseException ignored) {
      // 继续试带时区的写法。
    }
    try {
      return Timestamp.from(OffsetDateTime.parse(text).toInstant());
    } catch (DateTimeParseException ignored) {
      // 继续试瞬时写法。
    }
    try {
      return Timestamp.from(Instant.parse(text));
    } catch (DateTimeParseException e) {
      throw new IllegalStateException("无法解析时间值: " + text, e);
    }
  }

  /** 表的列名 → SQL 类型。取自数据库自身的元数据。 */
  private Map<String, Integer> columnTypes(String table) {
    Map<String, Integer> result = new LinkedHashMap<>();
    try (java.sql.Connection connection = jdbc.getDataSource().getConnection();
        java.sql.ResultSet rs =
            connection
                .getMetaData()
                .getColumns(null, null, table.toUpperCase(java.util.Locale.ROOT), null)) {
      while (rs.next()) {
        result.put(
            rs.getString("COLUMN_NAME").toLowerCase(java.util.Locale.ROOT),
            rs.getInt("DATA_TYPE"));
      }
    } catch (java.sql.SQLException e) {
      throw new IllegalStateException("读取表 " + table + " 的列元数据失败", e);
    }
    return result;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> asList(Object value) {
    if (!(value instanceof List<?> items)) {
      throw new IllegalStateException("种子里对象的记录必须是数组，实际是: " + value);
    }
    return (List<Object>) items;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> asMap(Object value) {
    if (!(value instanceof Map<?, ?> map)) {
      throw new IllegalStateException("种子里对象的记录必须是对象，实际是: " + value);
    }
    return (Map<String, Object>) map;
  }
}
