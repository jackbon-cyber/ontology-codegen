package com.example.border.ontology.generator.spring;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import java.util.ArrayList;
import java.util.List;

/**
 * MapStruct 映射接口模板。
 *
 * <p>产出 {@code com.example.border.app.mapper.<实体名>Mapper} —— 一个
 * {@code @Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)}
 * 接口，由 MapStruct 注解处理器在消费方（{@code generated-app}）生成实现类并注册为 Spring Bean。
 *
 * <p><b>为什么显式写 {@code unmappedTargetPolicy = ERROR}</b>：MapStruct 的默认值是
 * {@link org.mapstruct.ReportingPolicy#WARN}，未映射的目标属性只会产生 warning。
 * 若忽略清单漏项（实体加了字段、DTO 或忽略清单没跟上），warning 会被编译日志淹没，
 * 「实体与 mapper 不一致」这条回归防线就会形同虚设。显式设为 {@code ERROR} 后，
 * 漏项直接让生成物<b>编译失败</b> —— 这是 I-2 与 I-5 共同依赖的守护。
 *
 * <p><b>方法签名</b>（三个，覆盖双向映射）：
 *
 * <ul>
 *   <li>{@code <实体名>Dto toDto(<实体名>Entity entity)} —— 实体 → DTO（出参方向）；
 *   <li>{@code <实体名>Entity toEntity(<实体名>Dto dto)} —— DTO → 实体（新建方向）；
 *   <li>{@code void update(<实体名>Dto dto, @MappingTarget <实体名>Entity entity)} ——
 *       DTO → 实体的<b>原地改写</b>（部分更新方向）。
 * </ul>
 *
 * <p>为什么要有 {@code update} 这一个「看似冗余」的方法：{@code @MappingTarget} 的原地改写语义
 * 只有在目标侧是<b>可变 JavaBean</b> 时才成立，而 record 无法承载它。
 * {@code toEntity} 只能产出新实例（适合新增），{@code update} 才能落到既有实例上（适合更新）——
 * 两者语义不同，不是同一件事的两种写法。
 */
public final class MapperTemplate {

  private MapperTemplate() {}

  /** 渲染 mapper 接口源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ObjectTypeDef def) {
    String entityName = SpringGenerator.entityClassName(def.id());
    String dtoName = entityName.replace("Entity", "Dto");
    String mapperName = entityName.replace("Entity", "Mapper");
    List<String> ignored = ignoredTargets(ctx.ontology(), def);

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".mapper;\n\n");
    body.append("import ")
        .append(SpringGenerator.BASE_PACKAGE)
        .append(".dto.")
        .append(dtoName)
        .append(";\n");
    body.append("import ")
        .append(SpringGenerator.BASE_PACKAGE)
        .append(".entity.")
        .append(entityName)
        .append(";\n");
    body.append("import org.mapstruct.Mapper;\n");
    body.append("import org.mapstruct.Mapping;\n");
    body.append("import org.mapstruct.MappingTarget;\n");
    body.append("import org.mapstruct.ReportingPolicy;\n\n");
    body.append("/**\n");
    body.append(" * ")
        .append(def.name() == null ? def.id() : def.name())
        .append("（")
        .append(def.id())
        .append("）的传输对象映射接口。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Mapper(componentModel = \"spring\", unmappedTargetPolicy = ReportingPolicy.ERROR)\n");
    body.append("public interface ").append(mapperName).append(" {\n\n");

    body.append("    /** 实体 → DTO。 */\n");
    body.append("    ").append(dtoName).append(" toDto(").append(entityName).append(" entity);\n\n");

    body.append("    /** DTO → 新实体。 */\n");
    appendIgnores(body, ignored);
    body.append("    ").append(entityName).append(" toEntity(").append(dtoName).append(" dto);\n\n");

    body.append("    /** DTO → 原地更新既有实体。 */\n");
    appendIgnores(body, ignored);
    body.append("    void update(").append(dtoName).append(" dto, @MappingTarget ").append(entityName)
        .append(" entity);\n");
    body.append("}\n");
    return body.toString();
  }

  /**
   * 需要显式忽略的目标属性。
   *
   * <p>DTO 上只有对象属性（自身属性 + 共享属性），因此下列目标属性在 DTO 里没有来源，
   * 必须显式忽略。生成的 mapper 上带了
   * {@code unmappedTargetPolicy = ReportingPolicy.ERROR}（见 {@link #render}），
   * 因此任何未映射的目标属性都会让 MapStruct <b>编译失败</b>（不是 warning）：
   *
   * <ul>
   *   <li>{@code id} —— 物理主键（ULID），由 Controller 用 {@code UlidGenerator} 赋值，不由 DTO 决定；
   *   <li>关系字段 —— 外键指向的关联实体与反向集合，属于实体内部结构，不进传输对象。
   * </ul>
   *
   * <p>关系字段的取法必须与 {@code EntityTemplate} 完全一致（同一套 {@code RelationPlan} 规则），
   * 否则会出现「实体上有、但 mapper 没忽略」的目标属性 —— 由于策略是 {@code ERROR}，
   * 这会让生成物<b>编译失败</b>，从而在构建期就暴露「实体与 mapper 不一致」。
   */
  private static List<String> ignoredTargets(Ontology ontology, ObjectTypeDef def) {
    List<String> targets = new ArrayList<>();
    targets.add("id");
    RelationPlan plan = RelationPlan.of(ontology);
    for (LinkTypeDef link : EntityTemplate.owningLinks(ontology, plan, def)) {
      targets.add(SpringGenerator.toCamelCase(link.id()));
    }
    for (LinkTypeDef link : EntityTemplate.reverseCollections(ontology, def)) {
      targets.add(SpringGenerator.toCamelCase(link.id()));
    }
    return targets;
  }

  /** 追加「忽略」的映射注解。 */
  private static void appendIgnores(StringBuilder body, List<String> ignored) {
    for (String target : ignored) {
      body.append("    @Mapping(target = \"").append(target).append("\", ignore = true)\n");
    }
  }
}
