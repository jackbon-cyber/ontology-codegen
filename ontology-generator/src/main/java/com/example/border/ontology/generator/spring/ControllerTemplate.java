package com.example.border.ontology.generator.spring;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.model.ObjectTypeDef;
import java.util.List;

/**
 * CRUD Controller 模板。
 *
 * <p>路径 {@code /api/v1/<对象 id kebab 化>}，提供分页列表、按主键读取详情、创建、更新与删除。
 *
 * <p><b>四条硬约束</b>（都由架构测试守护）：
 *
 * <ul>
 *   <li><b>Controller 不直连 Repository</b> —— 一律经 {@code <实体名>Service}。
 *       直连意味着没有事务边界可挂，业务逻辑会散落进 Controller。
 *   <li><b>列表必须分页</b> —— 入参 {@code Pageable}，返回 {@code Page<Dto>}。
 *       无界列表是 OOM 的直接来源。
 *   <li><b>入参必须过 Bean Validation</b> —— {@code @Valid @RequestBody}，
 *       校验失败由统一异常处理转成 400。
 *   <li><b>写端点必须鉴权</b> —— {@code POST / PUT / DELETE} 都要校验调用方角色的
 *       {@code write:<对象id>} 权限。
 * </ul>
 *
 * <p><b>为什么写端点必须鉴权</b>：写端点是一条<b>绕过 Action 的旁路</b>。
 * 若它不鉴权，直接 {@code PUT} 布控指令的状态就能跳过 R3 人工审批闸门、
 * 跳过 Action 的规则校验、跳过审计留痕、跳过事件发布 ——
 * 前面对 R3 治理做的全部工作就此失效。
 *
 * <p><b>无写权限的对象不生成写端点</b>：像 {@code otp_control_order} 这样的对象，
 * 状态只能经 Action 变更（那些动作是 R3）。生成器据此不产出它的
 * {@code POST / PUT / DELETE} —— 没有端点可绕，才是真正的强制。
 *
 * <p>DTO ↔ 实体的映射<b>不做</b>在本类里 —— Controller 构造器注入
 * {@code <实体名>Mapper}（MapStruct 生成的映射接口）用于出参转换。
 */
public final class ControllerTemplate {

  private ControllerTemplate() {}

  /** 渲染 Controller 源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ObjectTypeDef def) {
    String entityName = SpringGenerator.entityClassName(def.id());
    String dtoName = entityName.replace("Entity", "Dto");
    String serviceName = entityName.replace("Entity", "Service");
    String controllerName = entityName.replace("Entity", "Controller");
    String basePath = "/api/v1/" + SpringGenerator.toKebabCase(def.id());
    // 该对象类型是否有直写通道 —— 决定是否产出写端点。
    boolean writable = ObjectWritePermissionsTemplate.hasWriteEndpoint(ctx, def);

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".controller;\n\n");
    body.append("import ")
        .append(SpringGenerator.BASE_PACKAGE)
        .append(".dto.")
        .append(dtoName)
        .append(";\n");
    body.append("import ")
        .append(SpringGenerator.BASE_PACKAGE)
        .append(".service.")
        .append(serviceName)
        .append(";\n");
    if (writable) {
      body.append("import ")
          .append(SpringGenerator.BASE_PACKAGE)
          .append(".support.")
          .append(ObjectWritePermissionsTemplate.CLASS_NAME)
          .append(";\n");
      body.append("import com.example.border.ontology.action.AuthorizationException;\n");
    }
    body.append("import jakarta.validation.Valid;\n");
    body.append("import org.springframework.data.domain.Page;\n");
    body.append("import org.springframework.data.domain.Pageable;\n");
    body.append("import org.springframework.http.ResponseEntity;\n");
    if (writable) {
      body.append("import org.springframework.http.HttpStatus;\n");
      body.append("import org.springframework.web.bind.annotation.DeleteMapping;\n");
      body.append("import org.springframework.web.bind.annotation.PostMapping;\n");
      body.append("import org.springframework.web.bind.annotation.PutMapping;\n");
      body.append("import org.springframework.web.bind.annotation.RequestBody;\n");
      body.append("import org.springframework.web.bind.annotation.RequestHeader;\n");
    }
    body.append("import org.springframework.web.bind.annotation.GetMapping;\n");
    body.append("import org.springframework.web.bind.annotation.PathVariable;\n");
    body.append("import org.springframework.web.bind.annotation.RequestMapping;\n");
    body.append("import org.springframework.web.bind.annotation.RestController;\n\n");
    body.append("/**\n");
    body.append(" * ")
        .append(def.name() == null ? def.id() : def.name())
        .append("（")
        .append(def.id())
        .append("）的 REST 端点。\n");
    body.append(" *\n");
    body.append(" * <p>Controller 只做协议适配：不做业务判断、不带事务、不直连 Repository、\n");
    body.append(" * 也不做实体 ↔ DTO 的映射 —— 映射由 Service 侧的 MapStruct 承担。\n");
    body.append(" *\n");
    if (writable) {
      body.append(" * <p><b>写端点带鉴权</b>：调用方角色的 {@code write:")
          .append(def.id())
          .append("} 权限在此校验，\n");
      body.append(" * 无权返回 403 PERMISSION_DENIED。\n");
      body.append(" *\n");
    } else {
      body.append(" * <p><b>本类型没有写端点</b>：其状态变更只能经 Action 完成 ——\n");
      body.append(" * 直写会绕过 Action 的规则校验、审计留痕、事件发布与 R3 人工审批闸门。\n");
      body.append(" *\n");
    }
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@RestController\n");
    body.append("@RequestMapping(\"").append(basePath).append("\")\n");
    body.append("public class ").append(controllerName).append(" {\n\n");
    body.append("    private final ").append(serviceName).append(" service;\n\n");
    body.append("    public ").append(controllerName).append("(").append(serviceName).append(" service) {\n");
    body.append("        this.service = service;\n");
    body.append("    }\n\n");

    body.append("    /** 分页列出记录。 */\n");
    body.append("    @GetMapping\n");
    body.append("    public Page<").append(dtoName).append("> list(Pageable pageable) {\n");
    body.append("        return service.list(pageable);\n");
    body.append("    }\n\n");

