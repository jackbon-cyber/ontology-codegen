package com.example.border.ontology.runtime;

import com.example.border.ontology.action.NotFoundException;
import com.example.border.ontology.action.ValidationException;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.PropertyDef;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 反射式对象访问器 —— 把「按类型编译出来的」仓储调用与属性读写，
 * 变成「运行时按对象类型分派」的通用实现。
 *
 * <p><b>它替代了什么</b>：生成物里每个动作都自带一份
 * {@code DisposalTaskRepository.findByTaskCode(...)} 与 {@code entity.setStatus(...)}
 * 的<b>编译期固化</b>调用。解释器要在运行时按 {@code target} 找到对应实现，
 * 就得有一层「对象类型 → 实体与仓储」的注册表。
 *
 * <p><b>为什么要用反射</b>：本体的属性名是 snake_case（{@code order_code}），
 * 实体的属性是 camelCase（{@code orderCode}）。生成器在编译期做这个转换；
 * 运行时做同样的转换，就只能用反射 —— 除非为每个对象类型手写一个适配器。
 * 手写适配器更类型安全，但每加一个对象类型就要多写一个类 ——
 * 那正是「生成代码」的老问题。
 *
 * <p><b>反射的代价与取舍</b>：每次属性读写走一次 {@code Method.invoke}，
 * 比直接调 setter 慢。本项目的动作是「人在环」的治理动作（查验、审批），
 * QPS 极低，这个代价可以忽略。<b>若将来把本体用在高频路径上，
 * 这一层应换成编译期生成的访问器</b> —— 而那正是当前架构已经有的东西。
 *
 * <p><b>失败策略：不静默降级</b>。属性名找不到对应字段、值类型转不过去、
 * 目标对象不存在 —— 一律抛明确异常，绝不静默跳过。
 * 静默跳过会让「本体写了但没生效」变成查不出来的问题。
 */
public final class ReflectiveObjectAccessor implements InterpretedActionExecutor.ObjectAccessor {

  /** 对象类型 id → 该类型的访问策略。 */
  private final Map<String, ObjectTypeBinding> bindings = new LinkedHashMap<>();

  /**
   * 主键生成器 —— 创建新对象时用它赋主键。
   *
   * <p><b>为什么由应用层提供</b>：生成物用 {@code UlidGenerator}（26 位 Crockford Base32），
   * 那是应用层的技术选型。契约层若自己造一个 UUID，
   * 主键形态就会与生成物不一致 —— 那是「同一张表里两种主键」，
   * 聚簇索引与排序都会出问题。
   *
   * <p>没提供时用 UUID 兜底 —— 功能上仍能用，但主键形态与生成物不同。
   */
  private java.util.function.Supplier<String> idGenerator;

  /** 设置主键生成器。 */
  public ReflectiveObjectAccessor withIdGenerator(java.util.function.Supplier<String> generator) {
    this.idGenerator = generator;
    return this;
  }

  /**
   * 一个对象类型的访问策略。
   *
   * @param entityClass 实体类
   * @param repository 仓储（用于按定位键查目标）
   * @param finder 按定位键找候选实体的方法名，如 {@code findByOrderCode}
   * @param properties 本体声明的属性（提供类型信息与 snake→camel 映射）
   * @param sharedProperties 共享属性（所有对象类型自动继承）
   */
  public record ObjectTypeBinding(
      Class<?> entityClass,
      Object repository,
      String finder,
      List<PropertyDef> properties,
      List<PropertyDef> sharedProperties) {

    /** 快照要包含的全部属性 —— 自有属性在前，共享属性在后。 */
    public List<PropertyDef> allProperties() {
      List<PropertyDef> all = new ArrayList<>(properties);
      all.addAll(sharedProperties);
      return all;
    }
  }

  /** 绑定一个对象类型。 */
  public ReflectiveObjectAccessor bind(
      String objectTypeId,
      Class<?> entityClass,
      Object repository,
      String finder,
      List<PropertyDef> properties,
      List<PropertyDef> sharedProperties) {
    bindings.put(
        objectTypeId,
        new ObjectTypeBinding(
            entityClass, repository, finder, List.copyOf(properties), List.copyOf(sharedProperties)));
    return this;
  }

  /** 已绑定的对象类型。 */
  public List<String> boundObjectTypes() {
    return new ArrayList<>(bindings.keySet());
  }

