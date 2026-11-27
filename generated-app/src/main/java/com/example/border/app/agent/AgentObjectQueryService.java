package com.example.border.app.agent;

import com.example.border.app.runtime.RuntimeActionEngineFactory;
import com.example.border.ontology.action.ValidationException;
import com.example.border.ontology.runtime.ReflectiveObjectAccessor;
import com.example.border.ontology.semantic.SemanticCatalog;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 通用对象查询服务 —— 智能体「按业务条件查数据」的能力。
 *
 * <h2>它解决什么</h2>
 *
 * <p>生成了 7 个专用 CRUD 接口（{@code /api/v1/control-orders} 等），
 * 智能体要查数据就得<b>先知道有哪个端点、端点的筛选参数叫什么</b> ——
 * 而那套映射不存在于本体里，是代码生成时的副产物。
 *
 * <p>本服务提供一条<b>由本体驱动</b>的通用查询路径：
 * 智能体说「查 {@code otp_control_order}，{@code status} 等于 ACTIVE」，
 * 平台按本体的属性声明去查。
 *
 * <h2>为什么按「属性筛选」而不是「图查询语言」</h2>
 *
 * <p>Palantir 的 Ontology 有完整的图查询语言，但那是给专业分析师用的。
 * 智能体的查询需求绝大多数是「按几个业务字段过滤 + 沿关系展开一层」，
 * 属性筛选 + 关系遍历足够覆盖，且<b>不需要智能体学会一套查询 DSL</b> ——
 * 会 DSL 的代价（提示词、上下文、错误处理）远高于收益。
 *
 * <h2>分页为什么强制</h2>
 *
 * <p>无界列表在数据量涨上去时是 OOM 的直接来源。
 * 本服务强制上限，且<b>默认上限很小</b> —— 智能体做的是「找线索」，
 * 不是「导出全表」。真要全量，走分页。
 */
@Service
public class AgentObjectQueryService {

  /** 单次查询返回的最大条数 —— 防止一次把全表拉进内存。 */
  public static final int MAX_LIMIT = 200;

  /** 默认返回条数 —— 智能体做的是「找线索」，不是「导出全表」。 */
  public static final int DEFAULT_LIMIT = 50;

  private final RuntimeActionEngineFactory factory;
  private final EntityManager entityManager;

  public AgentObjectQueryService(RuntimeActionEngineFactory factory, EntityManager entityManager) {
    this.factory = factory;
    this.entityManager = entityManager;
  }

  /**
   * 按属性筛选查询对象实例。
   *
   * @param objectTypeId 对象类型 id
   * @param filters 筛选条件 —— 属性名 → 期望值（属性名用本体的 snake_case 名）
   * @param limit 返回条数上限；传 {@code null} 用默认值，传非正数用最大值
   * @return 对象视图列表
   */
  @Transactional(readOnly = true)
  public List<ObjectView> query(String objectTypeId, Map<String, Object> filters, Integer limit) {
    ReflectiveObjectAccessor.ObjectTypeBinding binding = requireBinding(objectTypeId);
    Class<?> entityClass = binding.entityClass();

    CriteriaBuilder builder = entityManager.getCriteriaBuilder();
    CriteriaQuery<Object> criteria = builder.createQuery(Object.class);
    Root<?> root = criteria.from(entityClass);

    List<jakarta.persistence.criteria.Predicate> predicates = new ArrayList<>();
    for (Map.Entry<String, Object> entry : filters.entrySet()) {
      predicates.add(buildPredicate(builder, root, binding, entry.getKey(), entry.getValue()));
    }
    criteria.select(root).where(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));

