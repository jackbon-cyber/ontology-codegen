package com.example.border.ontology.generator.spring;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.RoleDef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 对象直写权限投影模板。
 *
 * <p>产出 {@code ObjectWritePermissions} —— 「哪些角色可以直写哪个对象类型」的投影，
 * 以及生成物里 CRUD 写端点的鉴权入口。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>生成物为每个 Object Type 都产出 {@code POST / PUT / DELETE} 端点。
 * 若这些端点<b>不鉴权</b>，就存在一条绕过 Action 的完整旁路：
 * 直接 {@code PUT} 布控指令的状态，可以跳过 R3 人工审批闸门、跳过规则校验、
 * 跳过审计留痕、跳过事件发布。
 *
 * <p>此前这条旁路是<b>真实存在</b>的 —— 生成物的写端点完全没有权限判定。
 * 本模板把它关上。
 *
 * <h2>「写权限为空」不是错误</h2>
 *
 * <p>像 {@code otp_control_order} 这样的对象，它的任何状态变更都必须经 Action
 * （布控/解除布控/标记处置都是 R3 动作）。这类对象的 {@code permissions.write}
 * 刻意留空，生成器据此<b>不产出</b>其 CRUD 写端点 ——
 * 没有旁路可走，才是真正的强制，而不是「有个端点但谁都能调」。
 *
 * <h2>与 Action 执行权是两套独立通道</h2>
 *
 * <p>{@code execute:<actionId>} 决定「可以执行这个动作」，
 * {@code write:<objectType>} 决定「可以直写这个对象」。
 * 两者<b>不可互相推导</b>：持有 {@code execute:submitInspectionResult}
 * 不意味着可以 {@code PUT} 任意查验任务字段 —— 那会绕开 Action 的规则校验与事件发布。
 */
final class ObjectWritePermissionsTemplate {

  private ObjectWritePermissionsTemplate() {}

  /** 生成类名。 */
  static final String CLASS_NAME = "ObjectWritePermissions";

  /** 直写权前缀。 */
  static final String WRITE_PERMISSION_PREFIX = "write:";

  /** 角色请求头。 */
  static final String ROLE_HEADER = "X-Role";

  /**
   * 渲染直写权限投影源码（不含溯源首行）。
   *
   * @param ctx 生成上下文
   */
  static String render(GeneratorContext ctx) {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".support;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * 对象直写权限投影（取自本体的 {@code object-types/*.yaml} 的 {@code permissions.write}）。\n");
    body.append(" *\n");
    body.append(" * <p><b>直写与执行是两套通道</b>：{@code execute:<actionId>} 决定「可执行这个动作」，\n");
    body.append(" * {@code write:<objectType>} 决定「可直写这个对象」。后者<b>不</b>由前者推导 ——\n");
    body.append(" * 持有执行权不代表可以绕过 Action 的规则校验、审计与事件发布去直接改字段。\n");
    body.append(" *\n");
    body.append(" * <p><b>未被列出的对象没有直写通道</b>：写权限为空的类型不生成 CRUD 写端点。\n");
    body.append(" * 这是刻意的 —— 比如布控指令只能经 Action 变更状态（那些动作是 R3，需人工审批）。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("public final class ").append(CLASS_NAME).append(" {\n\n");
    body.append("  private ").append(CLASS_NAME).append("() {}\n\n");

    body.append("  /** 直写权前缀。 */\n");
    body.append("  public static final String WRITE_PERMISSION_PREFIX = \"")
        .append(WRITE_PERMISSION_PREFIX)
        .append("\";\n\n");

    // 对象 id → 可直写该对象的角色。
    Map<String, List<String>> writable = new LinkedHashMap<>();
    for (ObjectTypeDef def : ctx.ontology().objectTypes().values()) {
      List<String> roles = def.rolesFor(ObjectTypeDef.PERMISSION_WRITE);
      if (!roles.isEmpty()) {
        writable.put(def.id(), roles);
      }
    }

    body.append("  /** 对象 id → 可直写该对象的角色。空缺即「无直写通道」。 */\n");
    body.append("  private static final Map<String, List<String>> WRITABLE =\n");
    if (writable.isEmpty()) {
      body.append("      Map.of();\n\n");
    } else {
      body.append("      Map.ofEntries(\n");
      int index = 0;
      for (Map.Entry<String, List<String>> entry : writable.entrySet()) {
        body.append("          Map.entry(\"")
            .append(escape(entry.getKey()))
            .append("\", ")
            .append(stringList(entry.getValue()))
            .append(")");
        body.append(index == writable.size() - 1 ? ");\n\n" : ",\n");
        index++;
      }
    }

    body.append("  /** 某角色是否可直写指定对象类型。 */\n");
    body.append("  public static boolean canWrite(String role, String objectTypeId) {\n");
    body.append("    if (role == null || objectTypeId == null) {\n");
    body.append("      return false;\n");
    body.append("    }\n");
    body.append("    return WRITABLE.getOrDefault(objectTypeId, List.of()).contains(role);\n");
    body.append("  }\n\n");

    body.append("  /** 该对象类型是否有直写通道。 */\n");
    body.append("  public static boolean isWritable(String objectTypeId) {\n");
    body.append("    return WRITABLE.containsKey(objectTypeId);\n");
    body.append("  }\n\n");

    body.append("  /** 可直写该对象的角色清单。 */\n");
    body.append("  public static List<String> writersOf(String objectTypeId) {\n");
    body.append("    return WRITABLE.getOrDefault(objectTypeId, List.of());\n");
    body.append("  }\n");
    body.append("}\n");
    return body.toString();
  }

  /**
   * 某对象类型是否应当生成 CRUD 写端点。
   *
   * <p>无写权限即不生成 —— 见类注释的说明。
   */
  static boolean hasWriteEndpoint(GeneratorContext ctx, ObjectTypeDef def) {
    return def.hasWritePermission();
  }

  private static String stringList(List<String> values) {
    if (values == null || values.isEmpty()) {
      return "List.of()";
    }
    List<String> parts = new ArrayList<>();
    for (String value : values) {
      parts.add("\"" + escape(value) + "\"");
    }
    return "List.of(" + String.join(", ", parts) + ")";
  }

  private static String escape(String value) {
    return value.replace("\\", "\\\\").replace("\"", "\\\"");
  }
}