  /**
   * 取某个对象类型的绑定。
   *
   * <p><b>为什么暴露它</b>：应用层的通用对象查询需要知道「对象类型对应哪个实体类」——
   * 那是从本体声明<b>推导</b>不出来的（实体是生成物）。运行时只认本体，
   * 但查询必须落到具体的 JPA 实体上，所以要把绑定暴露出来。
   *
   * @param objectTypeId 对象类型 id
   * @return 绑定；未绑定时返回 {@code null}
   */
  public ObjectTypeBinding bindingOf(String objectTypeId) {
    return bindings.get(objectTypeId);
  }

  /**
   * 取某条关系的绑定。
   *
   * @param linkTypeId 关系类型 id
   * @return 绑定；未绑定时返回 {@code null}
   */
  public LinkBinding linkBindingOf(String linkTypeId) {
    return linkBindings.get(linkTypeId);
  }

  /**
   * 沿一条关系遍历 —— 从源对象走到目标对象。
   *
   * <p><b>它是「实体之间有什么关系」在运行时的落地</b>：本体里声明的关系
   * 在数据上是源实体上的一个关联字段（单关联是一个对象，多关联是一个集合），
   * 遍历就是读这个字段。
   *
   * <p><b>为什么按「字段的形态」而不是按「基数」判定返回形态</b>：
   * 关联字段的 Java 类型本身就是答案 —— 是集合就返回多元素，是对象就返回单元素。
   * 基数说的是<b>业务上</b>允许几个，字段形态说的是<b>数据上</b>存了几个，
   * 遍历要回答的是后者。
   *
   * @param source 源对象
   * @param linkTypeId 关系类型 id
   * @return 目标对象列表；源对象该侧没有关联时返回空列表
   * @throws ValidationException 关系未绑定或源对象上没有对应字段时抛出
   */
  public List<Object> traverseLink(Object source, String linkTypeId) {
    LinkBinding binding = linkBindings.get(linkTypeId);
    if (binding == null) {
      throw new ValidationException(
          "关系类型未绑定到访问器: " + linkTypeId + "（已绑定: " + linkBindings.keySet() + "）",
          linkTypeId);
    }
    Method getter = findGetter(source.getClass(), binding.fieldName());
    if (getter == null) {
      throw new ValidationException(
          "源对象没有关联字段 " + binding.fieldName() + "（" + source.getClass().getSimpleName() + "）",
          binding.fieldName());
    }
    Object value;
    try {
      value = getter.invoke(source);
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "读取关联字段失败: " + linkTypeId + " → " + e.getMessage(), linkTypeId);
    }
    if (value == null) {
      return List.of();
    }
    if (value instanceof java.util.Collection<?> collection) {
      return new ArrayList<>(collection);
    }
    return List.of(value);
  }

  // ==================================================================
  // 关系
  // ==================================================================

  /**
   * 关系类型 id → 该关系的绑定。
   *
   * @param linkTypeId 关系类型 id
   * @param sourceObjectType 源对象类型
   * @param targetObjectType 目标对象类型
   * @param cardinality 基数
   * @param fieldName 源实体上的关联字段名（camelCase）—— 单关联用它设外键
   * @param joinWriter 多对多写中间表的回调 —— 由应用层提供
   */
  public record LinkBinding(
      String linkTypeId,
      String sourceObjectType,
      String targetObjectType,
      String cardinality,
      String fieldName,
      java.util.function.BiConsumer<Object, Object> joinWriter) {}

  /** 关系类型 id → 绑定。 */
  private final Map<String, LinkBinding> linkBindings = new LinkedHashMap<>();

  /**
   * 绑定一条关系。
   *
   * <p><b>为什么要显式绑定</b>：关系的两种形态（单关联设外键、多对多写中间表）
   * 需要知道实体上的字段名、中间表实体类 —— 这些信息只在<b>生成期</b>才知道。
   * 运行时从本体 YAML 拿不到「中间表实体叫什么」，所以必须由应用侧显式告知。
   *
   * <p><b>为什么中间表交给回调</b>：写中间表要用 {@code EntityManager}，
   * 那是应用层的依赖。契约层不该认识它 —— 回调把「怎么写」留给应用层，
   * 契约层只负责「知道要写」。
   */
  public ReflectiveObjectAccessor bindLink(LinkBinding binding) {
    linkBindings.put(binding.linkTypeId(), binding);
    return this;
  }

  /** 已绑定的关系类型。 */
  public List<String> boundLinkTypes() {
    return new ArrayList<>(linkBindings.keySet());
  }

  @Override
  public void link(
      Object source,
      String linkTypeId,
      String targetObjectType,
      String targetKeyValue,
      String cardinality,
      String identityKey) {
    LinkBinding binding = linkBindings.get(linkTypeId);
    if (binding == null) {
      throw new ValidationException(
          "关系类型未绑定到访问器: " + linkTypeId + "（已绑定: " + linkBindings.keySet() + "）",
          linkTypeId);
    }

    // 找关联目标：按目标对象的定位键查。
    ObjectTypeBinding targetBinding = binding(targetObjectType);
    List<?> candidates = invokeFinder(targetBinding, targetKeyValue);
    if (candidates == null || candidates.isEmpty()) {
      throw new NotFoundException(
          "关联对象不存在: " + targetObjectType + "[" + identityKey + "=" + targetKeyValue + "]");
    }
    Object linked = candidates.get(0);

    if ("many_to_many".equals(cardinality)) {
      java.util.function.BiConsumer<Object, Object> writer = binding.joinWriter();
      if (writer == null) {
        throw new ValidationException(
            "多对多关系缺少中间表写入器: " + linkTypeId, linkTypeId);
      }
      writer.accept(source, linked);
      return;
    }

    // 单关联：源实体上的关联字段指向目标实体。
    Method setter = findSetter(source.getClass(), binding.fieldName());
    if (setter == null) {
      throw new ValidationException(
          "源对象没有关联字段 " + binding.fieldName() + "（" + source.getClass().getSimpleName() + "）",
          binding.fieldName());
    }
    try {
      setter.invoke(source, linked);
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "建立关联失败: " + linkTypeId + " → " + e.getMessage(), linkTypeId);
    }
  }

  private ObjectTypeBinding binding(String objectType) {
    ObjectTypeBinding binding = bindings.get(objectType);
    if (binding == null) {
      throw new ValidationException(
          "对象类型未绑定到访问器: " + objectType + "（已绑定: " + bindings.keySet() + "）",
          objectType);
    }
    return binding;
  }

  @Override
  public Object load(String objectType, String targetKey, Map<String, Object> params) {
    ObjectTypeBinding binding = binding(objectType);
    Object keyValue = params.get(targetKey);
    if (keyValue == null) {
      throw new ValidationException(
          "缺少目标定位键 " + targetKey + "（对象类型 " + objectType + "）", targetKey);
    }

    List<?> candidates = invokeFinder(binding, String.valueOf(keyValue));
    if (candidates == null || candidates.isEmpty()) {
      throw new NotFoundException(
          "目标对象不存在: " + objectType + "[" + targetKey + "=" + keyValue + "]");
    }
    return candidates.get(0);
  }

  @SuppressWarnings("unchecked")
  private List<?> invokeFinder(ObjectTypeBinding binding, String keyValue) {
    try {
      Method finder = binding.repository().getClass().getMethod(binding.finder(), String.class);
      return (List<?>) finder.invoke(binding.repository(), keyValue);
    } catch (NoSuchMethodException e) {
      throw new ValidationException(
          "仓储缺少按定位键查找的方法: " + binding.finder(), binding.finder());
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "按定位键查找目标失败: " + binding.finder() + " → " + e.getMessage(),
          binding.finder());
    }
  }

  @Override
  public Map<String, Object> snapshot(Object target) {
    ObjectTypeBinding binding = bindingFor(target);
    Map<String, Object> snapshot = new LinkedHashMap<>();
    // 快照只含<b>实体属性</b> —— 自有属性在前、共享属性在后。
    // 主键 id 不在其中：生成物里 snapshot() 也不含 id
    // （id 由框架生成，不是本体声明的属性，也不是业务事实）。
    // 少一个字段会让「快照相等」的断言失败，多一个字段同理 ——
    // 所以这里严格照抄生成物的口径。
    for (PropertyDef property : binding.allProperties()) {
      snapshot.put(property.name(), readProperty(target, property.name()));
    }
    return snapshot;
  }

  @Override
  public void setProperty(Object target, String property, Object value) {
    ObjectTypeBinding binding = bindingFor(target);
    Object converted = convert(binding, property, value);
    writeProperty(target, property, converted);
  }

  @Override
  public Object convert(String objectType, String property, Object raw) {
    return convert(binding(objectType), property, raw);
  }

  @Override
  public Object create(String objectType, Map<String, Object> attributes) {
    ObjectTypeBinding binding = binding(objectType);
    Object instance;
    try {
      instance = binding.entityClass().getDeclaredConstructor().newInstance();
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "无法实例化实体: " + binding.entityClass().getName() + " → " + e.getMessage(),
          objectType);
    }
    for (Map.Entry<String, Object> entry : attributes.entrySet()) {
      writeProperty(instance, entry.getKey(), convert(binding, entry.getKey(), entry.getValue()));
    }
    // 主键由应用层生成 —— 形态必须与生成物一致（ULID），
    // 否则同一张表里会混着两种主键。
    assignPrimaryKey(instance);
    return instance;
  }

  /** 给新对象赋主键。 */
  private void assignPrimaryKey(Object instance) {
    Method setter = findSetter(instance.getClass(), "id");
    if (setter == null) {
      return;
    }
    String id = idGenerator == null
        ? java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 26).toUpperCase()
        : idGenerator.get();
    try {
      setter.invoke(instance, id);
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "赋主键失败: " + instance.getClass().getSimpleName() + " → " + e.getMessage(),
          "id");
    }
  }

  @Override
  public void save(Object target) {
    ObjectTypeBinding binding = bindingFor(target);
    try {
      // JpaRepository 的 save 方法定义在接口上，运行时实现类的 public 方法也可能不暴露它 ——
      // 所以从接口上取，而不是从实现类上取。
      Class<?> repositoryInterface = binding.repository().getClass().getInterfaces()[0];
      Method save = repositoryInterface.getMethod("save", Object.class);
      save.invoke(binding.repository(), target);
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "保存目标失败: " + binding.entityClass().getSimpleName() + " → " + e.getMessage(),
          binding.entityClass().getSimpleName());
    }
  }

  // ------------------------------------------------------------------
  // 属性读写
  // ------------------------------------------------------------------

  private Object readProperty(Object target, String property) {
    Method getter = findGetter(target.getClass(), property);
    if (getter == null) {
      throw new ValidationException(
          "目标对象没有属性 " + property + "（" + target.getClass().getSimpleName() + "）",
          property);
    }
    try {
      return getter.invoke(target);
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "读取属性失败: " + property + " → " + e.getMessage(), property);
    }
  }

  private void writeProperty(Object target, String property, Object value) {
    Method setter = findSetter(target.getClass(), property);
    if (setter == null) {
      throw new ValidationException(
          "目标对象没有属性 " + property + "（" + target.getClass().getSimpleName() + "）",
          property);
    }
    try {
      setter.invoke(target, value);
    } catch (ReflectiveOperationException e) {
      throw new ValidationException(
          "写入属性失败: " + property + " → " + e.getMessage(), property);
    }
  }

  private Method findGetter(Class<?> type, String property) {
    String name = "get" + capitalize(toCamelCase(property));
    try {
      return type.getMethod(name);
    } catch (NoSuchMethodException e) {
      return null;
    }
  }

  private Method findSetter(Class<?> type, String property) {
    String name = "set" + capitalize(toCamelCase(property));
    for (Method method : type.getMethods()) {
      if (method.getName().equals(name) && method.getParameterCount() == 1) {
        return method;
      }
    }
    return null;
  }

  /** 按本体声明的类型转换求值结果 —— 与生成物里的 {@code convert} 语义一致。 */
  private Object convert(ObjectTypeBinding binding, String property, Object raw) {
    if (raw == null) {
      return null;
    }
    // 集合属性：元素逐个转换，语义与生成物的 convertList 一致。
    // 标量传集合属性时，生成物会「包成单元素列表」—— 这里同样。
    if (isCollection(binding, property)) {
      List<Object> elements = new ArrayList<>();
      if (raw instanceof java.util.Collection<?> collection) {
        for (Object item : collection) {
          elements.add(convertScalar(binding, property, item));
        }
      } else {
        elements.add(convertScalar(binding, property, raw));
      }
      return elements;
    }
    return convertScalar(binding, property, raw);
  }

  /** 标量转换。 */
  private Object convertScalar(ObjectTypeBinding binding, String property, Object raw) {
    if (raw == null) {
      return null;
    }
    Class<?> javaType = javaTypeOf(binding, property);
    if (javaType == null || javaType == Object.class) {
      return raw;
    }
    if (javaType.isInstance(raw)) {
      return raw;
    }
    if (javaType == Integer.class && raw instanceof Number number) {
      return number.intValue();
    }
    if (javaType == Long.class && raw instanceof Number number) {
      return number.longValue();
    }
    if (javaType == Double.class && raw instanceof Number number) {
      return number.doubleValue();
    }
    if (javaType == BigDecimal.class && raw instanceof Number number) {
      return BigDecimal.valueOf(number.doubleValue());
    }
    if (javaType == Boolean.class && raw instanceof Boolean flag) {
      return flag;
    }
    if (javaType == String.class) {
      return String.valueOf(raw);
    }
    if (javaType == LocalDateTime.class) {
      if (raw instanceof Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
      }
      return LocalDateTime.parse(String.valueOf(raw));
    }
    throw new ValidationException(
        "属性值类型无法转换为 "
            + javaType.getSimpleName()
            + "（属性 "
            + property
            + "），实际为 "
            + raw.getClass().getSimpleName(),
        property);
  }

  /** 本体的属性类型 → Java 类型。 */
  private Class<?> javaTypeOf(ObjectTypeBinding binding, String property) {
    PropertyDef definition = findProperty(binding, property);
    if (definition == null) {
      return null;
    }
    return switch (definition.type()) {
      case "string" -> String.class;
      case "integer" -> Integer.class;
      case "boolean" -> Boolean.class;
      case "datetime" -> LocalDateTime.class;
      case "decimal" -> BigDecimal.class;
      default -> Object.class;
    };
  }

  /** 查找属性声明（先对象自身属性，再共享属性）。 */
  private PropertyDef findProperty(ObjectTypeBinding binding, String property) {
    for (PropertyDef definition : binding.properties()) {
      if (definition.name().equals(property)) {
        return definition;
      }
    }
    for (PropertyDef definition : binding.sharedProperties()) {
      if (definition.name().equals(property)) {
        return definition;
      }
    }
    return null;
  }

  /** 该属性是否为集合属性。 */
  private boolean isCollection(ObjectTypeBinding binding, String property) {
    PropertyDef definition = findProperty(binding, property);
    return definition != null && definition.collection();
  }

  /** 按实体的类型反查绑定 —— 快照与保存时用。 */
  private ObjectTypeBinding bindingFor(Object target) {
    for (ObjectTypeBinding binding : bindings.values()) {
      if (binding.entityClass().isInstance(target)) {
        return binding;
      }
    }
    throw new ValidationException(
        "目标对象类型未绑定到访问器: " + target.getClass().getSimpleName(),
        target.getClass().getSimpleName());
  }

  // ------------------------------------------------------------------
  // 命名转换 —— 与生成器的 SpringGenerator.toCamelCase 保持一致
  // ------------------------------------------------------------------

  /**
   * snake_case / 大写下划线 → camelCase。
   *
   * <p><b>为什么是 public</b>：应用层的通用对象查询也要做同样的名字转换 ——
   * 智能体传的筛选条件用的是本体的属性名（{@code order_code}），
   * 而 JPA 实体上的字段是 {@code orderCode}。两处必须用同一套转换，
   * 否则筛选会静默不生效。
   *
   * @param name 原始名字
   * @return camelCase 名字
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

  private static boolean isAllUpper(String part) {
    for (int i = 0; i < part.length(); i++) {
      if (Character.isLetter(part.charAt(i)) && !Character.isUpperCase(part.charAt(i))) {
        return false;
      }
    }
    return !part.isEmpty();
  }

  static String capitalize(String value) {
    if (value == null || value.isEmpty()) {
      return value;
    }
    return Character.toUpperCase(value.charAt(0)) + value.substring(1);
  }

  /** 便捷方法：按本体对象类型定义绑定。 */
  public ReflectiveObjectAccessor bind(
      ObjectTypeDef objectType,
      List<PropertyDef> sharedProperties,
      Class<?> entityClass,
      Object repository,
      String finder) {
    return bind(
        objectType.id(),
        entityClass,
        repository,
        finder,
        objectType.properties(),
        sharedProperties);
  }
}
