package com.example.border.ontology.generator.openapi;

import com.example.border.ontology.generator.Generator;
import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.ProvenanceWriter;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.OutcomeBranch;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * OpenAPI 契约生成器。
 *
 * <p>产出 {@code openapi.yaml}：每个 Object Type 一组查询端点，每个 Action Type 一个
 * {@code POST /api/v1/actions/{actionId}} 端点。
 *
 * <p>Action 的描述里逐条列出 {@code outcome} 分支的条件与产出事件 ——
 * 调用方只看契约就能知道该 Action 有几条执行路径。
 *
 * <p><b>写端点只在对象类型有直写权限时才出现在契约里</b>：
 * 无写权限的对象（如布控指令）只能经 Action 变更状态，
 * 契约里也不该出现可绕过的旁路 —— 否则调用方会照着契约去调一个不该存在的端点。
 */
public final class OpenApiGenerator implements Generator {

  private static final String API_PREFIX = "/api/v1";

  @Override
  public String name() {
    return "openapi";
  }

  @Override
  public void generate(GeneratorContext ctx) throws IOException {
    String yaml = render(ctx);
    Path target = ctx.generatedRoot().resolve("openapi.yaml");
    Files.createDirectories(target.getParent());
    ProvenanceWriter.writeHeader(
        target, ctx.provenancePath("ontology.yaml"), ctx.ontologyVersion(), ctx.contentHash());
    Files.writeString(
        target, yaml, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
  }

  /** 渲染 OpenAPI 文档（不含溯源首行）。 */
  public String render(GeneratorContext ctx) {
    StringBuilder sb = new StringBuilder();
    sb.append("openapi: 3.0.3\n");
    sb.append("info:\n");
    sb.append("  title: ").append(quote(ctx.ontology().id())).append("\n");
    sb.append("  version: ").append(quote(ctx.ontologyVersion())).append("\n");
    sb.append("  description: ")
        .append(quote("由本体投影生成的 API 契约（ontology " + ctx.ontologyVersion() + "）"))
        .append("\n");
    sb.append("paths:\n");

    for (ObjectTypeDef def : ctx.ontology().objectTypes().values()) {
      String base = API_PREFIX + "/" + kebab(def.id());
      sb.append("  ").append(base).append(":\n");
      sb.append("    get:\n");
      sb.append("      summary: ").append(quote("列出" + name(def))).append("\n");
      sb.append("      operationId: ").append(quote("list" + camel(def.id()))).append("\n");
      sb.append("      responses:\n");
      sb.append("        '200':\n");
      sb.append("          description: ").append(quote("查询结果列表")).append("\n");

      sb.append("  ").append(base).append("/{id}:\n");
      sb.append("    get:\n");
      sb.append("      summary: ").append(quote("读取单个" + name(def))).append("\n");
      sb.append("      operationId: ").append(quote("get" + camel(def.id()))).append("\n");
      sb.append("      parameters:\n");
      sb.append("        - name: id\n");
      sb.append("          in: path\n");
      sb.append("          required: true\n");
      sb.append("          schema:\n");
      sb.append("            type: string\n");
      sb.append("      responses:\n");
      sb.append("        '200':\n");
      sb.append("          description: ").append(quote("查询结果")).append("\n");
      sb.append("        '404':\n");
      sb.append("          description: ").append(quote("对象不存在")).append("\n");

      // 写端点只在该对象类型有直写权限时才存在 ——
      // 无写权限的对象（如布控指令）只能经 Action 变更，契约里也不该出现旁路。
      if (!def.hasWritePermission()) {
        continue;
      }
      String writers = String.join(" / ", def.rolesFor(ObjectTypeDef.PERMISSION_WRITE));

      sb.append("    post:\n");
      sb.append("      summary: ").append(quote("创建" + name(def))).append("\n");
      sb.append("      operationId: ").append(quote("create" + camel(def.id()))).append("\n");
      sb.append("      description: ")
          .append(quote("需直写权限 write:" + def.id() + "（可写角色：" + writers + "）"))
          .append("\n");
      sb.append("      responses:\n");
      sb.append("        '201':\n");
      sb.append("          description: ").append(quote("创建成功")).append("\n");
      sb.append("        '403':\n");
      sb.append("          description: ").append(quote("角色无直写权限 PERMISSION_DENIED")).append("\n");

      sb.append("    put:\n");
      sb.append("      summary: ").append(quote("更新" + name(def))).append("\n");
      sb.append("      operationId: ").append(quote("update" + camel(def.id()))).append("\n");
      sb.append("      description: ")
          .append(quote("需直写权限 write:" + def.id() + "（可写角色：" + writers + "）"))
          .append("\n");
      sb.append("      responses:\n");
      sb.append("        '200':\n");
      sb.append("          description: ").append(quote("更新成功")).append("\n");
      sb.append("        '403':\n");
      sb.append("          description: ").append(quote("角色无直写权限 PERMISSION_DENIED")).append("\n");

      sb.append("    delete:\n");
      sb.append("      summary: ").append(quote("删除" + name(def))).append("\n");
      sb.append("      operationId: ").append(quote("delete" + camel(def.id()))).append("\n");
      sb.append("      description: ")
          .append(quote("需直写权限 write:" + def.id() + "（可写角色：" + writers + "）"))
          .append("\n");
      sb.append("      responses:\n");
      sb.append("        '204':\n");
      sb.append("          description: ").append(quote("删除成功")).append("\n");
      sb.append("        '403':\n");
      sb.append("          description: ").append(quote("角色无直写权限 PERMISSION_DENIED")).append("\n");
    }

    for (ActionTypeDef action : ctx.ontology().actionTypes().values()) {
      String path = API_PREFIX + "/actions/" + action.id();
      sb.append("  ").append(path).append(":\n");
      sb.append("    post:\n");
      sb.append("      summary: ").append(quote(name(action))).append("\n");
      sb.append("      operationId: ").append(quote(action.id())).append("\n");
      sb.append("      description: ").append(quote(describeAction(action))).append("\n");
      sb.append("      responses:\n");
      sb.append("        '200':\n");
      sb.append("          description: ").append(quote("执行结果")).append("\n");
    }

    appendGovernancePaths(sb);
    return sb.toString();
  }

  /**
   * 追加治理四表的查询端点与待办执行端点。
   *
   * <p>四个治理表各有<b>一个</b>列表端点，筛选维度通过 query 参数传入 ——
   * 维度全部可选，不传即不限。分页参数为 {@code page}（从 0 起）与 {@code size}。
   *
   * <p>待办执行端点只有一个：{@code POST /api/v1/pending-actions/{id}/execute}。
   * 它<b>按待执行动作自身的契约执行</b>，不走旁路 —— 若该动作是 R3（要求先审批），
   * 直调会被闸门挡下并返回 {@code RISK_REQUIRES_APPROVAL}。
   */
  private void appendGovernancePaths(StringBuilder sb) {
    appendGovernanceList(
        sb,
        API_PREFIX + "/pending-actions",
        "listPendingActions",
        "列出待办",
        "后续待执行的 Action。筛选维度：status / sourceAction / actionId，均可选。");
    appendGovernanceList(
        sb,
        API_PREFIX + "/approval-requests",
        "listApprovalRequests",
        "列出审批单",
        "需人工批准才能执行的 Action。筛选维度：status / actionId，均可选。");
    appendGovernanceList(
        sb,
        API_PREFIX + "/action-proposals",
        "listActionProposals",
        "列出提案",
        "待审批的动作提案。筛选维度：status / actionId，均可选。");
    appendGovernanceList(
        sb,
        API_PREFIX + "/action-audits",
        "listActionAudits",
        "列出审计留痕",
        "动作执行的取证记录。筛选维度：actionId / targetObjectType / targetKey，均可选。");

    sb.append("  ").append(API_PREFIX).append("/pending-actions/{id}/execute:\n");
    sb.append("    post:\n");
    sb.append("      summary: ").append(quote("执行一条待办")).append("\n");
    sb.append("      operationId: ").append(quote("executePendingAction")).append("\n");
    sb.append("      description: ")
        .append(
            quote(
                "按待执行动作自身的契约执行该待办（参数 → 目标 → 规则 → 权限 → R3 闸门 → 幂等 → 事务）。"
                    + "幂等键由待办 id 派生（pending-action:{id}），重复执行只重放首次结果。"
                    + "若该动作是 R3，直调被闸门拦下并返回 RISK_REQUIRES_APPROVAL。"))
        .append("\n");
    sb.append("      parameters:\n");
    sb.append("        - name: id\n");
    sb.append("          in: path\n");
    sb.append("          required: true\n");
    sb.append("          schema:\n");
    sb.append("            type: string\n");
    sb.append("        - name: X-Role\n");
    sb.append("          in: header\n");
    sb.append("          required: false\n");
    sb.append("          schema:\n");
    sb.append("            type: string\n");
    sb.append("      responses:\n");
    sb.append("        '200':\n");
    sb.append("          description: ").append(quote("执行结果")).append("\n");
    sb.append("        '404':\n");
    sb.append("          description: ").append(quote("待办或待执行动作不存在 NOT_FOUND")).append("\n");
    sb.append("        '422':\n");
    sb.append("          description: ").append(quote("待办已执行 PRECONDITION_FAILED")).append("\n");
    sb.append("        '403':\n");
    sb.append("          description: ")
        .append(quote("角色无权 PERMISSION_DENIED，或 R3 动作被闸门拦下 RISK_REQUIRES_APPROVAL"))
        .append("\n");
  }

  /** 追加一个治理表的列表端点。 */
  private void appendGovernanceList(
      StringBuilder sb, String path, String operationId, String summary, String description) {
    sb.append("  ").append(path).append(":\n");
    sb.append("    get:\n");
    sb.append("      summary: ").append(quote(summary)).append("\n");
    sb.append("      operationId: ").append(quote(operationId)).append("\n");
    sb.append("      description: ").append(quote(description)).append("\n");
    sb.append("      parameters:\n");
    sb.append("        - name: page\n");
    sb.append("          in: query\n");
    sb.append("          required: false\n");
    sb.append("          schema:\n");
    sb.append("            type: integer\n");
    sb.append("            default: 0\n");
    sb.append("        - name: size\n");
    sb.append("          in: query\n");
    sb.append("          required: false\n");
    sb.append("          schema:\n");
    sb.append("            type: integer\n");
    sb.append("            default: 50\n");
    sb.append("      responses:\n");
    sb.append("        '200':\n");
    sb.append("          description: ").append(quote("分页查询结果")).append("\n");
  }

  /** 描述一个 Action：含风险等级与各 outcome 分支的条件与产出事件。 */
  private String describeAction(ActionTypeDef action) {
    StringBuilder sb = new StringBuilder();
    sb.append(name(action)).append("（").append(action.id()).append("）");
    sb.append("，风险等级 ").append(action.riskLevel());
    if (action.summary() != null && !action.summary().isBlank()) {
      sb.append("；").append(action.summary().replace("\n", " "));
    }
    if (!action.hasOutcome()) {
      sb.append("；无条件化分支");
      return sb.toString();
    }
    List<OutcomeBranch> branches = action.outcome().outcomes();
    sb.append("；共 ").append(branches.size()).append(" 条分支（判据字段 ")
        .append(action.outcome().field())
        .append("）");
    for (int i = 0; i < branches.size(); i++) {
      OutcomeBranch branch = branches.get(i);
      sb.append("；分支 ").append(i + 1).append("：条件 ").append(condition(branch.when()));
      if (!branch.events().isEmpty()) {
        sb.append("，产出事件 ");
        sb.append(
            branch.events().stream().map(EventDef::type).reduce((a, b) -> a + ", " + b).orElse(""));
      }
      if (!branch.pendingActions().isEmpty()) {
        sb.append("，后续待办 ");
        sb.append(
            branch.pendingActions().stream()
                .map(p -> p.action())
                .reduce((a, b) -> a + ", " + b)
                .orElse(""));
      }
      if (!branch.requiredApproval().isEmpty()) {
        sb.append("，需人工审批 ");
        sb.append(
            branch.requiredApproval().stream()
                .map(r -> r.action())
                .reduce((a, b) -> a + ", " + b)
                .orElse(""));
      }
    }
    return sb.toString();
  }

  /** 描述分支条件。 */
  private String condition(ConditionDef when) {
    if (when == null) {
      return "（无条件，默认分支）";
    }
    String value = String.valueOf(when.value());
    if ("in".equals(when.operator()) && when.value() instanceof List<?> values) {
      List<String> parts = new ArrayList<>();
      for (Object item : values) {
        parts.add(String.valueOf(item));
      }
      value = "[" + String.join(", ", parts) + "]";
    }
    return when.operator() + " " + value;
  }

  private String name(ObjectTypeDef def) {
    return def.name() == null ? def.id() : def.name();
  }

  private String name(ActionTypeDef action) {
    return action.name() == null ? action.id() : action.name();
  }

  /** YAML 双引号字符串（内部双引号与反斜杠转义）。 */
  private static String quote(String value) {
    String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    return "\"" + escaped + "\"";
  }

  private static String camel(String id) {
    StringBuilder sb = new StringBuilder();
    boolean upper = false;
    for (char c : id.toCharArray()) {
      if (c == '_' || c == '-') {
        upper = true;
        continue;
      }
      sb.append(upper ? Character.toUpperCase(c) : c);
      upper = false;
    }
    return sb.toString();
  }

  private static String kebab(String id) {
    return id.replace('_', '-').toLowerCase();
  }
}
