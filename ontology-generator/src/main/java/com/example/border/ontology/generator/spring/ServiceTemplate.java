package com.example.border.ontology.generator.spring;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.PropertyDef;
import java.util.ArrayList;
import java.util.List;

/**
 * Service 层模板。
 *
 * <p>为每个 Object Type 生成一个 {@code <实体名>Service}，承担三件事：
 *
 * <ul>
 *   <li><b>事务边界</b> —— 写操作（创建 / 更新 / 删除）的 {@code @Transactional} 落在这里，
 *       <b>不在 Controller 上</b>。Controller 保持无状态，只做协议适配。
 *   <li><b>业务规则入口</b> —— 需要跨实体、跨表的业务逻辑落在这里，
 *       生成器产出的只是骨架与最简实现，使用者在 {@code extension/} 里扩展。
 *   <li><b>DTO 边界</b> —— Controller 与 Service 之间只传 DTO，不传实体。
 * </ul>
 *
 * <p><b>为什么 Controller 不能直连 Repository</b>：直连的 Controller 没有事务边界可挂，
 * 写操作的原子性无处安放；业务逻辑会散落在 Controller 里，Controller 立刻变成「大对象」，
 * 复用与测试都无从谈起。本层是 Spring 三层架构的中间层，缺了它整套分层约束就落空。
 *
 * <p><b>分页</b>：列表查询一律走 {@code Pageable}，返回 {@code Page<Dto>} ——
 * 无界列表在数据量涨上去时是 OOM 的直接来源。
 */
public final class ServiceTemplate {

  private ServiceTemplate() {}

  /** 渲染 Service 源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ObjectTypeDef def) {
    String entityName = SpringGenerator.entityClassName(def.id());
    String dtoName = entityName.replace("Entity", "Dto");
    String repositoryName = entityName.replace("Entity", "Repository");
    String mapperName = entityName.replace("Entity", "Mapper");
    String serviceName = entityName.replace("Entity", "Service");
    List<PropertyDef> properties = new ArrayList<>(def.properties());
    properties.addAll(ctx.ontology().sharedProperties().values());

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".service;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add(SpringGenerator.BASE_PACKAGE + ".dto." + dtoName);
    imports.add(SpringGenerator.BASE_PACKAGE + ".entity." + entityName);
    imports.add(SpringGenerator.BASE_PACKAGE + ".mapper." + mapperName);
    imports.add(SpringGenerator.BASE_PACKAGE + ".repository." + repositoryName);
    imports.add(SpringGenerator.BASE_PACKAGE + ".support.UlidGenerator");
    imports.add("java.util.List");
    imports.add("java.util.Optional");
    imports.add("org.springframework.data.domain.Page");
    imports.add("org.springframework.data.domain.Pageable");
    imports.add("org.springframework.stereotype.Service");
    imports.add("org.springframework.transaction.annotation.Transactional");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * ")
        .append(def.name() == null ? def.id() : def.name())
        .append("（")
        .append(def.id())
        .append("）的应用服务。\n");
    body.append(" *\n");
    body.append(" * <p>写操作的事务边界在本类上 —— Controller 不带事务，业务逻辑不在 Controller。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" * <p>业务逻辑请在本类的手写扩展点中补充，生成器不会覆盖 {@code extension/} 目录。\n");
    body.append(" */\n");
    body.append("@Service\n");
    body.append("public class ").append(serviceName).append(" {\n\n");

    body.append("  private final ").append(repositoryName).append(" repository;\n\n");
    body.append("  private final ").append(mapperName).append(" mapper;\n\n");
    body.append("  public ")
        .append(serviceName)
        .append("(")
        .append(repositoryName)
        .append(" repository, ")
        .append(mapperName)
        .append(" mapper) {\n");
    body.append("    this.repository = repository;\n");
    body.append("    this.mapper = mapper;\n");
    body.append("  }\n\n");

