package com.example.border.ontology.generator.seed;

import com.example.border.ontology.generator.Generator;
import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.json.JsonWriter;
import com.example.border.ontology.generator.relation.ForeignKeySpec;
import com.example.border.ontology.generator.ulid.UlidFormat;
import com.example.border.ontology.loader.LoadException;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.PropertyDef;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 种子数据生成器。
 *
 * <p>读 {@code ontology/seed/seed.yaml}（结构：{@code tenant} + {@code objects}
 * 把对象类型 id 映射到记录数组），产出 {@code seed/seed.json}。
 *
 * <h2>关系标注</h2>
 *
 * <p>种子中用关系名直接标注链接（如 {@code at_berth: T01}）。外键的被引用列恒为
 * <b>目标表的主键 {@code id}</b>，而种子是人写的 —— 人不该抄 ULID，因此生成器
 * 先在目标对象类型的记录中<b>按其 {@code identityKeys} 匹配</b>到对应记录，
 * 再把该记录的<b>物理主键 {@code id}</b> 写入外键列。
 * 匹配规则与失败语义见 {@link RelationAnnotationResolver}。
 * 外键列的归属（落在哪张表、叫什么列）<b>由 {@code RelationPlan} 决定</b>
 * （经 {@link ForeignKeySpec} 统一成完整规格）。
 *
 * <h2>主键</h2>
 *
 * <p>主键列是 {@code id VARCHAR(26) NOT NULL}，而实体侧只有 Controller 的 POST 端点显式赋主键 ——
 * 种子若不带主键，导入必然失败。因此每条种子记录<b>必须</b>携带合法 ULID 主键，
 * 生成器校验其格式并在不合法时<b>报错</b>：既不静默接受，也不自行生成
 * （自行生成会让同一份种子在不同环境产生不同主键，破坏可重现性）。
 *
 * <h2>重放幂等</h2>
 *
 * <p>同一份 {@code seed.yaml} 两次生成的 {@code seed.json} 必须<b>逐字节一致</b>：
 * 主键来自种子数据本身，时间戳是固定常量，序列化是确定性的。
 */
public final class SeedGenerator implements Generator {

  /** 产物相对 {@code outputRoot} 的路径。 */
  public static final String RELATIVE_PATH = "seed/seed.json";

  /** 种子文件相对本体根目录的路径。 */
  public static final String SEED_RELATIVE_PATH = "seed/seed.yaml";

  /** {@code source_system} 的固定值。 */
  public static final String SOURCE_SYSTEM = "seed";

  /** {@code created_at} / {@code updated_at} 的固定值 —— 保证重放幂等。 */
  public static final String FIXED_TIMESTAMP = "2026-01-01T00:00:00";

  /** {@code object_version} 的默认值。 */
  public static final int DEFAULT_OBJECT_VERSION = 1;

  @Override
  public String name() {
    return "seed";
  }

  @Override
  public void generate(GeneratorContext ctx) throws IOException {
    Path seedFile = ctx.ontologyDir().resolve(SEED_RELATIVE_PATH);
    if (!Files.isRegularFile(seedFile)) {
      // 本体没有种子数据时不产出空文件 —— 没有种子就不该有初始化数据。
      return;
    }

    String json = render(ctx, seedFile);
    Path target = ctx.outputRoot().resolve(RELATIVE_PATH);
    Files.createDirectories(target.getParent());
    Files.writeString(
        target,
        json,
        StandardCharsets.UTF_8,
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE);
  }

  /** 渲染种子 JSON。 */
  public String render(GeneratorContext ctx, Path seedFile) throws IOException {
    SeedDocument document = SeedDocument.load(seedFile);
    Ontology ontology = ctx.ontology();
    ForeignKeySpec foreignKeys = ForeignKeySpec.of(ontology);

    Map<String, Object> root = new LinkedHashMap<>();
    // 溯源三要素以 JSON 字段承载 —— JSON 没有注释语法，
    // 写注释头会让 seed.json 无法被解析（而它必须能被应用读取）。
    root.put("sourceYaml", ctx.provenancePath(SEED_RELATIVE_PATH));
    root.put("ontologyVersion", ctx.ontologyVersion());
    root.put("contentHash", ctx.contentHash());
    root.put("tenant", document.tenant());
    Map<String, Object> objects = new LinkedHashMap<>();
    RelationAnnotationResolver resolver =
        new RelationAnnotationResolver(ontology, document, seedFile);

    // 先逐条渲染（解析关系标注不依赖顺序 —— 标注按业务身份键在内存里匹配）。
    Map<String, List<Map<String, Object>>> rendered = new LinkedHashMap<>();
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      List<Map<String, Object>> records = document.recordsFor(def.id());
      if (records.isEmpty()) {
        continue;
      }
      List<Map<String, Object>> rows = new ArrayList<>();
      for (int i = 0; i < records.size(); i++) {
        rows.add(
            renderRecord(ontology, foreignKeys, resolver, def, records.get(i), i, document.tenant(),
                seedFile));
      }
      rendered.put(def.id(), rows);
    }