    List<?> rows = entityManager.createQuery(criteria).setMaxResults(effectiveLimit(limit)).getResultList();
    List<ObjectView> views = new ArrayList<>(rows.size());
    for (Object row : rows) {
      views.add(toView(objectTypeId, binding, row));
    }
    return views;
  }

  /**
   * 沿一条关系遍历 —— 从一个对象走到它关联的对象。
   *
   * <p><b>这是「实体之间有什么关系」在运行时的落地</b>。
   * 关系在数据上是源实体上的一个关联字段，遍历就是读这个字段。
   *
   * @param objectTypeId 源对象类型 id
   * @param id 源对象主键
   * @param linkTypeId 关系类型 id
   * @return 目标对象视图列表；源对象该侧没有关联时返回空列表
   */
  @Transactional(readOnly = true)
  public List<ObjectView> traverse(String objectTypeId, String id, String linkTypeId) {
    ReflectiveObjectAccessor accessor = factory.objects();
    ReflectiveObjectAccessor.LinkBinding linkBinding = accessor.linkBindingOf(linkTypeId);
    if (linkBinding == null) {
      throw new ValidationException(
          "关系类型未绑定: " + linkTypeId + "（已绑定: " + accessor.boundLinkTypes() + "）",
          linkTypeId);
    }

    // 先按主键加载源对象。
    ReflectiveObjectAccessor.ObjectTypeBinding sourceBinding = requireBinding(objectTypeId);
    Object source = findById(sourceBinding, objectTypeId, id);
    if (source == null) {
      return List.of();
    }

    List<Object> targets = accessor.traverseLink(source, linkTypeId);

    // 目标对象类型由关系的绑定决定 —— 不由调用方指定，
    // 否则调用方能沿着 A→B 的关系要出 C 类型的数据。
    ReflectiveObjectAccessor.ObjectTypeBinding targetBinding =
        requireBinding(linkBinding.targetObjectType());

    List<ObjectView> views = new ArrayList<>(targets.size());
    for (Object target : targets) {
      views.add(toView(linkBinding.targetObjectType(), targetBinding, target));
    }
    return views;
  }

  /**
   * 按主键读取单个对象。
   *
   * @param objectTypeId 对象类型 id
   * @param id 主键
   * @return 对象视图；不存在时返回 {@code null}
   */
  @Transactional(readOnly = true)
  public ObjectView get(String objectTypeId, String id) {
    ReflectiveObjectAccessor.ObjectTypeBinding binding = requireBinding(objectTypeId);
    Object entity = findById(binding, objectTypeId, id);
    if (entity == null) {
      return null;
    }
    return toView(objectTypeId, binding, entity);
  }

  /**
   * 按主键读取实体。
   *
   * <p><b>为什么要反射</b>：仓储是生成物（每个对象类型一个接口），
   * 但查询服务是手写的通用件 —— 泛型接口在生成期不存在。
   *
   * <p><b>为什么参数类型是 {@code Object} 而不是 {@code String}</b>：
   * {@code JpaRepository.findById(ID id)} 的 {@code ID} 是类型变量，
   * 擦除后签名是 {@code findById(Object)} ——
   * 按 {@code String} 去取方法会抛 {@code NoSuchMethodException}。
   *
   * <p><b>为什么要拆 {@code Optional}</b>：{@code findById} 返回
   * {@code Optional<Entity>}，直接拿到的会是 {@code Optional} 本身。
   * 把 {@code Optional} 当实体往下传，后面读关联字段时就会报
   * 「源对象没有关联字段 xxx（Optional）」——
   * 那个错误信息完全指不到真正的原因，所以这里显式拆包。
   *
   * @param binding 对象类型的绑定
   * @param objectTypeId 对象类型 id（仅用于错误消息）
   * @param id 主键
   * @return 实体；不存在时返回 {@code null}
   */
  private Object findById(
      ReflectiveObjectAccessor.ObjectTypeBinding binding, String objectTypeId, String id) {
    try {
      Class<?> repositoryInterface = binding.repository().getClass().getInterfaces()[0];
      java.lang.reflect.Method findById = repositoryInterface.getMethod("findById", Object.class);
      Object result = findById.invoke(binding.repository(), id);
      if (result instanceof java.util.Optional<?> optional) {
        return optional.orElse(null);
      }
      return result;
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "按主键读取失败: " + objectTypeId + "[" + id + "] → " + e.getMessage(), id);
    }
  }

  // ------------------------------------------------------------------
  // 内部
  // ------------------------------------------------------------------

  /**
   * 构造一个筛选谓词。
   *
   * <p><b>属性名用本体的 snake_case</b>（{@code order_code}），
   * 实体上的字段是 camelCase —— 转换口径与反射访问器一致。
   *
   * <p><b>未知属性直接报错</b>，不静默忽略：静默忽略会让智能体以为
   * 「筛过了，没有结果」，实际是「条件写错了，全部返回」。
   */
  private jakarta.persistence.criteria.Predicate buildPredicate(
      CriteriaBuilder builder,
      Root<?> root,
      ReflectiveObjectAccessor.ObjectTypeBinding binding,
      String property,
      Object value) {
    String attribute = ReflectiveObjectAccessor.toCamelCase(property);
    if (!hasAttribute(binding, property)) {
      throw new ValidationException(
          "对象类型 "
              + binding.entityClass().getSimpleName()
              + " 没有属性 "
              + property
              + "，可用属性见语义目录",
          property);
    }
    Path<Object> path = root.get(attribute);
    return builder.equal(path, coerce(binding, property, value));
  }

  /** 该对象类型是否声明了此属性。 */
  private boolean hasAttribute(ReflectiveObjectAccessor.ObjectTypeBinding binding, String property) {
    for (com.example.border.ontology.model.PropertyDef definition : binding.allProperties()) {
      if (definition.name().equals(property)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 把筛选值转成实体属性的类型。
   *
   * <p>筛选值来自 HTTP 查询参数或 JSON —— 一切都是字符串。
   * 而实体字段有各自的类型（Integer、Boolean、LocalDateTime）。
   * 不转就是「永远查不到」，且没有任何报错。
   */
  private Object coerce(
      ReflectiveObjectAccessor.ObjectTypeBinding binding, String property, Object value) {
    if (value == null) {
      return null;
    }
    Class<?> javaType = javaTypeOf(binding, property);
    if (javaType == null || javaType == Object.class || javaType.isInstance(value)) {
      return value;
    }
    String text = String.valueOf(value);
    if (javaType == String.class) {
      return text;
    }
    if (javaType == Integer.class) {
      return Integer.valueOf(text);
    }
    if (javaType == Long.class) {
      return Long.valueOf(text);
    }
    if (javaType == Boolean.class) {
      return Boolean.valueOf(text);
    }
    if (javaType == LocalDateTime.class) {
      return LocalDateTime.parse(text);
    }
    if (javaType == java.math.BigDecimal.class) {
      return new java.math.BigDecimal(text);
    }
    return value;
  }

  /** 本体声明的类型 → Java 类型 —— 与反射访问器同口径。 */
  private Class<?> javaTypeOf(
      ReflectiveObjectAccessor.ObjectTypeBinding binding, String property) {
    for (com.example.border.ontology.model.PropertyDef definition : binding.allProperties()) {
      if (definition.name().equals(property)) {
        return switch (definition.type()) {
          case "string" -> String.class;
          case "integer" -> Integer.class;
          case "boolean" -> Boolean.class;
          case "datetime" -> LocalDateTime.class;
          case "decimal" -> java.math.BigDecimal.class;
          default -> Object.class;
        };
      }
    }
    return null;
  }

  /** 实体 → 对象视图。 */
  private ObjectView toView(
      String objectTypeId,
      ReflectiveObjectAccessor.ObjectTypeBinding binding,
      Object entity) {
    Map<String, Object> properties = new LinkedHashMap<>(binding.allProperties().size() + 1);
    for (com.example.border.ontology.model.PropertyDef definition : binding.allProperties()) {
      properties.put(definition.name(), readProperty(entity, definition.name()));
    }
    properties.put("id", readProperty(entity, "id"));
    return new ObjectView(objectTypeId, properties);
  }

  /** 读实体属性 —— 找不到就返回 {@code null}，不抛异常。 */
  private Object readProperty(Object entity, String property) {
    try {
      java.lang.reflect.Method getter =
          entity.getClass().getMethod("get" + capitalize(ReflectiveObjectAccessor.toCamelCase(property)));
      return getter.invoke(entity);
    } catch (ReflectiveOperationException e) {
      return null;
    }
  }

  private static String capitalize(String value) {
    if (value == null || value.isEmpty()) {
      return value;
    }
    return Character.toUpperCase(value.charAt(0)) + value.substring(1);
  }

  /** 取绑定；未绑定时明确报错。 */
  private ReflectiveObjectAccessor.ObjectTypeBinding requireBinding(String objectTypeId) {
    ReflectiveObjectAccessor.ObjectTypeBinding binding = factory.objects().bindingOf(objectTypeId);
    if (binding == null) {
      throw new ValidationException(
              "对象类型未绑定到运行时: " + objectTypeId + "（已绑定: " + factory.objects().boundObjectTypes() + "）",
              objectTypeId)
          ;
    }
    return binding;
  }

  /** 生效的条数上限。 */
  private int effectiveLimit(Integer limit) {
    if (limit == null) {
      return DEFAULT_LIMIT;
    }
    if (limit <= 0) {
      return MAX_LIMIT;
    }
    return Math.min(limit, MAX_LIMIT);
  }

  /**
   * 一个对象实例的视图 —— 属性名 → 值。
   *
   * @param objectType 对象类型 id
   * @param properties 属性清单（含主键 {@code id}）
   */
  public record ObjectView(String objectType, Map<String, Object> properties) {

    public ObjectView {
      // 不能用 Map.copyOf —— 它拒绝 null 值，而对象的属性合法地可能是 null
      // （例如尚未填写的可选字段）。这里只做不可变包装，保留 null。
      properties = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(properties));
    }
  }
}
