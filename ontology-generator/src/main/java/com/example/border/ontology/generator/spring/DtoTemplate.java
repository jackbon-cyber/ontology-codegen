package com.example.border.ontology.generator.spring;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.PropertyDef;
import java.util.ArrayList;
import java.util.List;

/**
 * DTO 模板。
 *
 * <p>生成一个 Lombok {@code @Data} 类，字段为对象类型的全部属性（含共享属性），
 * 类型按 {@code PropertyDef.type} 映射。
 *
 * <p><b>为什么是 {@code @Data} 类而不是 record</b>：DTO 与实体之间的映射由 MapStruct 承担
 * （见 {@link MapperTemplate}），而 MapStruct 需要<b>可变 JavaBean</b> ——
 * 有无参构造、有 {@code getX()} / {@code setX()} 访问器。
 * record 的 accessor 是 {@code x()} 而非 {@code getX()}，且没有无参构造，
 * {@code @MappingTarget} 的「原地改写」语义在 record 上也无法实现。
 *
 * <p>DTO 上<b>不</b>生成任何映射方法 —— 映射由 {@code <实体名>Mapper} 接口承担。
 */
public final class DtoTemplate {

  private DtoTemplate() {}

  /** 渲染 DTO 源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ObjectTypeDef def) {
    Ontology ontology = ctx.ontology();
    List<PropertyDef> properties = new ArrayList<>(def.properties());
    properties.addAll(ontology.sharedProperties().values());

    String dtoName = SpringGenerator.entityClassName(def.id()).replace("Entity", "Dto");

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".dto;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("lombok.Data");
    if (properties.stream().anyMatch(p -> "datetime".equals(p.type()))) {
      imports.add("java.time.LocalDateTime");
    }
    if (properties.stream().anyMatch(p -> "decimal".equals(p.type()))) {
      imports.add("java.math.BigDecimal");
    }
    if (properties.stream().anyMatch(PropertyDef::collection)) {
      imports.add("java.util.List");
    }
    // Bean Validation —— 必填属性落 @NotNull，枚举属性落 @Pattern，字符串落 @Size。
    // 这些注解是 Controller 上 @Valid 的实际约束力来源：没有它们，@Valid 形同虚设。
    boolean needsNotNull = properties.stream().anyMatch(p -> p.required() && !p.auto());
    boolean needsPattern =
        properties.stream().anyMatch(p -> !p.enumValues().isEmpty() && "string".equals(p.type()));
    boolean needsSize =
        properties.stream().anyMatch(p -> "string".equals(p.type()) && !p.auto());
    if (needsNotNull) {
      imports.add("jakarta.validation.constraints.NotNull");
    }
    if (needsPattern) {
      imports.add("jakarta.validation.constraints.Pattern");
    }
    if (needsSize) {
      imports.add("jakarta.validation.constraints.Size");
    }
    imports.stream().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * ").append(def.name() == null ? def.id() : def.name()).append("（")
        .append(def.id()).append("）的传输对象。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Data\n");
    body.append("public class ").append(dtoName).append(" {\n\n");

    for (PropertyDef property : properties) {
      appendValidation(body, property);
      body.append("    private ")
          .append(SpringGenerator.javaType(property))
          .append(" ")
          .append(SpringGenerator.toCamelCase(property.name()))
          .append(";\n\n");
    }

    // 无参构造：MapStruct 的 toEntity 需要它。
    body.append("    public ").append(dtoName).append("() {}\n\n");

    // 显式写出访问器：即使 Lombok 缺席（注解处理器未生效），DTO 仍是可映射的 JavaBean。
    for (PropertyDef property : properties) {
      String field = SpringGenerator.toCamelCase(property.name());
      String type = SpringGenerator.javaType(property);
      String capitalized = SpringGenerator.capitalize(field);
      body.append("    public ").append(type).append(" get").append(capitalized)
          .append("() {\n        return ").append(field).append(";\n    }\n\n");
      body.append("    public void set").append(capitalized).append("(").append(type)
          .append(" ").append(field).append(") {\n        this.").append(field).append(" = ")
          .append(field).append(";\n    }\n\n");
    }

    body.append("}\n");
    return body.toString();
  }

  /**
   * 为一个属性追加 Bean Validation 约束。
   *
   * <p>三条规则：
   *
   * <ul>
   *   <li><b>必填且非自动填充</b> → {@code @NotNull}。自动属性（{@code auto: now}）由框架兜底，
   *       不该要求调用方传，否则正常创建也会被拒。
   *   <li><b>枚举取值</b> → {@code @Pattern}，正则由枚举值拼出。
   *   <li><b>字符串</b> → {@code @Size(max = 255)}，与 DDL 中的 {@code VARCHAR(255)} 对齐，
   *       避免超长值在数据库层才炸。
   * </ul>
   */
  private static void appendValidation(StringBuilder body, PropertyDef property) {
    boolean isString = "string".equals(property.type());
    if (property.required() && !property.auto()) {
      body.append("    @NotNull\n");
    }
    if (!property.enumValues().isEmpty() && isString) {
      body.append("    @Pattern(regexp = \"")
          .append(enumRegexp(property.enumValues()))
          .append("\")\n");
    }
    if (isString && !property.auto()) {
      body.append("    @Size(max = 255)\n");
    }
  }

  /**
   * 枚举取值拼成正则。
   *
   * <p>用 {@code Pattern.quote} 逐个转义，避免枚举值里的正则元字符（如 {@code +}）被误解。
   *
   * <p><b>注意反斜杠要转义两次</b>：{@code Pattern.quote} 产出的是 {@code \Q值\E}，
   * 而这段文本最终要落进 Java 源码的字符串字面量里 —— 字面量中的 {@code \} 必须写成
   * {@code \\}，否则生成的源码会出现「illegal escape character」。
   */
  private static String enumRegexp(List<String> enumValues) {
    List<String> quoted = new ArrayList<>();
    for (String value : enumValues) {
      quoted.add(java.util.regex.Pattern.quote(value).replace("\\", "\\\\"));
    }
    return String.join("|", quoted);
  }
}
