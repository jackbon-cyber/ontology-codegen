package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.spring.SpringGenerator;
import java.util.ArrayList;
import java.util.List;

/**
 * 幂等模板。
 *
 * <p>产出三个类：
 *
 * <ul>
 *   <li>{@code IdempotencyRecordEntity} —— {@code idempotency_record} 表的 JPA 实体
 *       （字段：{@code key}、{@code action_id}、{@code request_hash}、{@code result_json}、{@code created_at}）
 *   <li>{@code IdempotencyRecordRepository} —— 数据访问接口
 *   <li>{@code IdempotencyService} —— 幂等记录的三件事：认领、回填、还原结果
 * </ul>
 *
 * <p><b>「副作用只发生一次」怎么保证</b>（openspec §6.9）：幂等记录在<b>副作用之前</b>写入，
 * 且与副作用在<b>同一个事务</b>里提交。顺序是：
 *
 * <pre>
 *   事务开始 → 幂等认领（写入记录）→ 副作用 → 分支 → 待办/审批单 → 审计 → 回填结果 → 事务提交
 * </pre>
 *
 * <p>若把记录写在副作用<b>之后</b>，那么「副作用只发生一次」就退化成
 * 「副作用发生两次、第二次被拒绝」—— 调用方看到的是失败，但副作用已经落下去了。
 * 因此认领必须在最前面。
 *
 * <p><b>请求体哈希怎么算</b>：取入参 Map 的<b>规范化 JSON</b>（键升序），
 * 再取其 SHA-256 十六进制小写。规范化是必需的：{@code Map} 的默认哈希与遍历顺序都不稳定，
 * 直接哈希会让「同样的请求体」得到不同的哈希，「同键同体」就会被误判成「同键异体」。
 *
 * <p><b>物理列名的一处偏离</b>：业务字段名按简报固定为 {@code key}，
 * 但 {@code KEY} 是 H2 / MySQL 的<b>保留字</b>，不加引号会让 DDL 与后续的 SQL 全部失败。
 * 因此物理列名为 {@code idempotency_key}，Java 侧的字段名仍是 {@code key}。
 */
public final class IdempotencyTemplate {

  private IdempotencyTemplate() {}

  /** 幂等记录实体类名。 */
  public static final String ENTITY = "IdempotencyRecordEntity";

  /** 幂等记录仓储接口名。 */
  public static final String REPOSITORY = "IdempotencyRecordRepository";

  /** 幂等服务类名。 */
  public static final String SERVICE = "IdempotencyService";

  // ------------------------------------------------------------------
  // 实体
  // ------------------------------------------------------------------