    body.append("    /** 按主键读取单条记录。 */\n");
    body.append("    @GetMapping(\"/{id}\")\n");
    body.append("    public ResponseEntity<").append(dtoName).append("> get(@PathVariable String id) {\n");
    body.append("        return service\n");
    body.append("                .get(id)\n");
    body.append("                .map(ResponseEntity::ok)\n");
    body.append("                .orElseGet(() -> ResponseEntity.notFound().build());\n");
    body.append("    }\n");

    if (!writable) {
      body.append("}\n");
      return body.toString();
    }

    // ---- 写端点：创建 ----
    body.append("\n");
    body.append("    /** 创建记录。 */\n");
    body.append("    @PostMapping\n");
    body.append("    public ResponseEntity<")
        .append(dtoName)
        .append("> create(\n");
    body.append("            @RequestHeader(name = \"")
        .append(ObjectWritePermissionsTemplate.ROLE_HEADER)
        .append("\", required = false) String role,\n");
    body.append("            @Valid @RequestBody ")
        .append(dtoName)
        .append(" dto) {\n");
    body.append("        checkWrite(role);\n");
    body.append("        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(dto));\n");
    body.append("    }\n\n");

    // ---- 写端点：更新 ----
    body.append("    /** 按主键更新记录。 */\n");
    body.append("    @PutMapping(\"/{id}\")\n");
    body.append("    public ResponseEntity<")
        .append(dtoName)
        .append("> update(\n");
    body.append("            @PathVariable String id,\n");
    body.append("            @RequestHeader(name = \"")
        .append(ObjectWritePermissionsTemplate.ROLE_HEADER)
        .append("\", required = false) String role,\n");
    body.append("            @Valid @RequestBody ")
        .append(dtoName)
        .append(" dto) {\n");
    body.append("        checkWrite(role);\n");
    body.append("        return service\n");
    body.append("                .update(id, dto)\n");
    body.append("                .map(ResponseEntity::ok)\n");
    body.append("                .orElseGet(() -> ResponseEntity.notFound().build());\n");
    body.append("    }\n\n");

    // ---- 写端点：删除 ----
    body.append("    /** 按主键删除记录。 */\n");
    body.append("    @DeleteMapping(\"/{id}\")\n");
    body.append("    public ResponseEntity<Void> delete(\n");
    body.append("            @PathVariable String id,\n");
    body.append("            @RequestHeader(name = \"")
        .append(ObjectWritePermissionsTemplate.ROLE_HEADER)
        .append("\", required = false) String role) {\n");
    body.append("        checkWrite(role);\n");
    body.append("        return service\n");
    body.append("                .delete(id)\n");
    body.append("                ? ResponseEntity.noContent().build()\n");
    body.append("                : ResponseEntity.notFound().build();\n");
    body.append("    }\n\n");

    // ---- 鉴权辅助 ----
    body.append("    /**\n");
    body.append("     * 校验调用方是否有直写本类型的权限。\n");
    body.append("     *\n");
    body.append("     * <p>无权时抛 {@link AuthorizationException} —— 由全局异常处理器映射为\n");
    body.append("     * 403 PERMISSION_DENIED，与 Action 通道的错误码一致。\n");
    body.append("     */\n");
    body.append("    private void checkWrite(String role) {\n");
    body.append("        if (!")
        .append(ObjectWritePermissionsTemplate.CLASS_NAME)
        .append(".canWrite(role, \"")
        .append(def.id())
        .append("\")) {\n");
    body.append("            throw new AuthorizationException(\n");
    body.append("                \"角色 \"\n");
    body.append("                    + role\n");
    body.append("                    + \" 无权直写对象类型 ")
        .append(def.id())
        .append("（需要权限 write:")
        .append(def.id())
        .append("）\");\n");
    body.append("        }\n");
    body.append("    }\n");
    body.append("}\n");
    return body.toString();
  }

  /** Controller 里用到的类型清单，供测试断言导入完整性。 */
  static List<String> expectedImports(ObjectTypeDef def) {
    String entityName = SpringGenerator.entityClassName(def.id());
    return List.of(
        SpringGenerator.BASE_PACKAGE + ".dto." + entityName.replace("Entity", "Dto"),
        SpringGenerator.BASE_PACKAGE + ".service." + entityName.replace("Entity", "Service"));
  }
}