    // ---- 分页列表 ----
    body.append("  /**\n");
    body.append("   * 分页列出记录。\n");
    body.append("   *\n");
    body.append("   * <p>一律分页 —— 无界列表在数据量涨上去时是 OOM 的直接来源。\n");
    body.append("   *\n");
    body.append("   * @param pageable 分页参数（页码、每页条数、排序）\n");
    body.append("   * @return 分页结果\n");
    body.append("   */\n");
    body.append("  @Transactional(readOnly = true)\n");
    body.append("  public Page<").append(dtoName).append("> list(Pageable pageable) {\n");
    body.append("    return repository.findAll(pageable).map(mapper::toDto);\n");
    body.append("  }\n\n");

    // ---- 单条读取 ----
    body.append("  /**\n");
    body.append("   * 按主键读取单条记录。\n");
    body.append("   *\n");
    body.append("   * @param id 物理主键（ULID）\n");
    body.append("   * @return 记录；不存在时为空\n");
    body.append("   */\n");
    body.append("  @Transactional(readOnly = true)\n");
    body.append("  public Optional<").append(dtoName).append("> get(String id) {\n");
    body.append("    return repository.findById(id).map(mapper::toDto);\n");
    body.append("  }\n\n");

    // ---- 创建 ----
    body.append("  /**\n");
    body.append("   * 创建记录。\n");
    body.append("   *\n");
    body.append("   * <p>主键为空时用 {@code UlidGenerator} 生成 ULID 主键。\n");
    body.append("   *\n");
    body.append("   * @param dto 待创建内容\n");
    body.append("   * @return 创建后的记录\n");
    body.append("   */\n");
    body.append("  @Transactional\n");
    body.append("  public ").append(dtoName).append(" create(").append(dtoName).append(" dto) {\n");
    body.append("    ").append(entityName).append(" entity = mapper.toEntity(dto);\n");
    body.append("    if (entity.getId() == null || entity.getId().isBlank()) {\n");
    body.append("      entity.setId(UlidGenerator.newUlid());\n");
    body.append("    }\n");
    body.append("    return mapper.toDto(repository.save(entity));\n");
    body.append("  }\n\n");

    // ---- 更新 ----
    body.append("  /**\n");
    body.append("   * 按主键更新记录。\n");
    body.append("   *\n");
    body.append("   * @param id 物理主键（ULID）\n");
    body.append("   * @param dto 待更新内容\n");
    body.append("   * @return 更新后的记录；目标不存在时为空\n");
    body.append("   */\n");
    body.append("  @Transactional\n");
    body.append("  public Optional<").append(dtoName).append("> update(String id, ").append(dtoName)
        .append(" dto) {\n");
    body.append("    return repository\n");
    body.append("        .findById(id)\n");
    body.append("        .map(\n");
    body.append("            entity -> {\n");
    body.append("              mapper.update(dto, entity);\n");
    body.append("              return mapper.toDto(repository.save(entity));\n");
    body.append("            });\n");
    body.append("  }\n\n");

    // ---- 删除 ----
    body.append("  /**\n");
    body.append("   * 按主键删除记录。\n");
    body.append("   *\n");
    body.append("   * @param id 物理主键（ULID）\n");
    body.append("   * @return 是否确实删除了记录\n");
    body.append("   */\n");
    body.append("  @Transactional\n");
    body.append("  public boolean delete(String id) {\n");
    body.append("    if (!repository.existsById(id)) {\n");
    body.append("      return false;\n");
    body.append("    }\n");
    body.append("    repository.deleteById(id);\n");
    body.append("    return true;\n");
    body.append("  }\n\n");

    body.append("}\n");
    return body.toString();
  }

  /** Service 类名：{@code otp_vessel} → {@code VesselService}。 */
  public static String serviceClassName(String objectTypeId) {
    return SpringGenerator.entityClassName(objectTypeId).replace("Entity", "Service");
  }

  /** 未使用的属性列表保留占位 —— 供未来按属性生成索引与查询条件。 */
  static List<PropertyDef> indexableProperties(ObjectTypeDef def) {
    List<PropertyDef> result = new ArrayList<>();
    for (PropertyDef property : def.properties()) {
      if (property.required()) {
        result.add(property);
      }
    }
    return result;
  }
}
