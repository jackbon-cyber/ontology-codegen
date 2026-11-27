package com.example.border.ontology.generator.spring;

import com.example.border.ontology.generator.Generator;
import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.ProvenanceWriter;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.PropertyDef;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Spring 代码生成器。
 *
 * <p>为每个 Object Type 生成实体、DTO、MapStruct 映射接口、Repository 与 CRUD Controller；
 * 为每条 {@code many_to_many} 关系生成一张中间表实体。
 *
 * <p><b>用户代码边界</b>：生成物一律写入 {@code <outputRoot>/generated/} 下的固定子目录，
 * 任何路径中含 {@code extension} 段的目录都<b>永不写入</b> —— 那是使用者手写的扩展点。
 */
public final class SpringGenerator implements Generator {

  /** 生成物的包根。 */
  public static final String BASE_PACKAGE = "com.example.border.app";

  @Override
  public String name() {
    return "spring";
  }

  @Override
  public void generate(GeneratorContext ctx) throws IOException {
    // ULID 生成器 —— 实体主键的值来源，必须与实体一起生成。
    write(
        ctx,
        UlidTemplate.packagePath() + UlidTemplate.fileName(),
        UlidTemplate.render(),
        ctx.descriptorSourcePath());

    // 对象直写权限投影 —— CRUD 写端点的鉴权依据。
    write(
        ctx,
        SpringGenerator.packagePath("support")
            + ObjectWritePermissionsTemplate.CLASS_NAME
            + ".java",
        ObjectWritePermissionsTemplate.render(ctx),
        ctx.descriptorSourcePath());

    for (ObjectTypeDef def : ctx.ontology().objectTypes().values()) {
      String source = ctx.provenancePath(def.sourceFile());

      write(
          ctx,
          packagePath("entity") + SpringGenerator.entityClassName(def.id()) + ".java",
          EntityTemplate.render(ctx, def),
          source);

      write(
          ctx,
          packagePath("dto") + SpringGenerator.entityClassName(def.id()).replace("Entity", "Dto")
              + ".java",
          DtoTemplate.render(ctx, def),
          source);

      write(
          ctx,
          packagePath("mapper") + SpringGenerator.entityClassName(def.id()).replace("Entity", "Mapper")
              + ".java",
          MapperTemplate.render(ctx, def),
          source);

      write(
          ctx,
          packagePath("repository")
              + SpringGenerator.entityClassName(def.id()).replace("Entity", "Repository")
              + ".java",
          RepositoryTemplate.render(ctx, def),
          source);

      write(
          ctx,
          packagePath("service") + SpringGenerator.entityClassName(def.id()).replace("Entity", "Service")
              + ".java",
          ServiceTemplate.render(ctx, def),
          source);

      write(
          ctx,
          packagePath("controller")
              + SpringGenerator.entityClassName(def.id()).replace("Entity", "Controller")
              + ".java",
          ControllerTemplate.render(ctx, def),
          source);
    }

    for (LinkTypeDef link : ctx.ontology().linkTypes().values()) {
      if (!"many_to_many".equals(link.cardinality())) {
        continue;
      }
      write(
          ctx,
          packagePath("entity") + SpringGenerator.joinEntityClassName(link) + ".java",
          EntityTemplate.renderJoinEntity(ctx, link),
          ctx.provenancePath(link.sourceFile()));
    }
  }

  /** 生成物相对于 {@code generated/} 的包目录（{@code com/example/border/app/entity/}）。 */
  static String packagePath(String leaf) {
    return BASE_PACKAGE.replace('.', '/') + "/" + leaf + "/";
  }

  // ------------------------------------------------------------------
  // 命名规则
  // ------------------------------------------------------------------

  /** 对象类型 id 去前缀后转驼峰：{@code otp_control_order} → {@code ControlOrder}。 */
  static String baseClassName(String objectTypeId) {
    String id = objectTypeId;
    int underscore = id.indexOf('_');
    if (underscore >= 0 && id.startsWith("otp_")) {
      id = id.substring("otp_".length());
    }
    return capitalize(toCamelCase(id));
  }

  /** 实体类名：{@code otp_control_order} → {@code ControlOrderEntity}。 */
  public static String entityClassName(String objectTypeId) {
    return baseClassName(objectTypeId) + "Entity";
  }

  /** 中间表实体类名：{@code TASK_EVIDENCE_LINK} → {@code TaskEvidenceLinkEntity}。 */
  public static String joinEntityClassName(LinkTypeDef link) {
    return capitalize(toCamelCase(link.id())) + "Entity";
  }

  /**
   * snake_case / UPPER_SNAKE → camelCase。
   *
   * <p>全大写的单词（如关系 id {@code BELONGS_TO_WARD}）整词降为小写，
   * 否则生成的字段名会变成 {@code BELONGSTOWARD} 这种不可读形态。
   */
  public static String toCamelCase(String name) {
    String[] parts = name.split("[_\\- ]+");
    StringBuilder sb = new StringBuilder();
    boolean first = true;
    for (String part : parts) {
      if (part.isEmpty()) {
        continue;
      }
      if (isAllUpper(part)) {
        part = part.toLowerCase();
      }
      sb.append(first ? part : capitalize(part));
      first = false;
    }
    return sb.toString();
  }

