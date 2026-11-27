package com.example.border.ontology.generator.action;

import com.example.border.ontology.generator.GeneratorContext;
import com.example.border.ontology.generator.spring.SpringGenerator;
import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.CreateEffect;
import com.example.border.ontology.model.EffectDef;
import com.example.border.ontology.model.FunctionDef;
import com.example.border.ontology.model.FunctionParam;
import com.example.border.ontology.model.LinkEffect;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.UpdateEffect;
import com.example.border.ontology.model.ValueExpr;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 副作用应用器模板。
 *
 * <p>产出 {@code <Action>EffectsApplier} —— 在<b>事务内</b>执行本体声明的三类副作用：
 * {@code update} / {@code create} / {@code links}。
 *
 * <p><b>三条硬约束</b>（openspec「Action 副作用的事务性」）：
 *
 * <ol>
 *   <li><b>同事务</b> —— 三类副作用在同一个 {@code @Transactional} 方法内完成，
 *       任一失败即全部回滚。生成物因此把应用器做成<b>普通 bean</b>（不带事务注解），
 *       由事务段调用 —— 事务边界只在一处声明，回滚语义才唯一。
 *   <li><b>未声明的属性保持不变</b> —— {@code update} 只调用 {@code set} 中声明过的属性的
 *       setter，<b>不</b>用「先 new 一个空实体再整体覆盖」的做法。后者会把未声明的属性清空。
 *   <li><b>函数输出只作为值来源</b> —— {@code fn.} 来源的函数返回值只能作为
 *       {@code effects.set} 的值，不直接产生副作用。
 * </ol>
 *
 * <p><b>值表达式的求值</b>：生成代码直接复用契约层的 {@code ValueResolver} ——
 * 本体的值表达式被原样落成 {@code ValueExpr} 记录，由 {@code ValueResolver} 求值。
 * 这样「表达式语义」只有契约层一份实现，生成侧不再重写一遍（重写必然漂移）。
 */
public final class EffectsApplierTemplate {

  private EffectsApplierTemplate() {}