    // 对象类型按<b>实际填充的外键</b>的依赖顺序排列（被引用的表在前）——
    // 这样按 seed.json 的顺序逐表插入就能满足外键约束，不需要额外的排序步骤。
    for (String objectTypeId : insertionOrder(ontology, foreignKeys, rendered, seedFile)) {
      objects.put(objectTypeId, rendered.get(objectTypeId));
    }
    root.put("objects", objects);

    return JsonWriter.write(root);
  }

  /**
   * 种子插入顺序 —— 由<b>实际填充的外键</b>决定，而非 schema 上存在的外键。
   *
   * <p><b>为什么不能按 schema 排序</b>：本体里存在<b>互为 inverse 的两条 many_to_one</b>
   * （{@code MATCHES_VESSEL} 与 {@code HAS_ORDER}）—— 生成器按「外键总在多的一侧」
   * 给它们<b>各建一个外键列</b>，于是外键图里有环。
   * 按 schema 拓扑排序时环会让排序退化，插入顺序<b>无法同时满足两侧约束</b>：
   * 种了 {@code matches_vessel} 就必然违反 {@code has_order} 的外键。
   *
   * <p><b>为什么按实际填充的外键排序是对的</b>：未被种子填充的外键列恒为 {@code null}，
   * 而外键约束对 {@code null} 不生效 —— <b>没有值的约束不构成依赖</b>。
   * 只看实际填了值的边，图就无环，拓扑序也就存在。
   *
   * <p><b>真的成环怎么办</b>：种子在<b>两条互为 inverse 的边上都填了值</b> ——
   * 那是「同一条边存了两遍」，数据本身就自相矛盾，任何插入顺序都救不了。
   * 此时明确报错，不静默取任意顺序（那会在数据库层报一个看不懂的约束冲突）。
   *
   * @param ontology 本体
   * @param foreignKeys 外键规格
   * @param rendered 各对象类型已渲染的记录
   * @param seedFile 种子文件路径（用于报错定位）
   * @return 对象类型 id 的插入顺序
   */
  static List<String> insertionOrder(
      Ontology ontology,
      ForeignKeySpec foreignKeys,
      Map<String, List<Map<String, Object>>> rendered,
      Path seedFile) {

    // 1) 收集「实际填充了值」的依赖边：引用方 → 被引用方。
    Map<String, List<String>> dependencies = new LinkedHashMap<>();
    Map<String, List<String>> dependents = new LinkedHashMap<>();
    for (String objectTypeId : rendered.keySet()) {
      dependencies.putIfAbsent(objectTypeId, new ArrayList<>());
      dependents.putIfAbsent(objectTypeId, new ArrayList<>());
    }
    for (ForeignKeySpec.Spec spec : foreignKeys.all()) {
      if (!rendered.containsKey(spec.table()) || !rendered.containsKey(spec.targetTable())) {
        continue;
      }
      if (spec.table().equals(spec.targetTable())) {
        continue;
      }
      if (!filledIn(rendered.get(spec.table()), spec.column())) {
        continue;
      }
      dependencies.get(spec.table()).add(spec.targetTable());
      dependents.get(spec.targetTable()).add(spec.table());
    }

    // 2) 检测环 —— 环意味着同一条事实被存了两遍，无法插入。
    List<String> cycle = findCycle(dependencies);
    if (!cycle.isEmpty()) {
      throw new LoadException(
          seedFile.toAbsolutePath().normalize().toString(),
          0,
          "种子的关系标注构成环: "
              + String.join(" → ", cycle)
              + " —— 同一个关联被写在了两个方向上，数据自相矛盾，"
              + "任何插入顺序都无法满足外键约束；请只在一个方向上标注该关联");
    }

    // 3) 拓扑排序（Kahn）：入度为 0（不被任何已填充的外键引用）的先出。
    Map<String, Integer> indegree = new LinkedHashMap<>();
    for (String objectTypeId : dependencies.keySet()) {
      indegree.put(objectTypeId, 0);
    }
    for (Map.Entry<String, List<String>> entry : dependencies.entrySet()) {
      for (String target : entry.getValue()) {
        indegree.merge(entry.getKey(), 1, Integer::sum);
      }
    }

    List<String> result = new ArrayList<>();
    List<String> ready = new ArrayList<>();
    for (String objectTypeId : rendered.keySet()) {
      if (indegree.get(objectTypeId) == 0) {
        ready.add(objectTypeId);
      }
    }
    while (!ready.isEmpty()) {
      String id = ready.remove(0);
      result.add(id);
      for (String dependent : dependents.getOrDefault(id, List.of())) {
        int remaining = indegree.merge(dependent, -1, Integer::sum);
        if (remaining == 0) {
          ready.add(dependent);
        }
      }
    }
    // 理论上前面的环检测已保证这里能排完；真排不完也不静默丢表。
    for (String objectTypeId : rendered.keySet()) {
      if (!result.contains(objectTypeId)) {
        result.add(objectTypeId);
      }
    }
    return result;
  }

  /** 该表的外键列是否至少有一条记录填了值。 */
  private static boolean filledIn(List<Map<String, Object>> rows, String column) {
    for (Map<String, Object> row : rows) {
      Object value = row.get(column);
      if (value != null && !String.valueOf(value).isBlank()) {
        return true;
      }
    }
    return false;
  }

  /**
   * 在依赖图里找一条环 —— 返回环上的节点序列（首尾相接）。
   *
   * <p>用 DFS + 递归栈判环：节点重复出现在当前路径上即成环。
   * 图规模是「几十个对象类型」，递归完全够用。
   */
  private static List<String> findCycle(Map<String, List<String>> dependencies) {
    java.util.Set<String> visited = new java.util.LinkedHashSet<>();
    java.util.Set<String> onPath = new java.util.LinkedHashSet<>();
    List<String> path = new ArrayList<>();
    for (String node : dependencies.keySet()) {
      List<String> cycle = dfsCycle(node, dependencies, visited, onPath, path);
      if (!cycle.isEmpty()) {
        return cycle;
      }
    }
    return List.of();
  }

  private static List<String> dfsCycle(
      String node,
      Map<String, List<String>> dependencies,
      java.util.Set<String> visited,
      java.util.Set<String> onPath,
      List<String> path) {
    if (onPath.contains(node)) {
      int start = path.indexOf(node);
      List<String> cycle = new ArrayList<>(path.subList(start, path.size()));
      cycle.add(node);
      return cycle;
    }
    if (!visited.add(node)) {
      return List.of();
    }
    onPath.add(node);
    path.add(node);
    for (String next : dependencies.getOrDefault(node, List.of())) {
      List<String> cycle = dfsCycle(next, dependencies, visited, onPath, path);
      if (!cycle.isEmpty()) {
        return cycle;
      }
    }
    path.remove(path.size() - 1);
    onPath.remove(node);
    return List.of();
  }

  // ------------------------------------------------------------------
  // 记录渲染
  // ------------------------------------------------------------------

  /**
   * 渲染一条种子记录。
   *
   * @param index 记录在 {@code seed.yaml} 中的序号（从 0 起）—— 用于 {@code source_record_id}
   */
  private Map<String, Object> renderRecord(
      Ontology ontology,
      ForeignKeySpec foreignKeys,
      RelationAnnotationResolver resolver,
      ObjectTypeDef def,
      Map<String, Object> raw,
      int index,
      String tenant,
      Path seedFile) {

    Map<String, Object> record = new LinkedHashMap<>();

    // 1) 主键：必须显式且合法。
    String id = stringValue(raw.get("id"));
    if (id == null) {
      throw new LoadException(
          seedFile.toAbsolutePath().normalize().toString(),
          0,
          "种子记录缺少主键 id（对象类型 "
              + def.id()
              + "）—— 主键列是 id VARCHAR(26) NOT NULL，"
              + "种子必须显式携带合法 ULID 主键");
    }
    if (!UlidFormat.isValid(id)) {
      throw new LoadException(
          seedFile.toAbsolutePath().normalize().toString(),
          0,
          "种子记录的主键不是合法 ULID: "
              + id
              + "（对象类型 "
              + def.id()
              + "）—— 应为 26 字符 Crockford Base32，字母表 "
              + UlidFormat.ALPHABET);
    }
    record.put("id", id);

    // 2) 普通属性 + 关系标注。
    Map<String, Object> linkAnnotations = new LinkedHashMap<>();
    for (Map.Entry<String, Object> entry : raw.entrySet()) {
      String key = entry.getKey();
      if ("id".equals(key)) {
        continue;
      }
      if (isLinkAnnotation(ontology, key)) {
        linkAnnotations.put(key, entry.getValue());
        continue;
      }
      Object value = entry.getValue();
      if (value == null) {
        continue;
      }
      record.put(key, value);
    }

    // 3) 外键列：关系标注 → 目标记录的主键 id。
    for (ForeignKeySpec.Spec spec : foreignKeys.ownedBy(def.id())) {
      String annotation = linkAnnotationKey(spec.link().id());
      if (!linkAnnotations.containsKey(annotation)) {
        continue;
      }
      Object value = linkAnnotations.get(annotation);
      if (value == null) {
        record.put(spec.column(), null);
        continue;
      }
      record.put(
          spec.column(), resolver.resolve(annotation, spec.targetTable(), value));
    }

    // 4) 共享属性的自动填充。
    fillIfAbsent(record, raw, "tenant_id", tenant);
    fillIfAbsent(record, raw, "source_system", SOURCE_SYSTEM);
    fillIfAbsent(record, raw, "source_record_id", def.id() + "-" + (index + 1));
    fillIfAbsent(record, raw, "object_version", DEFAULT_OBJECT_VERSION);
    fillIfAbsent(record, raw, "created_at", FIXED_TIMESTAMP);
    fillIfAbsent(record, raw, "updated_at", FIXED_TIMESTAMP);

    // 5) 必填但种子没给的属性 → 取本体声明的默认值（若有）。
    for (PropertyDef property : allProperties(ontology, def)) {
      if (record.containsKey(property.name()) || property.defaultValue() == null) {
        continue;
      }
      record.put(property.name(), property.defaultValue());
    }

    // 6) 仍缺失的必填属性 → 按确定性规则补齐（不允许 null 落库）。
    for (PropertyDef property : allProperties(ontology, def)) {
      if (!property.required() || record.containsKey(property.name())) {
        continue;
      }
      if ("datetime".equals(property.type())) {
        // 时间类必填属性（如 valid_from）用固定常量 —— 确定、可重放。
        record.put(property.name(), FIXED_TIMESTAMP);
        continue;
      }
      throw new LoadException(
          seedFile.toAbsolutePath().normalize().toString(),
          0,
          "种子记录缺少必填属性 "
              + property.name()
              + "（对象类型 "
              + def.id()
              + "）—— 该属性非空且没有默认值");
    }

    return record;
  }

  /** 种子里的关系标注键：由外键列名反推（{@code at_berth_id} → {@code at_berth}）。 */
  static String linkAnnotationKey(String linkId) {
    // 与 RelationPlan.foreignKeyColumn 保持同一套变换：<link id>.toLowerCase() + "_id"。
    String column = linkId.toLowerCase() + "_id";
    return column.endsWith("_id") ? column.substring(0, column.length() - "_id".length()) : column;
  }

  /**
   * 该键是否是关系标注。
   *
   * <p>键名等于某条关系 id 的 snake 形态即算 —— 关系名直接写在对象上（设计文档 §5.9 的约定）。
   */
  private static boolean isLinkAnnotation(Ontology ontology, String key) {
    for (var link : ontology.linkTypes().values()) {
      if (linkAnnotationKey(link.id()).equals(key)) {
        return true;
      }
    }
    return false;
  }

  private static void fillIfAbsent(
      Map<String, Object> record, Map<String, Object> raw, String key, Object value) {
    if (record.containsKey(key) || raw.containsKey(key)) {
      return;
    }
    record.put(key, value);
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  private static String stringValue(Object value) {
    if (value == null) {
      return null;
    }
    String text = String.valueOf(value);
    return text.isEmpty() ? null : text;
  }

  /** 对象自身属性 + 共享属性。 */
  static List<PropertyDef> allProperties(Ontology ontology, ObjectTypeDef def) {
    List<PropertyDef> properties = new ArrayList<>(def.properties());
    properties.addAll(ontology.sharedProperties().values());
    return properties;
  }
}
