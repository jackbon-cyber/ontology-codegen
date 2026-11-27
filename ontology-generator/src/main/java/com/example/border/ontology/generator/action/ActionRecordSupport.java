package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.spring.SpringGenerator;

/**
 * Action 层的「记录型实体」共享渲染辅助。
 *
 * <p>本轮新增的表（{@code pending_action} / {@code approval_request} /
 * {@code action_proposal} / {@code action_audit} / {@code idempotency_record}）
 * 都是<b>平台自身的记录表</b>，不是本体声明的业务对象 —— 它们不由
 * {@code EntityTemplate} 产出。
 *
 * <p>这些表的字段写法却高度相似（列名 → 字段名 → getter/setter），
 * 若各写一遍必然漂移（某一处漏了 getter，另一处列名大小写不一致），
 * 因此把「访问器」这一段抽到这里共用。
 */
final class ActionRecordSupport {

  private ActionRecordSupport() {}

  /** 渲染一对访问器。 */
  static void appendAccessors(StringBuilder body, String field, String type) {
    String capitalized = SpringGenerator.capitalize(field);
    body.append("  public ").append(type).append(" get").append(capitalized)
        .append("() {\n    return ").append(field).append(";\n  }\n\n");
    body.append("  public void set").append(capitalized).append("(").append(type).append(" ")
        .append(field).append(") {\n    this.").append(field).append(" = ")
        .append(field).append(";\n  }\n\n");
  }

  /**
   * 追加「物理主键」字段与其访问器。
   *
   * @param body 渲染缓冲
   */
  static void appendId(StringBuilder body) {
    body.append("  /** 物理主键（ULID）。 */\n");
    body.append("  @Id\n");
    body.append("  private String id;\n\n");
    appendAccessors(body, "id", "String");
  }

  /**
   * 追加一个普通列字段与其访问器。
   *
   * @param body 渲染缓冲
   * @param column 物理列名
   * @param javaType Java 类型
   * @param nullable 是否可空
   * @param unique 是否唯一
   */
  static void appendColumn(
      StringBuilder body, String column, String javaType, boolean nullable, boolean unique) {
    String field = javaField(column);
    body.append("  /** ").append(column).append("。 */\n");
    body.append("  @Column(name = \"").append(column).append("\"");
    if (!nullable) {
      body.append(", nullable = false");
    }
    if (unique) {
      body.append(", unique = true");
    }
    body.append(")\n");
    body.append("  private ").append(javaType).append(" ").append(field).append(";\n\n");
    appendAccessors(body, field, javaType);
  }

  /** 列名 → Java 字段名（snake_case → camelCase）。 */
  static String javaField(String column) {
    return SpringGenerator.toCamelCase(column);
  }
}