  /** 渲染副作用应用器源码（不含溯源首行）。 */
  public static String render(GeneratorContext ctx, ActionTypeDef action) {
    Ontology ontology = ctx.ontology();
    ObjectTypeDef targetType = ontology.objectTypes().get(action.target());
    String targetEntity = SpringGenerator.entityClassName(action.target());
    String targetRepository = targetEntity.replace("Entity", "Repository");

    UpdateEffect update = updateEffect(action);
    if (update != null
        && update.object() != null
        && !update.object().equals(action.target())) {
      throw new IllegalStateException(
          "动作 " + action.id() + " 的 effects.update.object 为 " + update.object()
              + "，与动作的目标对象 " + action.target() + " 不一致 —— "
              + "update 副作用只能作用于动作的目标对象上");
    }

    // 需要注入的 repository：目标对象 + 每个被创建的对象 + 每个被关联的对象。
    Set<String> repositories = new LinkedHashSet<>();
    repositories.add(targetRepository);
    for (CreateEffect create : creates(action)) {
      repositories.add(
          SpringGenerator.entityClassName(create.object()).replace("Entity", "Repository"));
    }
    for (LinkEffect link : linkEffects(action)) {
      LinkTypeDef linkType = ontology.linkTypes().get(link.link());
      if (linkType != null) {
        repositories.add(
            SpringGenerator.entityClassName(linkType.target()).replace("Entity", "Repository"));
      }
    }

    // 需要 import 的实体类：目标对象 + 每个被创建的对象 + 每条关系的两端。
    // 少了任何一个都会让生成物编译不过 —— 关系建立方法里的类型转换要用到两端。
    Set<String> entities = new LinkedHashSet<>();
    entities.add(targetEntity);
    for (CreateEffect create : creates(action)) {
      entities.add(SpringGenerator.entityClassName(create.object()));
    }
    for (LinkEffect link : linkEffects(action)) {
      LinkTypeDef linkType = ontology.linkTypes().get(link.link());
      if (linkType != null) {
        entities.add(SpringGenerator.entityClassName(linkType.source()));
        entities.add(SpringGenerator.entityClassName(linkType.target()));
      }
    }

    boolean needsEntityManager = needsEntityManager(action, ontology);

    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");

    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ActionContext");
    imports.add("com.example.border.ontology.action.ActionRequest");
    imports.add("com.example.border.ontology.action.NotFoundException");
    imports.add("com.example.border.ontology.action.ValidationException");
    imports.add("com.example.border.ontology.action.value.ValueResolver");
    imports.add("com.example.border.ontology.model.ValueExpr");
    imports.add("com.example.border.ontology.model.ValueSource");
    for (String entity : entities) {
      imports.add(SpringGenerator.BASE_PACKAGE + ".entity." + entity);
    }
    for (String repository : repositories) {
      imports.add(SpringGenerator.BASE_PACKAGE + ".repository." + repository);
    }
    imports.add(SpringGenerator.BASE_PACKAGE + ".support.UlidGenerator");
    if (needsEntityManager) {
      imports.add("jakarta.persistence.EntityManager");
    }
    imports.add("java.util.ArrayList");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.add("org.springframework.stereotype.Component");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");

    body.append("/**\n");
    body.append(" * ")
        .append(displayName(action))
        .append("（")
        .append(action.id())
        .append("）的副作用应用器。\n");
    body.append(" *\n");
    body.append(" * <p>在事务内执行本体声明的 {@code update} / {@code create} / {@code links} 三类副作用。\n");
    body.append(" * 三者必须同事务：任一失败即全部回滚 —— 因此本类<b>不带事务注解</b>，\n");
    body.append(" * 事务边界由事务段统一声明，回滚语义只有一处。\n");
    body.append(" *\n");
    body.append(" * <p>{@code update} 只调用声明过的属性的 setter，未声明的属性保持原值不变。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("@Component\n");
    body.append("public class ").append(applierClassName(action.id())).append(" {\n\n");

    body.append("  /** 动作 id。 */\n");
    body.append("  public static final String ACTION_ID = \"").append(action.id()).append("\";\n\n");
    body.append("  /** 目标对象类型。 */\n");
    body.append("  public static final String TARGET_TYPE = \"")
        .append(action.target())
        .append("\";\n\n");

    appendFields(body, repositories, needsEntityManager);
    appendConstructor(body, applierClassName(action.id()), repositories, needsEntityManager);
    appendApply(body, action, ontology, targetType, targetEntity, targetRepository);
    appendCreates(body, action, ontology);
    appendLinks(body, action, ontology, targetEntity);
    appendConvert(body);
    appendLoadTarget(body, action, ontology, targetType, targetEntity, targetRepository);
    appendLinkMethods(body, action, ontology);

    body.append("}\n");
    return body.toString();
  }

  // ------------------------------------------------------------------
  // 结构
  // ------------------------------------------------------------------

  private static void appendFields(
      StringBuilder body, Set<String> repositories, boolean needsEntityManager) {
    for (String repository : repositories) {
      body.append("  private final ").append(repository).append(" ")
          .append(lowerCamel(repository)).append(";\n");
    }
    if (needsEntityManager) {
      body.append("  private final EntityManager entityManager;\n");
    }
    body.append("  private final ValueResolver valueResolver;\n\n");
  }

  private static void appendConstructor(
      StringBuilder body,
      String className,
      Set<String> repositories,
      boolean needsEntityManager) {
    List<String> params = new ArrayList<>();
    for (String repository : repositories) {
      params.add(repository + " " + lowerCamel(repository));
    }
    if (needsEntityManager) {
      params.add("EntityManager entityManager");
    }
    body.append("  public ").append(className).append("(");
    body.append(String.join(", ", params)).append(") {\n");
    for (String repository : repositories) {
      body.append("    this.").append(lowerCamel(repository)).append(" = ")
          .append(lowerCamel(repository)).append(";\n");
    }
    if (needsEntityManager) {
      body.append("    this.entityManager = entityManager;\n");
    }
    body.append("    this.valueResolver = ValueResolver.of(ActionFunctionInvokers.of());\n");
    body.append("  }\n\n");
  }

  /**
   * 副作用入口。
   *
   * <p>顺序固定为 update → create → links；三者同事务，任一失败即全部回滚。
   *
   * <p>返回<b>副作用应用后的目标对象属性快照</b> —— 分支求值可能依赖副作用的结果，
   * 因此快照必须反映写入后的取值。
   */
  private static void appendApply(
      StringBuilder body,
      ActionTypeDef action,
      Ontology ontology,
      ObjectTypeDef targetType,
      String targetEntity,
      String targetRepository) {
    body.append("  /**\n");
    body.append("   * 在当前事务内应用全部副作用。\n");
    body.append("   *\n");
    body.append("   * <p>顺序固定为 update → create → links；三者同事务，任一失败即全部回滚。\n");
    body.append("   *\n");
    body.append("   * @param request 执行请求\n");
    body.append("   * @param context 执行上下文\n");
    body.append("   * @param target 目标对象的当前属性快照\n");
    body.append("   * @return 副作用应用后的目标对象属性快照（分支求值依赖它）\n");
    body.append("   */\n");
    body.append("  public Map<String, Object> apply(\n");
    body.append("      ActionRequest request, ActionContext context, Map<String, Object> target) {\n");
    if (ActionExecutorTemplate.isCreatingAction(action)) {
      // 创建型动作没有「当前目标对象」—— 产出对象此刻还不存在，
      // 加载目标必然抛 NOT_FOUND，创建动作永远走不到 create 那一段。
      body.append("    // 创建型动作不加载目标 —— 产出对象在本次执行前并不存在。\n");
      body.append("    ActionContext scope =\n");
      body.append("        new ActionContext(\n");
      body.append("            context.userId(), context.role(), context.now(), target, request.params());\n");
      body.append("    Map<String, Object> updated = new LinkedHashMap<>(target);\n");
      body.append("    applyCreates(request, scope);\n");
      body.append("    return updated;\n");
      body.append("  }\n\n");
      return;
    }
    body.append("    ").append(targetEntity).append(" entity = loadTarget(request);\n");
    body.append("    ActionContext scope =\n");
    body.append("        new ActionContext(\n");
    body.append("            context.userId(), context.role(), context.now(), target, request.params());\n");
    body.append("    Map<String, Object> updated = new LinkedHashMap<>(target);\n");
    appendUpdateBlocks(body, action, ontology, targetType);
    body.append("    applyCreates(request, scope);\n");
    body.append("    applyLinks(entity, request, scope);\n");
    body.append("    ").append(lowerCamel(targetRepository)).append(".save(entity);\n");
    body.append("    return updated;\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // update
  // ------------------------------------------------------------------

  /**
   * {@code effects.update.set} 的逐键写入。
   *
   * <p>每个键一段独立块，块内先求值、再按声明类型转换、最后调用 setter ——
   * 未在 {@code set} 中出现的属性<b>完全没有对应的 setter 调用</b>。
   */
  private static void appendUpdateBlocks(
      StringBuilder body, ActionTypeDef action, Ontology ontology, ObjectTypeDef targetType) {
    UpdateEffect update = updateEffect(action);
    if (update == null || update.set().isEmpty()) {
      body.append("    // 本动作未声明 update 副作用 —— 目标对象的属性全部保持不变。\n");
      return;
    }
    for (Map.Entry<String, ValueExpr> entry : update.set().entrySet()) {
      String property = entry.getKey();
      String setter = "set" + SpringGenerator.capitalize(SpringGenerator.toCamelCase(property));
      String javaType = qualifiedJavaType(ontology, targetType, property);
      body.append("    {\n");
      body.append("      Object raw = valueResolver.resolve(")
          .append(ActionLiterals.valueExpr(entry.getValue()))
          .append(", scope, request.params());\n");
      if (isCollection(ontology, targetType, property)) {
        // 集合属性 —— List<String>.class 不是合法 Java，转换要走专用的列表版本。
        body.append("      ").append(javaType).append(" value = convertList(raw, ")
            .append(qualifiedElementType(ontology, targetType, property))
            .append(".class);\n");
      } else {
        body.append("      ").append(javaType).append(" value = convert(raw, ").append(javaType)
            .append(".class);\n");
      }
      body.append("      entity.").append(setter).append("(value);\n");
      body.append("      updated.put(\"").append(property).append("\", value);\n");
      body.append("    }\n");
    }
  }

  // ------------------------------------------------------------------
  // create
  // ------------------------------------------------------------------

  private static void appendCreates(
      StringBuilder body, ActionTypeDef action, Ontology ontology) {
    List<CreateEffect> creates = creates(action);
    body.append("  /** 应用 {@code effects.create} —— 按 set 构造新实体并保存。 */\n");
    body.append("  private void applyCreates(ActionRequest request, ActionContext scope) {\n");
    if (creates.isEmpty()) {
      body.append("    // 本动作未声明 create 副作用。\n");
      body.append("  }\n\n");
      return;
    }
    for (CreateEffect create : creates) {
      ObjectTypeDef createdType = ontology.objectTypes().get(create.object());
      String entity = SpringGenerator.entityClassName(create.object());
      String repository = entity.replace("Entity", "Repository");
      body.append("    {\n");
      body.append("      ").append(entity).append(" created = new ").append(entity).append("();\n");
      body.append("      created.setId(UlidGenerator.newUlid());\n");
      for (Map.Entry<String, ValueExpr> entry : create.set().entrySet()) {
        String property = entry.getKey();
        String setter = "set" + SpringGenerator.capitalize(SpringGenerator.toCamelCase(property));
        String javaType = qualifiedJavaType(ontology, createdType, property);
        if (isCollection(ontology, createdType, property)) {
          body.append("      created.").append(setter).append("(convertList(valueResolver.resolve(")
              .append(ActionLiterals.valueExpr(entry.getValue()))
              .append(", scope, request.params()), ")
              .append(qualifiedElementType(ontology, createdType, property))
              .append(".class));\n");
        } else {
          body.append("      created.").append(setter).append("(convert(valueResolver.resolve(")
              .append(ActionLiterals.valueExpr(entry.getValue()))
              .append(", scope, request.params()), ").append(javaType).append(".class));\n");
        }
      }
      for (LinkEffect link : create.links()) {
        LinkTypeDef linkType = ontology.linkTypes().get(link.link());
        if (linkType == null) {
          continue;
        }
        body.append("      ").append(linkMethodName(linkType)).append("(created, request, scope, ")
            .append(ActionLiterals.valueExpr(link.target()))
            .append(");\n");
      }
      body.append("      ").append(lowerCamel(repository)).append(".save(created);\n");
      body.append("    }\n");
    }
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // links
  // ------------------------------------------------------------------

  private static void appendLinks(
      StringBuilder body,
      ActionTypeDef action,
      Ontology ontology,
      String targetEntity) {
    List<LinkEffect> links = action.hasEffects() ? action.effects().links() : List.of();
    body.append("  /** 应用 {@code effects.links} —— 按关系基数建立关联。 */\n");
    body.append("  private void applyLinks(\n");
    body.append("      ").append(targetEntity)
        .append(" entity, ActionRequest request, ActionContext scope) {\n");
    if (links.isEmpty()) {
      body.append("    // 本动作未声明 links 副作用。\n");
      body.append("  }\n\n");
      return;
    }
    for (LinkEffect link : links) {
      LinkTypeDef linkType = ontology.linkTypes().get(link.link());
      if (linkType == null) {
        continue;
      }
      body.append("    ").append(linkMethodName(linkType))
          .append("(entity, request, scope, ")
          .append(ActionLiterals.valueExpr(link.target()))
          .append(");\n");
    }
    body.append("  }\n\n");
  }

  /**
   * 每条关系一个方法。
   *
   * <p>关联的形态由基数决定：单关联设置关联对象，多对多写入中间表。
   */
  private static void appendLinkMethods(
      StringBuilder body, ActionTypeDef action, Ontology ontology) {
    for (LinkEffect link : linkEffects(action)) {
      LinkTypeDef linkType = ontology.linkTypes().get(link.link());
      if (linkType == null) {
        continue;
      }
      String sourceEntity = SpringGenerator.entityClassName(linkType.source());
      String targetEntityName = SpringGenerator.entityClassName(linkType.target());
      String repository = targetEntityName.replace("Entity", "Repository");
      String identityKey = identityKeyOf(ontology, linkType);
      String setter = "set" + SpringGenerator.capitalize(SpringGenerator.toCamelCase(linkType.id()));
      boolean manyToMany = "many_to_many".equals(linkType.cardinality());

      body.append("  /** 建立关系 ").append(link.link()).append("（")
          .append(linkType.cardinality()).append("）的关联。 */\n");
      body.append("  private void ").append(linkMethodName(linkType)).append("(\n");
      body.append("      ").append(sourceEntity).append(" entity,\n");
      body.append("      ActionRequest request,\n");
      body.append("      ActionContext scope,\n");
      body.append("      ValueExpr targetExpr) {\n");
      body.append("    Object rawTarget = valueResolver.resolve(targetExpr, scope, request.params());\n");
      body.append("    String linkedKey = String.valueOf(rawTarget);\n");
      body.append("    List<").append(targetEntityName).append("> linkedCandidates =\n");
      body.append("        ").append(lowerCamel(repository)).append(".findBy")
          .append(SpringGenerator.capitalize(SpringGenerator.toCamelCase(identityKey)))
          .append("(").append(identityKeyConversion(ontology, linkType, identityKey)).append(");\n");
      body.append("    if (linkedCandidates.isEmpty()) {\n");
      body.append("      throw new NotFoundException(\n");
      body.append("          \"关联对象不存在: \"\n");
      body.append("              + \"").append(linkType.target()).append("[\"\n");
      body.append("              + \"").append(identityKey).append("=\"\n");
      body.append("              + linkedKey\n");
      body.append("              + \"]\");\n");
      body.append("    }\n");
      body.append("    Object linked = linkedCandidates.get(0);\n");
      if (manyToMany) {
        String joinEntity = SpringGenerator.joinEntityClassName(linkType);
        String sourceField = lowerCamel(SpringGenerator.toCamelCase(baseName(linkType.source())));
        String targetField = lowerCamel(SpringGenerator.toCamelCase(baseName(linkType.target())));
        body.append("    ").append(joinEntity).append(" join = new ").append(joinEntity)
            .append("();\n");
        body.append("    join.setId(UlidGenerator.newUlid());\n");
        body.append("    join.set").append(SpringGenerator.capitalize(sourceField))
            .append("(entity);\n");
        body.append("    join.set").append(SpringGenerator.capitalize(targetField))
            .append("((").append(targetEntityName).append(") linked);\n");
        body.append("    entityManager.persist(join);\n");
      } else {
        body.append("    entity.").append(setter).append("((").append(targetEntityName)
            .append(") linked);\n");
      }
      body.append("  }\n\n");
    }
  }

  // ------------------------------------------------------------------
  // 值转换
  // ------------------------------------------------------------------

  private static void appendConvert(StringBuilder body) {
    body.append("  /**\n");
    body.append("   * 把求值结果转换为目标属性的声明类型。\n");
    body.append("   *\n");
    body.append("   * <p>转换只做<b>确定</b>的窄化（数值 → 数值、文本 → 文本），\n");
    body.append("   * 无法确定时抛 {@code ValidationException} —— 猜错类型比不转更危险。\n");
    body.append("   */\n");
    body.append("  @SuppressWarnings(\"unchecked\")\n");
    body.append("  private static <T> T convert(Object raw, Class<T> targetType) {\n");
    body.append("    if (raw == null) {\n");
    body.append("      return null;\n");
    body.append("    }\n");
    body.append("    if (targetType.isInstance(raw)) {\n");
    body.append("      return targetType.cast(raw);\n");
    body.append("    }\n");
    body.append("    if (targetType == Integer.class && raw instanceof Number number) {\n");
    body.append("      return targetType.cast(number.intValue());\n");
    body.append("    }\n");
    body.append("    if (targetType == Long.class && raw instanceof Number number) {\n");
    body.append("      return targetType.cast(number.longValue());\n");
    body.append("    }\n");
    body.append("    if (targetType == Double.class && raw instanceof Number number) {\n");
    body.append("      return targetType.cast(number.doubleValue());\n");
    body.append("    }\n");
    body.append("    if (targetType == java.math.BigDecimal.class && raw instanceof Number number) {\n");
    body.append("      return targetType.cast(java.math.BigDecimal.valueOf(number.doubleValue()));\n");
    body.append("    }\n");
    body.append("    if (targetType == Boolean.class && raw instanceof Boolean flag) {\n");
    body.append("      return targetType.cast(flag);\n");
    body.append("    }\n");
    body.append("    if (targetType == String.class) {\n");
    body.append("      return targetType.cast(String.valueOf(raw));\n");
    body.append("    }\n");
    body.append("    if (targetType == java.time.LocalDateTime.class) {\n");
    body.append("      if (raw instanceof java.time.Instant instant) {\n");
    body.append("        return targetType.cast(\n");
    body.append("            java.time.LocalDateTime.ofInstant(instant, java.time.ZoneOffset.UTC));\n");
    body.append("      }\n");
    body.append("      return targetType.cast(java.time.LocalDateTime.parse(String.valueOf(raw)));\n");
    body.append("    }\n");
    body.append("    throw new ValidationException(\n");
    body.append("        \"属性值类型无法转换为 \"\n");
    body.append("            + targetType.getSimpleName()\n");
    body.append("            + \"，实际为 \"\n");
    body.append("            + raw.getClass().getSimpleName());\n");
    body.append("  }\n\n");

    body.append("  /**\n");
    body.append("   * 把求值结果转换为集合属性。\n");
    body.append("   *\n");
    body.append("   * <p>单个值视作单元素集合 —— 调用方传 {@code \"EV-001\"} 与\n");
    body.append("   * {@code [\"EV-001\"]} 语义相同，不必为形态差异报错。\n");
    body.append("   */\n");
    body.append("  private static <T> List<T> convertList(Object raw, Class<T> elementType) {\n");
    body.append("    if (raw == null) {\n");
    body.append("      return new ArrayList<>();\n");
    body.append("    }\n");
    body.append("    List<T> result = new ArrayList<>();\n");
    body.append("    if (raw instanceof java.util.Collection<?> collection) {\n");
    body.append("      for (Object item : collection) {\n");
    body.append("        result.add(convert(item, elementType));\n");
    body.append("      }\n");
    body.append("      return result;\n");
    body.append("    }\n");
    body.append("    result.add(convert(raw, elementType));\n");
    body.append("    return result;\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 目标加载
  // ------------------------------------------------------------------

  private static void appendLoadTarget(
      StringBuilder body,
      ActionTypeDef action,
      Ontology ontology,
      ObjectTypeDef targetType,
      String targetEntity,
      String targetRepository) {
    String targetKey = targetKeyOf(action, targetType);
    body.append("  /** 加载目标实体（按目标定位键）。 */\n");
    body.append("  private ").append(targetEntity).append(" loadTarget(ActionRequest request) {\n");
    body.append("    Object keyValue = request.params().get(\"").append(targetKey).append("\");\n");
    body.append("    List<").append(targetEntity).append("> candidates =\n");
    body.append("        ").append(lowerCamel(targetRepository)).append(".findBy")
        .append(SpringGenerator.capitalize(SpringGenerator.toCamelCase(targetKey)))
        .append("(").append(keyConversion(targetType, targetKey)).append(");\n");
    body.append("    if (candidates.isEmpty()) {\n");
    body.append("      throw new NotFoundException(\n");
    body.append("          \"目标对象不存在: \" + TARGET_TYPE + \"[\" + keyValue + \"]\");\n");
    body.append("    }\n");
    body.append("    return candidates.get(0);\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 函数实参适配层
  // ------------------------------------------------------------------

  /**
   * 渲染函数实参的适配层。
   *
   * <p><b>为什么需要这一层</b>：契约层的 {@code FunctionInvoker} 收的是
   * 「参数名 → 已求值的 {@code Object}」映射，而两个既有函数实现
   * （{@code HitControlRuleFunction} / {@code ComputeTaskSlaFunction}）
   * 收的是<b>具体类型</b>（{@code Request} / {@code Map + int}）。
   * 契约层<b>刻意不做隐式转换</b> —— 猜错类型比不转更危险；
   * 因此这一层适配由生成侧负责，且<b>只做确定性的窄化</b>。
   *
   * <p>其中 {@code windowMinutes} 的 {@code Object → int} 转换是必需的：
   * 本体的 {@code {const: 120}} 会被加载成 {@code Integer}，
   * 而函数签名要的是 {@code int}。
   *
   * @param ontology 本体快照；函数声明从这里取
   * @return 适配层源码（不含溯源首行）
   */
  public static String renderFunctionInvokers(Ontology ontology) {
    StringBuilder body = new StringBuilder();
    body.append("package ").append(SpringGenerator.BASE_PACKAGE).append(".action;\n\n");
    List<String> imports = new ArrayList<>();
    imports.add("com.example.border.ontology.action.ValidationException");
    imports.add("com.example.border.ontology.action.value.FunctionInvoker");
    imports.add("java.util.LinkedHashMap");
    imports.add("java.util.List");
    imports.add("java.util.Map");
    imports.stream().distinct().sorted().forEach(i -> body.append("import ").append(i).append(";\n"));
    body.append("\n");
    body.append("/**\n");
    body.append(" * 函数实参的适配层。\n");
    body.append(" *\n");
    body.append(" * <p>契约层的 {@code FunctionInvoker} 收「参数名 → 已求值的 {@code Object}」，\n");
    body.append(" * 而函数实现收<b>具体类型</b>。这一层负责两者之间的<b>确定性窄化</b>：\n");
    body.append(" * 只在类型明确可判时转换，判不出来就报错 —— 猜错类型比不转更危险。\n");
    body.append(" *\n");
    body.append(" * <p><b>函数表与全部适配方法构成一个整体</b>：表格是唯一的静态状态，\n");
    body.append(" * 适配方法与窄化辅助方法都随它一起生成 —— 本体的函数声明变了，\n");
    body.append(" * 这三者必须同时变，因此把它们放在同一个类里、彼此靠近。\n");
    body.append(" *\n");
    body.append(" * <p>由本体投影生成，请勿手工修改 —— 改动会在下一次生成时被覆盖。\n");
    body.append(" */\n");
    body.append("final class ActionFunctionInvokers {\n\n");
    body.append("  private ActionFunctionInvokers() {}\n\n");

    List<FunctionDef> functions = new ArrayList<>(ontology.functions().values());

    body.append("  /** 本体的函数表（函数名 → 实参适配器）。 */\n");
    body.append("  private static final Map<String, FunctionInvoker> FUNCTIONS = buildFunctions();\n\n");

    body.append("  /** 取本体的函数表。 */\n");
    body.append("  static Map<String, FunctionInvoker> of() {\n");
    body.append("    return FUNCTIONS;\n");
    body.append("  }\n\n");

    body.append("  /** 构造本体的函数表。 */\n");
    body.append("  static Map<String, FunctionInvoker> buildFunctions() {\n");
    if (functions.isEmpty()) {
      body.append("    return Map.of();\n");
    } else {
      body.append("    Map<String, FunctionInvoker> table = new LinkedHashMap<>();\n");
      for (FunctionDef function : functions) {
        body.append("    table.put(\"").append(function.id()).append("\", params -> ")
            .append(invokerMethod(function)).append("(params));\n");
      }
      body.append("    return table;\n");
    }
    body.append("  }\n\n");

    for (FunctionDef function : functions) {
      appendInvoker(body, ontology, function);
    }
    appendNarrowingHelpers(body);
    body.append("}\n");
    return body.toString();
  }

  /** 单个函数的适配实现的方法名。 */
  private static String invokerMethod(FunctionDef function) {
    return "invoke" + SpringGenerator.capitalize(SpringGenerator.toCamelCase(function.id()));
  }

  /**
   * 单个函数的适配实现。
   *
   * <p>入参按声明的 {@code inputs} 逐个取值并<b>窄化</b>；
   * 有默认值的入参在缺省时取默认值；类型判不出来时直接报错。
   *
   * <p><b>成员一律用包级可见</b>（不加 {@code private}）：本类本身就是包级私有的，
   * 包级可见的成员既能被子包访问，也让窄化辅助方法与适配方法在生成物里彼此可见 ——
   * 窄化规则若藏在别处，就会在两个函数之间漂移。
   */
  private static void appendInvoker(
      StringBuilder body, Ontology ontology, FunctionDef function) {
    String method = invokerMethod(function);
    String ref = function.ref() == null ? "" : function.ref();
    body.append("  /** ").append(function.id()).append(" 的实参适配。 */\n");
    body.append("  static Object ").append(method).append("(Map<String, Object> params) {\n");
    body.append("    Map<String, Object> effective = params == null ? Map.of() : params;\n");
    // 原始入参一律用 raw 前缀 —— 窄化后的局部变量（如 int windowMinutes）不能与它同名。
    for (FunctionParam input : function.inputs()) {
      body.append("    Object ").append(rawName(input.name())).append(" = effective.get(\"")
          .append(input.name()).append("\");\n");
    }
    if (ref.endsWith("ComputeTaskSlaFunction")) {
      String stateInput = stateInputOf(function, "task");
      body.append("    Map<String, Object> taskState = stateOf(").append(rawName(stateInput))
          .append(");\n");
      body.append("    int windowMinutes = intOf(").append(rawName("windowMinutes"))
          .append(", ").append(intLiteral(defaultOf(function, "windowMinutes"))).append(");\n");
      body.append("    return new com.example.border.ontology.fn.ComputeTaskSlaFunction()\n");
      body.append("        .evaluate(taskState, windowMinutes);\n");
    } else if (ref.endsWith("HitControlRuleFunction")) {
      String vesselInput = stateInputOf(function, "vessel");
      String orderInput = secondStateInputOf(function, "controlOrder");
      body.append("    com.example.border.ontology.model.ObjectTypeDef vesselType =\n");
      body.append("        objectTypeOf(").append(rawName(vesselInput)).append(", \"")
          .append(objectTypeOfInput(function, vesselInput)).append("\");\n");
      body.append("    com.example.border.ontology.model.ObjectTypeDef controlOrderType =\n");
      body.append("        objectTypeOf(").append(rawName(orderInput)).append(", \"")
          .append(objectTypeOfInput(function, orderInput)).append("\");\n");
      body.append("    Map<String, Object> vesselState = stateOf(").append(rawName(vesselInput))
          .append(");\n");
      body.append("    Map<String, Object> controlOrderState = stateOf(")
          .append(rawName(orderInput)).append(");\n");
      body.append("    int windowMinutes = intOf(").append(rawName("windowMinutes"))
          .append(", ").append(intLiteral(defaultOf(function, "windowMinutes"))).append(");\n");
      body.append("    // 轨迹采样点与规则表达式：本体尚未提供这两类来源（轨迹是外部时序数据，\n");
      body.append("    // 规则表达式按设计要等 RAG 阶段提供），因此固定为空 / null。\n");
      body.append("    // <b>后果：本函数在阶段 1 恒返回 INDETERMINATE（输入不足以判定），</b>\n");
      body.append("    // 它<b>不等于未命中</b> —— 调用方须据此转人工或挂起，不得静默降级。\n");
      body.append("    List<com.example.border.ontology.fn.HitControlRuleFunction.TrackSample> tracks =\n");
      body.append("        List.of();\n");
      body.append("    java.time.Instant now = java.time.Instant.now();\n");
      body.append("    // 规则表达式按设计待 RAG 阶段提供，此处固定为 null —— 见上方说明。\n");
      body.append("    com.example.border.ontology.fn.HitControlRuleFunction.RuleExpression ruleExpression =\n");
      body.append("        null;\n");
      body.append("    return new com.example.border.ontology.fn.HitControlRuleFunction()\n");
      body.append("        .evaluate(\n");
      body.append("            new com.example.border.ontology.fn.HitControlRuleFunction.Request(\n");
      body.append("                vesselType,\n");
      body.append("                controlOrderType,\n");
      body.append("                vesselState,\n");
      body.append("                controlOrderState,\n");
      body.append("                tracks,\n");
      body.append("                windowMinutes,\n");
      body.append("                now,\n");
      body.append("                ruleExpression));\n");
    } else {
      body.append("    throw new ValidationException(\n");
      body.append("        \"函数 ").append(function.id())
          .append(" 的实现类尚无生成侧的实参适配器，无法确定其入参类型\");\n");
    }
    body.append("  }\n\n");
  }

  /**
   * 窄化辅助方法。
   *
   * <p>三者是<b>确定</b>的窄化，只在类型明确可判时转换：
   *
   * <ul>
   *   <li>{@code Object → int}：数值取 {@code intValue()}，文本解析十进制，其余取默认值；
   *   <li>{@code Object → 状态 Map}：是 Map 就用，不是就取空 Map；
   *   <li>{@code Object → 对象类型定义}：是对象类型定义就用，否则按本体声明的类型 id 造一个空定义。
   * </ul>
   */
  private static void appendNarrowingHelpers(StringBuilder body) {
    body.append("  /** Object → int 的窄化；值为空时取默认值。 */\n");
    body.append("  static int intOf(Object raw, int fallback) {\n");
    body.append("    if (raw instanceof Number number) {\n");
    body.append("      return number.intValue();\n");
    body.append("    }\n");
    body.append("    if (raw instanceof String text && !text.isBlank()) {\n");
    body.append("      return Integer.parseInt(text.trim());\n");
    body.append("    }\n");
    body.append("    return fallback;\n");
    body.append("  }\n\n");
    body.append("  /** Object → 状态 Map 的窄化。 */\n");
    body.append("  @SuppressWarnings(\"unchecked\")\n");
    body.append("  static Map<String, Object> stateOf(Object raw) {\n");
    body.append("    if (raw instanceof Map<?, ?> map) {\n");
    body.append("      return (Map<String, Object>) map;\n");
    body.append("    }\n");
    body.append("    return Map.of();\n");
    body.append("  }\n\n");
    body.append("  /** Object → 对象类型定义的窄化。 */\n");
    body.append("  static com.example.border.ontology.model.ObjectTypeDef objectTypeOf(\n");
    body.append("      Object raw, String typeId) {\n");
    body.append("    if (raw instanceof com.example.border.ontology.model.ObjectTypeDef type) {\n");
    body.append("      return type;\n");
    body.append("    }\n");
    body.append("    return new com.example.border.ontology.model.ObjectTypeDef(\n");
    body.append("        typeId, typeId, null, null, List.of(), List.of(), null, Map.of(), false, null, null);\n");
    body.append("  }\n\n");
  }

  // ------------------------------------------------------------------
  // 辅助
  // ------------------------------------------------------------------

  /** 副作用应用器类名。 */
  public static String applierClassName(String actionId) {
    return SpringGenerator.capitalize(SpringGenerator.toCamelCase(actionId)) + "EffectsApplier";
  }

  /** 关系建立方法名。 */
  private static String linkMethodName(LinkTypeDef linkType) {
    return "applyLink" + SpringGenerator.capitalize(SpringGenerator.toCamelCase(linkType.id()));
  }

  /** 对象类型 id 去 {@code otp_} 前缀后的名字（与 Spring 层的实体命名保持一致）。 */
  static String baseName(String objectTypeId) {
    String id = objectTypeId;
    if (id.startsWith("otp_")) {
      id = id.substring("otp_".length());
    }
    return id;
  }

  private static UpdateEffect updateEffect(ActionTypeDef action) {
    if (!action.hasEffects()) {
      return null;
    }
    return action.effects().update();
  }

  private static List<CreateEffect> creates(ActionTypeDef action) {
    if (!action.hasEffects()) {
      return List.of();
    }
    return action.effects().create();
  }

  private static List<LinkEffect> linkEffects(ActionTypeDef action) {
    if (!action.hasEffects()) {
      return List.of();
    }
    EffectDef effects = action.effects();
    List<LinkEffect> result = new ArrayList<>(effects.links());
    for (CreateEffect create : effects.create()) {
      result.addAll(create.links());
    }
    return result;
  }

  private static boolean needsEntityManager(ActionTypeDef action, Ontology ontology) {
    for (LinkEffect link : linkEffects(action)) {
      LinkTypeDef linkType = ontology.linkTypes().get(link.link());
      if (linkType != null && "many_to_many".equals(linkType.cardinality())) {
        return true;
      }
    }
    return false;
  }

  /** 目标定位键。 */
  private static String targetKeyOf(ActionTypeDef action, ObjectTypeDef target) {
    if (action.targetKey() != null && !action.targetKey().isBlank()) {
      return action.targetKey();
    }
    if (target != null && !target.identityKeys().isEmpty()) {
      return target.identityKeys().get(0);
    }
    return "id";
  }

  /** 关系目标端的身份键。 */
  private static String identityKeyOf(Ontology ontology, LinkTypeDef link) {
    ObjectTypeDef target = ontology.objectTypes().get(link.target());
    if (target != null && !target.identityKeys().isEmpty()) {
      return target.identityKeys().get(0);
    }
    return "id";
  }

  /** 身份键取值的转换表达式。 */
  private static String identityKeyConversion(
      Ontology ontology, LinkTypeDef link, String identityKey) {
    ObjectTypeDef target = ontology.objectTypes().get(link.target());
    String type = "string";
    if (target != null) {
      for (PropertyDef property : target.properties()) {
        if (property.name().equals(identityKey)) {
          type = property.type();
          break;
        }
      }
    }
    return switch (type) {
      case "integer" -> "Integer.valueOf(linkedKey)";
      case "boolean" -> "Boolean.valueOf(linkedKey)";
      case "datetime" -> "java.time.LocalDateTime.parse(linkedKey)";
      case "decimal" -> "new java.math.BigDecimal(linkedKey)";
      default -> "linkedKey";
    };
  }

  /** 属性 → Java 类型（全限定名，避免生成物缺 import）。 */
  private static String qualifiedJavaType(
      Ontology ontology, ObjectTypeDef type, String property) {
    PropertyDef def = findProperty(ontology, type, property);
    if (def == null) {
      return "String";
    }
    if (def.collection()) {
      return "List<" + qualified(SpringGenerator.elementType(def)) + ">";
    }
    return qualified(SpringGenerator.javaType(def));
  }

  /** 集合属性的元素类型（全限定名）。 */
  private static String qualifiedElementType(
      Ontology ontology, ObjectTypeDef type, String property) {
    PropertyDef def = findProperty(ontology, type, property);
    if (def == null) {
      return "String";
    }
    return qualified(SpringGenerator.elementType(def));
  }

  /** 该属性是否为集合属性。 */
  private static boolean isCollection(Ontology ontology, ObjectTypeDef type, String property) {
    PropertyDef def = findProperty(ontology, type, property);
    return def != null && def.collection();
  }

  /** 查找属性声明（先对象自身属性，再共享属性）。 */
  private static PropertyDef findProperty(
      Ontology ontology, ObjectTypeDef type, String property) {
    if (type != null) {
      for (PropertyDef def : type.properties()) {
        if (def.name().equals(property)) {
          return def;
        }
      }
    }
    for (PropertyDef def : ontology.sharedProperties().values()) {
      if (def.name().equals(property)) {
        return def;
      }
    }
    return null;
  }

  /** Java 类型名 → 全限定名。 */
  private static String qualified(String simpleName) {
    return switch (simpleName) {
      case "LocalDateTime" -> "java.time.LocalDateTime";
      case "BigDecimal" -> "java.math.BigDecimal";
      default -> simpleName;
    };
  }

  /** 定位键的取值转换表达式（按身份键声明的类型）。 */
  private static String keyConversion(ObjectTypeDef target, String targetKey) {
    String type = "string";
    if (target != null) {
      for (PropertyDef property : target.properties()) {
        if (property.name().equals(targetKey)) {
          type = property.type();
          break;
        }
      }
    }
    return switch (type) {
      case "integer" -> "Integer.valueOf(String.valueOf(keyValue))";
      case "boolean" -> "Boolean.valueOf(String.valueOf(keyValue))";
      case "datetime" -> "java.time.LocalDateTime.parse(String.valueOf(keyValue))";
      case "decimal" -> "new java.math.BigDecimal(String.valueOf(keyValue))";
      default -> "String.valueOf(keyValue)";
    };
  }

  /** 首字母小写的驼峰（字段名）。 */
  static String lowerCamel(String name) {
    if (name == null || name.isEmpty()) {
      return name;
    }
    return Character.toLowerCase(name.charAt(0)) + name.substring(1);
  }

  /** 入参名 → 安全的 Java 标识符。 */
  private static String safeName(String name) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < name.length(); i++) {
      char c = name.charAt(i);
      boolean ok = i == 0 ? Character.isJavaIdentifierStart(c) : Character.isJavaIdentifierPart(c);
      sb.append(ok ? c : '_');
    }
    return sb.toString();
  }

  /**
   * 原始入参的局部变量名。
   *
   * <p>统一加 {@code raw} 前缀 —— 窄化后的局部变量（如 {@code int windowMinutes}）
   * 与原始的 {@code Object} 入参同名会编译不过；前缀是最省事也最不易撞的隔离办法。
   */
  private static String rawName(String name) {
    return "raw" + SpringGenerator.capitalize(safeName(name));
  }

  /** 某个入参的默认值（无默认值时取 {@code null}）。 */
  private static Object defaultOf(FunctionDef function, String inputName) {
    for (FunctionParam input : function.inputs()) {
      if (input.name().equals(inputName)) {
        return input.defaultValue();
      }
    }
    return null;
  }

  /** 默认值的整数字面量文本。 */
  private static String intLiteral(Object value) {
    if (value instanceof Number number) {
      return String.valueOf(number.intValue());
    }
    return "0";
  }

  /** 某个入参声明的对象类型 id（无则为空串）。 */
  private static String objectTypeOfInput(FunctionDef function, String inputName) {
    for (FunctionParam input : function.inputs()) {
      if (input.name().equals(inputName)) {
        return input.type() == null ? "" : input.type();
      }
    }
    return "";
  }

  /**
   * 状态型入参的名字。
   *
   * <p>函数实现收的是「对象的状态 Map」而不是「对象类型定义」——
   * 但契约层传过来的是「已求值的 {@code Object}」，可能是状态 Map，
   * 也可能是对象类型定义（当入参本身就是对象类型时）。
   * 因此这里取<b>第一个非数值型入参</b>的名字作为状态来源。
   *
   * <p>若声明里找不到状态型入参（例如函数只有数值入参），回落到第一个入参；
   * 再没有就用名字兜底 —— 生成物宁可拿到空状态，也不该编译不过。
   */
  private static String stateInputOf(FunctionDef function, String preferred) {
    for (FunctionParam input : function.inputs()) {
      if (input.name().equals(preferred)) {
        return input.name();
      }
    }
    for (FunctionParam input : function.inputs()) {
      if (!"integer".equals(input.type()) && !"boolean".equals(input.type())) {
        return input.name();
      }
    }
    return function.inputs().isEmpty() ? preferred : function.inputs().get(0).name();
  }

  /** 第二个状态型入参的名字（{@link HitControlRuleFunction} 需要对象与指令两份状态）。 */
  private static String secondStateInputOf(FunctionDef function, String preferred) {
    for (FunctionParam input : function.inputs()) {
      if (input.name().equals(preferred)) {
        return input.name();
      }
    }
    String first = stateInputOf(function, preferred);
    for (FunctionParam input : function.inputs()) {
      if (!input.name().equals(first)) {
        return input.name();
      }
    }
    return first;
  }

  private static String displayName(ActionTypeDef action) {
    return action.name() == null ? action.id() : action.name();
  }
}