  /** 渲染幂等记录实体源码（不含溯源首行）。 */
  public static String renderEntity() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("jakarta.persistence.Column");
    imports.add("jakarta.persistence.Entity");
    imports.add("jakarta.persistence.Id");
    imports.add("jakarta.persistence.Table");
    imports.add("java.time.Instant");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 幂等记录（{@code ").append(ActionGovernanceSchema.IDEMPOTENCY_RECORD_TABLE)
        .append("} 表）。\n");
    body.append(" *\n");
    body.append(" * <p>字段：{@code key}（幂等键）、{@code action_id}、{@code request_hash}\n");
    body.append(" * （请求体的规范哈希）、{@code result_json}（首次执行的结果）、{@code created_at}。\n");
    body.append(" *\n");
    body.append(" * <p><b>物理列名是 {@code idempotency_key} 而不是 {@code key}</b> ——\n");
    body.append(" * {@code KEY} 是 H2 / MySQL 的保留字，不加引号会让建表与后续 SQL 全部失败。\n");
    body.append(" * Java 侧的字段名仍是 {@code key}（业务语义与简报一致）。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Entity\n");
    body.append("@Table(name = \"").append(ActionGovernanceSchema.IDEMPOTENCY_RECORD_TABLE)
        .append("\")\n");
    body.append("public class ").append(ENTITY).append(" {\n\n");

    body.append("  /** 物理主键（ULID）。 */\n");
    body.append("  @Id\n");
    body.append("  private String id;\n\n");
    body.append("  /** 幂等键。 */\n");
    body.append("  @Column(name = \"idempotency_key\", nullable = false, unique = true)\n");
    body.append("  private String key;\n\n");
    body.append("  /** 动作 id。 */\n");
    body.append("  @Column(name = \"action_id\", nullable = false)\n");
    body.append("  private String actionId;\n\n");
    body.append("  /** 请求体的规范哈希。 */\n");
    body.append("  @Column(name = \"request_hash\", nullable = false)\n");
    body.append("  private String requestHash;\n\n");
    body.append("  /** 首次执行的结果（JSON）。 */\n");
    body.append("  @Column(name = \"result_json\")\n");
    body.append("  private String resultJson;\n\n");
    body.append("  /** 记录创建时刻。 */\n");
    body.append("  @Column(name = \"created_at\")\n");
    body.append("  private Instant createdAt;\n\n");

    body.append("  public ").append(ENTITY).append("() {}\n\n");
    ActionRecordSupport.appendAccessors(body, "id", "String");
    ActionRecordSupport.appendAccessors(body, "key", "String");
    ActionRecordSupport.appendAccessors(body, "actionId", "String");
    ActionRecordSupport.appendAccessors(body, "requestHash", "String");
    ActionRecordSupport.appendAccessors(body, "resultJson", "String");
    ActionRecordSupport.appendAccessors(body, "createdAt", "Instant");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 仓储
  // ------------------------------------------------------------------

  /** 渲染幂等记录仓储源码（不含溯源首行）。 */
  public static String renderRepository() {

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("java.util.Optional");
    imports.add("org.springframework.data.jpa.repository.JpaRepository");
    imports.add("org.springframework.stereotype.Repository");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 幂等记录的数据访问接口。\n");
    body.append(" *\n");
    body.append(" * <p>按幂等键查找是本接口存在的唯一理由 —— 幂等判定的入口就是「这个键用过没有」。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Repository\n");
    body.append("public interface ")
        .append(REPOSITORY)
        .append(" extends JpaRepository<")
        .append(ENTITY)
        .append(", String> {\n\n");
    body.append("  /** 按幂等键查找记录。 */\n");
    body.append("  Optional<").append(ENTITY).append("> findByKey(String key);\n");
    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 服务
  // ------------------------------------------------------------------

  /** 渲染幂等服务源码（不含溯源首行）。 */
  public static String renderService() {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionResult");
    imports.add("com.example.border.ontology.action.IdempotencyException");
    imports.add(SpringGenerator.BASE_PACKAGE + ".support.UlidGenerator");
    imports.add("java.time.Instant");
    imports.add("java.util.ArrayList");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.springframework.dao.DataIntegrityViolationException");
    imports.add("org.springframework.stereotype.Component");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 幂等服务。\n");
    body.append(" *\n");
    body.append(" * <p>三件事，顺序不可颠倒：\n");
    body.append(" * <ul>\n");
    body.append(" *   <li>{@code claim} —— <b>认领</b>幂等键。必须在副作用<b>之前</b>调用，\n");
    body.append(" *       且与副作用同事务 —— 否则「副作用只发生一次」会退化成\n");
    body.append(" *       「副作用发生两次、第二次被拒绝」；</li>\n");
    body.append(" *   <li>{@code complete} —— 回填首次执行的结果，供同键同体的重放返回；</li>\n");
    body.append(" *   <li>{@code toResult} —— 把落库的结果还原成执行结果。</li>\n");
    body.append(" * </ul>\n");
    body.append(" *\n");
    body.append(" * <p>请求体哈希取入参的<b>规范化 JSON</b>（键升序）的 SHA-256 ——\n");
    body.append(" * 同样的请求体必须得到同样的哈希，否则「同键同体」会被误判成「同键异体」。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(SERVICE).append(" {\n\n");

    body.append("  private final ").append(REPOSITORY).append(" repository;\n\n");
    body.append("  public ").append(SERVICE).append("(").append(REPOSITORY).append(" repository) {\n");
    body.append("    this.repository = repository;\n");
    body.append("  }\n\n");

    // ---- 哈希 ----
    body.append("  /**\n");
    body.append("   * 计算请求体的规范哈希。\n");
    body.append("   *\n");
    body.append("   * <p>取入参的<b>规范化 JSON</b>（对象的键升序、数组保序）的 SHA-256。\n");
    body.append("   * 不用 {@code Map} 的默认哈希 —— 它的遍历顺序不稳定，\n");
    body.append("   * 会让「同样的请求体」得到不同的哈希，把「同键同体」误判成「同键异体」。\n");
    body.append("   *\n");
    body.append("   * @param params Action 入参\n");
    body.append("   * @return 64 位十六进制小写摘要\n");
    body.append("   */\n");
    body.append("  public String hashRequest(Map<String, Object> params) {\n");
    body.append("    Map<String, Object> effective = params == null ? Map.of() : params;\n");
    body.append("    return ActionJsonCodec.sha256(ActionJsonCodec.writeCanonical(effective));\n");
    body.append("  }\n\n");

    // ---- 查找 ----
    body.append("  /**\n");
    body.append("   * 查找已有的幂等记录。\n");
    body.append("   *\n");
    body.append("   * @param key 幂等键；为空时返回 {@code null}（表示从未用过）\n");
    body.append("   * @return 已有的记录；无则返回 {@code null}\n");
    body.append("   */\n");
    body.append("  public ").append(ENTITY).append(" find(String key) {\n");
    body.append("    if (key == null || key.isBlank()) {\n");
    body.append("      return null;\n");
    body.append("    }\n");
    body.append("    return repository.findByKey(key).orElse(null);\n");
    body.append("  }\n\n");

    // ---- 认领 ----
    body.append("  /**\n");
    body.append("   * 认领幂等键 —— <b>必须在副作用之前调用</b>。\n");
    body.append("   *\n");
    body.append("   * <p>三种情形：\n");
    body.append("   * <ul>\n");
    body.append("   *   <li>该键从未用过 → 写入记录，继续执行副作用；</li>\n");
    body.append("   *   <li>该键已用于<b>不同</b>的请求体 → 抛 {@code IdempotencyException}\n");
    body.append("   *       （错误码 IDEMPOTENCY_MISMATCH，409）；</li>\n");
    body.append("   *   <li>该键已用于<b>相同</b>的请求体且结果已落库 → 执行入口在进事务前\n");
    body.append("   *       就已返回首次结果，走不到这里；走到这里说明是并发提交，\n");
    body.append("   *       同样拒绝 —— 让第二次提交不产生副作用。</li>\n");
    body.append("   * </ul>\n");
    body.append("   *\n");
    body.append("   * @param key 幂等键\n");
    body.append("   * @param actionId 动作 id\n");
    body.append("   * @param requestHash 请求体的规范哈希\n");
    body.append("   * @throws IdempotencyException 键已被占用且请求体不同（或并发占用）\n");
    body.append("   */\n");
    body.append("  public void claim(String key, String actionId, String requestHash) {\n");
    body.append("    if (key == null || key.isBlank()) {\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    ").append(ENTITY).append(" existing = find(key);\n");
    body.append("    if (existing != null) {\n");
    body.append("      if (!requestHash.equals(existing.getRequestHash())) {\n");
    body.append("        throw new IdempotencyException(\n");
    body.append("            \"幂等键 \" + key + \" 已用于不同的请求体（错误码 IDEMPOTENCY_MISMATCH）\", key);\n");
    body.append("      }\n");
    body.append("      throw new IdempotencyException(\n");
    body.append("          \"幂等键 \" + key + \" 的请求正在处理中，请勿重复提交（错误码 IDEMPOTENCY_MISMATCH）\",\n");
    body.append("          key);\n");
    body.append("    }\n");
    body.append("    ").append(ENTITY).append(" record = new ").append(ENTITY).append("();\n");
    body.append("    record.setId(UlidGenerator.newUlid());\n");
    body.append("    record.setKey(key);\n");
    body.append("    record.setActionId(actionId);\n");
    body.append("    record.setRequestHash(requestHash);\n");
    body.append("    record.setResultJson(\"\");\n");
    body.append("    record.setCreatedAt(Instant.now());\n");
    body.append("    try {\n");
    body.append("      repository.saveAndFlush(record);\n");
    body.append("    } catch (DataIntegrityViolationException e) {\n");
    body.append("      // 并发提交撞上了唯一索引 —— 同样拒绝，让第二次提交不产生副作用。\n");
    body.append("      throw new IdempotencyException(\n");
    body.append("          \"幂等键 \" + key + \" 已被并发的请求占用（错误码 IDEMPOTENCY_MISMATCH）\", key);\n");
    body.append("    }\n");
    body.append("  }\n\n");

    // ---- 回填 ----
    body.append("  /**\n");
    body.append("   * 回填首次执行的结果 —— 供同键同体的重放返回。\n");
    body.append("   *\n");
    body.append("   * @param key 幂等键\n");
    body.append("   * @param resultJson 结果的 JSON 文本\n");
    body.append("   */\n");
    body.append("  public void complete(String key, String resultJson) {\n");
    body.append("    if (key == null || key.isBlank()) {\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    ").append(ENTITY).append(" record = find(key);\n");
    body.append("    if (record == null) {\n");
    body.append("      return;\n");
    body.append("    }\n");
    body.append("    record.setResultJson(resultJson);\n");
    body.append("    repository.save(record);\n");
    body.append("  }\n\n");

    // ---- 结果还原 ----
    body.append("  /**\n");
    body.append("   * 把落库的结果还原成执行结果。\n");
    body.append("   *\n");
    body.append("   * @param record 幂等记录\n");
    body.append("   * @return 首次执行的结果；记录里没有结果时返回空结果\n");
    body.append("   */\n");
    body.append("  @SuppressWarnings(\"unchecked\")\n");
    body.append("  public ActionResult toResult(").append(ENTITY).append(" record) {\n");
    body.append("    if (record == null) {\n");
    body.append("      return new ActionResult(Map.of(), List.of(), List.of(), List.of());\n");
    body.append("    }\n");
    body.append("    Map<String, Object> payload = ActionJsonCodec.readObject(record.getResultJson());\n");
    body.append("    Object data = payload.get(\"data\");\n");
    body.append("    Map<String, Object> dataMap =\n");
    body.append("        data instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();\n");
    body.append("    return new ActionResult(\n");
    body.append("        dataMap,\n");
    body.append("        strings(payload.get(\"emittedEvents\")),\n");
    body.append("        strings(payload.get(\"pendingActions\")),\n");
    body.append("        strings(payload.get(\"approvals\")));\n");
    body.append("  }\n\n");

    body.append("  /** 把列表还原成字符串列表。 */\n");
    body.append("  private List<String> strings(Object raw) {\n");
    body.append("    if (!(raw instanceof List<?> items)) {\n");
    body.append("      return List.of();\n");
    body.append("    }\n");
    body.append("    List<String> result = new ArrayList<>();\n");
    body.append("    for (Object item : items) {\n");
    body.append("      result.add(String.valueOf(item));\n");
    body.append("    }\n");
    body.append("    return result;\n");
    body.append("  }\n\n");

    // ---- 结果序列化 ----
    body.append("  /**\n");
    body.append("   * 把执行结果序列化为 JSON。\n");
    body.append("   *\n");
    body.append("   * @param result 执行结果\n");
    body.append("   * @return 规范化后的 JSON 文本\n");
    body.append("   */\n");
    body.append("  public String toJson(ActionResult result) {\n");
    body.append("    Map<String, Object> payload = new LinkedHashMap<>();\n");
    body.append("    payload.put(\"data\", result.data());\n");
    body.append("    payload.put(\"emittedEvents\", result.emittedEvents());\n");
    body.append("    payload.put(\"pendingActions\", result.pendingActions());\n");
    body.append("    payload.put(\"approvals\", result.approvals());\n");
    body.append("    return ActionJsonCodec.writeCanonical(payload);\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  /** 渲染幂等服务源码（不含溯源首行）。 */
  public static String render() {
    return renderService();
  }
}