  /** 单词是否全为大写字母（不含数字与下划线）。 */
  private static boolean isAllUpper(String word) {
    boolean hasLetter = false;
    for (char c : word.toCharArray()) {
      if (Character.isLetter(c)) {
        hasLetter = true;
        if (!Character.isUpperCase(c)) {
          return false;
        }
      }
    }
    return hasLetter;
  }

  /** snake_case → kebab-case（用于 URL 路径）。 */
  public static String toKebabCase(String name) {
    StringBuilder sb = new StringBuilder();
    for (char c : name.toCharArray()) {
      if (c == '_' || c == '-' || c == ' ') {
        sb.append('-');
      } else {
        sb.append(Character.toLowerCase(c));
      }
    }
    return sb.toString();
  }

  /** 首字母大写。 */
  public static String capitalize(String name) {
    if (name == null || name.isEmpty()) {
      return name;
    }
    return Character.toUpperCase(name.charAt(0)) + name.substring(1);
  }

  /**
   * 属性类型 → Java 类型。
   *
   * <p><b>集合属性</b>（{@code collection: list}）映射为 {@code List<元素类型>} ——
   * 把集合当标量存储会让「本体声明的集合」在生成物里退化成字符串，
   * 调用方传 List 会被截断成 {@code [a, b]}，契约与实现就此脱节。
   */
  public static String javaType(PropertyDef property) {
    if (property.collection()) {
      return "List<" + elementType(property) + ">";
    }
    return elementType(property);
  }

  /** 属性类型 → Java 元素类型（集合属性的元素类型与之相同）。 */
  public static String elementType(PropertyDef property) {
    return switch (property.type()) {
      case "string" -> "String";
      case "integer" -> "Integer";
      case "boolean" -> "Boolean";
      case "datetime" -> "LocalDateTime";
      case "decimal" -> "BigDecimal";
      default -> "String";
    };
  }

  /** 唯一约束名：{@code uk_<对象id>_<键1>_<键2>}。 */
  public static String uniqueConstraintName(ObjectTypeDef def) {
    return "uk_" + def.id() + "_" + String.join("_", def.identityKeys());
  }

  /**
   * 外键所在的表。
   *
   * <p>外键总在「多」的一侧 —— 本体的「多」永远是 source 端：
   * {@code many_to_one} 与 {@code one_to_one} 在 source 侧，{@code one_to_many} <b>也在 source 侧</b>
   * （source 多、target 一）。
   *
   * <p>{@code many_to_many} 本身没有外键表 —— 它的两端外键落在 {@code joinTable} 指向的中间表上，
   * 由 {@code EntityTemplate.renderJoinEntity} 单独处理；此处保留返回 source 的行为以免影响调用方。
   *
   * <p><b>注意</b>：本方法<b>不感知 inverse 配对</b> —— 对与 {@code one_to_many} 配对的
   * {@code many_to_one}，它返回的是本关系的 source 表，而真实外键在配对关系的 source 表。
   * <b>需要配对感知的判定（如建外键约束）必须走 {@link RelationPlan#foreignKeyTable}</b>，
   * 不要用本方法 —— 两套判定并存正是外键落错表、产出悬空约束的根源。
   */
  public static String linkForeignKeyTable(LinkTypeDef link) {
    return link.source();
  }

  /** 外键列名：{@code <link id 转 snake>_id}。 */
  public static String linkForeignKeyName(LinkTypeDef link) {
    return link.id().toLowerCase() + "_id";
  }

  // ------------------------------------------------------------------
  // 写文件
  // ------------------------------------------------------------------
  /**
   * 写出一个生成文件。
   *
   * <p>目标路径中若含 {@code extension} 段，直接跳过 —— 那是使用者手写的代码，生成器永不触碰。
   */
  public static void write(GeneratorContext ctx, String relativePath, String content, String source)
      throws IOException {
    Path target = ctx.generatedRoot().resolve(relativePath);
    if (isUserOwned(ctx, relativePath)) {
      return;
    }
    Files.createDirectories(target.getParent());
    // 先写溯源首行，再追加正文 —— 首行必须永远是文件的第一行。
    ProvenanceWriter.writeHeader(target, source, ctx.ontologyVersion(), ctx.contentHash());
    Files.writeString(target, content, StandardCharsets.UTF_8, StandardOpenOption.APPEND);
  }

  /**
   * 判断目标路径是否落在使用者手写的扩展点目录内。
   *
   * <p>只看<b>相对输出根目录</b>的路径段 —— 若按绝对路径判断，
   * 输出根目录本身恰好叫 {@code extension} 时（比如某个用户目录），
   * 全部生成物都会被误判成用户代码而静默跳过。
   */
  static boolean isUserOwned(GeneratorContext ctx, String relativePath) {
    Path relative = Path.of(relativePath.replace('\\', '/'));
    for (Path segment : relative) {
      if ("extension".equals(segment.toString())) {
        return true;
      }
    }
    return false;
  }

  /** 收集本生成器产出的文件相对路径（供清单生成器使用）。 */
  public List<String> listGenerated(GeneratorContext ctx) {
    List<String> result = new ArrayList<>();
    Path root = ctx.generatedRoot();
    if (!Files.isDirectory(root)) {
      return result;
    }
    try (var stream = Files.walk(root)) {
      stream
          .filter(Files::isRegularFile)
          .map(p -> ctx.generatedRoot().relativize(p).toString().replace('\\', '/'))
          .sorted()
          .forEach(result::add);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return result;
  }
}
