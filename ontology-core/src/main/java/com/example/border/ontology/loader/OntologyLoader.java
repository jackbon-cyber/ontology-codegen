package com.example.border.ontology.loader;

import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.AuthorizationDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.CreateEffect;
import com.example.border.ontology.model.EffectDef;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.FunctionDef;
import com.example.border.ontology.model.FunctionParam;
import com.example.border.ontology.model.LifecycleDef;
import com.example.border.ontology.model.LinkEffect;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.OntologySources;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.OutcomeDef;
import com.example.border.ontology.model.PendingActionDef;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.RequestDef;
import com.example.border.ontology.model.RequiredApprovalDef;
import com.example.border.ontology.model.RoleDef;
import com.example.border.ontology.model.RuleDef;
import com.example.border.ontology.model.TransitionDef;
import com.example.border.ontology.model.UpdateEffect;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import com.example.border.ontology.reference.CatalogEvent;
import com.example.border.ontology.reference.EventCatalog;
import com.example.border.ontology.reference.IamRole;
import com.example.border.ontology.reference.IamRoles;
import com.example.border.ontology.reference.InternalIdentity;
import com.example.border.ontology.reference.MdmObjectType;
import com.example.border.ontology.reference.MdmObjectTypes;
import com.example.border.ontology.reference.PendingEvent;
import com.example.border.ontology.reference.RelationEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 本体加载器。
 *
 * <p>加载过程是「严格」的：任何 YAML 字段若不在对应 record 的组件集合（或已知的别名 / 注释字段）中，
 * 立即抛 {@link LoadException}，消息形如 {@code 文件绝对路径:行号 - 字段 <name> 不被识别}。
 *
 * <p>行号来自 SnakeYAML 的 {@code compose} 节点树（{@link YamlTree}），不是事后猜测。
 *
 * <p>严格性还包括「不静默丢弃」：要素缺失、键名拼错、重复定义、参考文件缺失，一律报错而非降级。
 */
public final class OntologyLoader {

  /** 版本号格式。 */
  private static final Pattern VERSION_PATTERN = Pattern.compile("\\d+\\.\\d+\\.\\d+");

  /**
   * 纯注释型字段：设计文档允许存在、但不建模到 record 上的自由文本说明。
   *
   * <p>{@code description} 在设计文档 §5.2 的对象类型样例里出现在顶层（{@code identityKeys} 与
   * {@code properties} 之间），是纯说明文本，因此必须在白名单里 —— 否则设计文档自己的样例本体加载不了。
   */
  private static final Set<String> ANNOTATION_KEYS = Set.of("note", "description", "followUp");

  /** 冻结参考的根级允许键（{@code domainProduct} 是设计文档 §5.0 批准的设计字段）。 */
  private static final Set<String> MDM_ROOT_KEYS =
      Set.of("objectTypes", "domainProduct", "source");

  private static final Set<String> EVENT_ROOT_KEYS =
      Set.of("frozen", "pendingAddition", "domainProduct", "source");

  private static final Set<String> IAM_ROOT_KEYS =
      Set.of(
          "iamRoles",
          "internalIdentities",
          "scopeNaming",
          "dataScopeDefault",
          "domainProduct",
          "source");

  public OntologyLoader() {}

  /**
   * 加载本体目录。
   *
   * @param ontologyDir 本体目录（其下应有 {@code ontology.yaml}）
   * @return 本体快照
   * @throws LoadException 目录结构不符、字段不被识别或取值非法时抛出
   */
  public Ontology load(Path ontologyDir) {
    Path dir = ontologyDir.toAbsolutePath().normalize();
    Path descriptor = dir.resolve("ontology.yaml");
    if (!Files.isRegularFile(descriptor)) {
      throw new LoadException(descriptor.toString(), 0, "本体目录缺少 ontology.yaml");
    }

    YamlTree root = YamlTree.parse(descriptor);
    if (root == null || !root.isMap()) {
      throw new LoadException(descriptor.toString(), 1, "ontology.yaml 必须是映射");
    }

    checkKeys(
        root,
        descriptor,
        Set.of(
            "id",
            "version",
            "domain",
            "owner",
            "properties",
            "objectTypes",
            "linkTypes",
            "actionTypes",
            "functions",
            "roles"));

    String id = requiredString(root, descriptor, "id");
    String version = requiredString(root, descriptor, "version");
    if (!VERSION_PATTERN.matcher(version).matches()) {
      throw new LoadException(descriptor.toString(), root.lineOf("version"), "版本号格式非法: " + version);
    }
    String domain = requiredString(root, descriptor, "domain");

    Map<String, PropertyDef> sharedProperties =
        loadAll(
            root,
            dir,
            descriptor,
            "properties",
            "properties",
            "shared",
            "共享属性",
            PropertyDef::name,
            this::readProperty);
    Map<String, ObjectTypeDef> objectTypes =
        loadAll(
            root,
            dir,
            descriptor,
            "objectTypes",
            "object-types",
            "objectTypes",
            "对象类型",
            ObjectTypeDef::id,
            this::readObjectType);
    Map<String, LinkTypeDef> linkTypes =
        loadAll(
            root,
            dir,
            descriptor,
            "linkTypes",
            "link-types",
            "links",
            "关系",
            LinkTypeDef::id,
            this::readLinkType);
    Map<String, ActionTypeDef> actionTypes =
        loadAll(
            root,
            dir,
            descriptor,
            "actionTypes",
            "action-types",
            "actions",
            "Action",
            ActionTypeDef::id,
            this::readActionType);
    Map<String, FunctionDef> functions =
        loadAll(
            root,
            dir,
            descriptor,
            "functions",
            "functions",
            "functions",
            "Function",
            FunctionDef::id,
            this::readFunction);
    List<RoleDef> roles = loadRoles(root, dir, descriptor);

    // 冻结参考：缺失即失败（本体没有冻结参考就无法做一致性校验）。
    Path referenceDir = resolveReferenceDir(dir);
    if (referenceDir == null) {
      throw new LoadException(
          descriptor.toString(),
          1,
          "本体缺少冻结参考目录 _reference/（mdm-object-types.yaml / event-catalog.yaml / iam-roles.yaml）");
    }
    MdmObjectTypes mdm =
        loadMdm(requireReferenceFile(referenceDir, "mdm-object-types.yaml", descriptor));
    EventCatalog events =
        loadEvents(requireReferenceFile(referenceDir, "event-catalog.yaml", descriptor));
    IamRoles iam = loadIam(requireReferenceFile(referenceDir, "iam-roles.yaml", descriptor));

    OntologySources sources =
        new OntologySources(
            toPathMap(objectTypes, dir),
            toPathMap(linkTypes, dir),
            toPathMap(actionTypes, dir),
            toPathMap(functions, dir),
            toPathMap(sharedProperties, dir),
            rolesToPathMap(roles, dir));

    // 游离文件检查：本体目录里不该有「没被声明、因而永远不会被加载」的文件。
    // 详见 rejectUndeclaredFiles 的说明。
    rejectUndeclaredFiles(dir, root);

    return new Ontology(
        id,
        version,
        domain,
        objectTypes,
        sharedProperties,
        linkTypes,
        actionTypes,
        functions,
        roles,
        mdm,
        events,
        iam,
        sources);
  }

  // ------------------------------------------------------------------
  // 游离文件检查
  // ------------------------------------------------------------------

  /**
   * 拒绝本体目录里<b>未被声明</b>的 YAML 文件。
   *
   * <h2>为什么这道闸必须有</h2>
   *
   * <p>{@code ontology.yaml} 显式列出了每个要素文件，加载器只读列出的那些。
   * 于是目录里可能留下「声明改了、文件没删」的文件 —— 它们<b>永远不会被加载</b>，
   * 但仍然躺在仓库里。
   *
   * <p>这类文件的危害不是「多了一个没用的文件」，而是<b>它看起来是有效的</b>：
   * 建模界面把它列在树里，用户打开它、改它、保存它 —— 一切操作都成功，
   * 但改动永远不会进入本体。
   *
   * <p>本仓库就真的踩过：{@code action-types/actions.yaml} 是一个被
   * 10 个单动作文件取代的旧原型，它的动作 id 与风险等级都和现行版本不一致
   * （R1 vs R3）。它静静躺在目录里三个月没人发现。
   *
   * <p>所以：<b>目录里的每个 YAML 都必须被声明</b>。不声明就报错，
   * 让「多出来的文件」在构建期就暴露，而不是在半年后。
   *
   * <p>豁免：{@code ontology.yaml} 本身、{@code _reference/}（外部契约快照，
   * 按约定只读）、{@code docs/}（说明性文档）、{@code seed/}（种子数据）、
   * 以及以 {@code .} 或 {@code _} 开头的文件。
   */
  private void rejectUndeclaredFiles(Path dir, YamlTree descriptorTree) {
    // <b>被声明的文件</b> —— 直接来自 ontology.yaml 的声明清单，
    // 而不是从「加载出来的元素」反推。
    //
    // 反推是错的：functions.yaml 里写着 {@code functions: []} 时，
    // 它不会产出任何 FunctionDef，于是反推出来的「已声明文件集」里没有它 ——
    // 一个完全合法的文件会被误判成游离文件。
    // 声明清单才是唯一权威：它在读取内容之前就已经确定了。
    Set<Path> declared = new HashSet<>();
    collectDeclaredFiles(declared, dir, descriptorTree, "properties", "properties");
    collectDeclaredFiles(declared, dir, descriptorTree, "objectTypes", "object-types");
    collectDeclaredFiles(declared, dir, descriptorTree, "linkTypes", "link-types");
    collectDeclaredFiles(declared, dir, descriptorTree, "actionTypes", "action-types");
    collectDeclaredFiles(declared, dir, descriptorTree, "functions", "functions");

    // roles 是一个标量引用，不是列表。
    YamlTree rolesRef = descriptorTree.get("roles");
    if (rolesRef != null && rolesRef.kind() == YamlTree.Kind.SCALAR) {
      declared.add(dir.resolve(rolesRef.scalar()).normalize());
    }

    // 本体目录下的子目录 —— 逐个扫。
    List<Path> candidates = new ArrayList<>();
    try (var stream = Files.list(dir)) {
      stream
          .filter(Files::isDirectory)
          .sorted()
          .forEach(
              sub -> {
                try (var inner = Files.list(sub)) {
                  inner
                      .filter(Files::isRegularFile)
                      .filter(p -> isYaml(p.getFileName().toString()))
                      .filter(p -> !isExemptDir(sub.getFileName().toString()))
                      .forEach(candidates::add);
                } catch (IOException ignored) {
                  // 读不到就跳过 —— 真正的读取失败会在别处报出来。
                }
              });
    } catch (IOException e) {
      throw new LoadException(dir.toString(), 0, "本体目录读取失败: " + e.getMessage());
    }

    for (Path candidate : candidates) {
      if (!declared.contains(candidate.toAbsolutePath().normalize())) {
        throw new LoadException(
            candidate.toString(),
            1,
            "本体目录里有未被 ontology.yaml 声明的文件: "
                + relativeSource(dir, candidate)
                + " —— 它永远不会被加载。"
                + "请在 ontology.yaml 中声明它，或删除它。");
      }
    }
  }

  /**
   * 收集 ontology.yaml 某个键下声明的文件。
   *
   * @param key ontology.yaml 里的键（如 {@code objectTypes}）
   * @param subDir 该键对应的子目录（如 {@code object-types}）
   */
  private void collectDeclaredFiles(
      Set<Path> target, Path dir, YamlTree descriptorTree, String key, String subDir) {
    YamlTree list = descriptorTree.get(key);
    if (list == null || !list.isSeq()) {
      return;
    }
    for (YamlTree item : list.items()) {
      if (item.kind() != YamlTree.Kind.SCALAR) {
        continue;
      }
      target.add(dir.resolve(subDir + "/" + item.scalar()).toAbsolutePath().normalize());
    }
  }

  /** 是否是 YAML 文件。 */
  private boolean isYaml(String fileName) {
    return fileName.endsWith(".yaml") || fileName.endsWith(".yml");
  }

  /**
   * 是否是豁免目录。
   *
   * <p>这些目录下的文件不要求被 {@code ontology.yaml} 声明 ——
   * 它们要么是外部契约的快照，要么是说明文档，要么是种子数据。
   */
  private boolean isExemptDir(String dirName) {
    return dirName.startsWith("_") || dirName.equals("docs") || dirName.equals("seed");
  }

  // ------------------------------------------------------------------
  // 目录解析
  // ------------------------------------------------------------------

  /** 冻结参考目录：优先本体目录下的 {@code _reference/}，其次其同级目录下的 {@code _reference/}。 */
  private Path resolveReferenceDir(Path ontologyDir) {
    Path inside = ontologyDir.resolve("_reference");
    if (Files.isDirectory(inside)) {
      return inside;
    }
    Path parent = ontologyDir.getParent();
    if (parent != null) {
      Path sibling = parent.resolve("_reference");
      if (Files.isDirectory(sibling)) {
        return sibling;
      }
    }
    return null;
  }

  /** 三份冻结参考缺一不可。 */
  private Path requireReferenceFile(Path referenceDir, String name, Path descriptor) {
    Path file = referenceDir.resolve(name);
    if (!Files.isRegularFile(file)) {
      throw new LoadException(descriptor.toString(), 1, "冻结参考缺少文件: " + name);
    }
    return file;
  }

  /**
   * 读取 {@code ontology.yaml} 中某个目录键下的文件清单。
   *
   * <p>键缺省时加载该目录下的全部 YAML；<b>键缺省且目录也不存在时报错</b> ——
   * 静默返回空列表会让「整个 action-types/ 目录缺失」看起来像「本域没有 Action」。
   */
  private List<Path> resolveFiles(
      YamlTree root, Path dir, Path descriptor, String key, String subDir) {
    List<Path> files = new ArrayList<>();
    YamlTree list = root.get(key);
    if (list == null) {
      Path folder = dir.resolve(subDir);
      if (!Files.isDirectory(folder)) {
        throw new LoadException(
            descriptor.toString(),
            1,
            "ontology.yaml 未声明 " + key + "，且目录 " + subDir + "/ 不存在");
      }
      try (var stream = Files.list(folder)) {
        stream
            .filter(p -> p.getFileName().toString().endsWith(".yaml") || p.getFileName().toString().endsWith(".yml"))
            .sorted()
            .forEach(files::add);
      } catch (IOException e) {
        throw new LoadException(folder.toString(), 0, "目录读取失败: " + e.getMessage());
      }
      return files;
    }
    if (!list.isSeq()) {
      throw new LoadException(descriptor.toString(), root.lineOf(key), key + " 必须是文件名列表");
    }
    for (YamlTree item : list.items()) {
      if (item.kind() != YamlTree.Kind.SCALAR) {
        throw new LoadException(descriptor.toString(), item.line(), key + " 的元素必须是文件名");
      }
      Path file = resolveInside(dir, subDir + "/" + item.scalar(), descriptor, item.line(), key);
      if (!Files.isRegularFile(file)) {
        throw new LoadException(file.toString(), item.line(), "ontology.yaml 引用的文件不存在");
      }
      files.add(file);
    }
    return files;
  }

  /**
   * 解析本体根目录下的相对路径，并校验不越界。
   *
   * <p>越界（{@code ../} 逃逸或绝对路径）一律拒绝，避免本体文件把加载范围引到本体目录之外。
   */
  private Path resolveInside(
      Path root, String relative, Path descriptor, int line, String key) {
    Path resolved = root.resolve(relative).normalize();
    Path normalizedRoot = root.toAbsolutePath().normalize();
    if (!resolved.toAbsolutePath().normalize().startsWith(normalizedRoot)) {
      throw new LoadException(
          descriptor.toString(),
          line,
          key + " 引用的路径越出本体目录: " + relative);
    }
    return resolved;
  }

  // ------------------------------------------------------------------
  // 各要素加载
  // ------------------------------------------------------------------

  /** 从一个节点读取一个定义。 */
  @FunctionalInterface
  private interface NodeReader<T> {
    T read(YamlTree node, Path file, String sourceFile);
  }

  /**
   * 装配一个「多文件、单一定义」的要素集合（对象类型 / 关系 / 动作 / 函数 / 共享属性）。
   *
   * <p>重复 id 一律报错，不静默覆盖。
   */
  private <T> Map<String, T> loadAll(
      YamlTree root,
      Path dir,
      Path descriptor,
      String key,
      String subDir,
      String listKey,
      String label,
      Function<T, String> idOf,
      NodeReader<T> reader) {
    Map<String, T> result = new LinkedHashMap<>();
    for (Path file : resolveFiles(root, dir, descriptor, key, subDir)) {
      YamlTree tree = YamlTree.parse(file);
      if (tree == null) {
        continue;
      }
      String source = relativeSource(dir, file);
      for (YamlTree node : listUnder(tree, file, listKey)) {
        T def = reader.read(node, file, source);
        String id = idOf.apply(def);
        if (result.put(id, def) != null) {
          throw new LoadException(file.toString(), node.line(), label + " id 重复: " + id);
        }
      }
    }
    return result;
  }

  private List<RoleDef> loadRoles(YamlTree root, Path dir, Path descriptor) {
    List<RoleDef> roles = new ArrayList<>();
    YamlTree rolesRef = root.get("roles");
    Path file;
    if (rolesRef == null) {
      // 未显式声明时回落到默认位置 roles.yaml；两者都没有则报错（不静默返回空角色集）。
      file = dir.resolve("roles.yaml");
      if (!Files.isRegularFile(file)) {
        throw new LoadException(
            descriptor.toString(),
            1,
            "ontology.yaml 未声明 roles，且默认位置 roles.yaml 不存在");
      }
    } else {
      if (rolesRef.kind() != YamlTree.Kind.SCALAR) {
        throw new LoadException(
            descriptor.toString(),
            rolesRef.line(),
            "roles 必须是文件名（标量），实际为 " + rolesRef.kind());
      }
      file = resolveInside(dir, rolesRef.scalar(), descriptor, rolesRef.line(), "roles");
      if (!Files.isRegularFile(file)) {
        throw new LoadException(file.toString(), rolesRef.line(), "ontology.yaml 引用的 roles 文件不存在");
      }
    }
    YamlTree tree = YamlTree.parse(file);
    if (tree == null) {
      throw new LoadException(file.toString(), 1, "roles 文件为空");
    }
    String source = relativeSource(dir, file);
    Map<String, RoleDef> seen = new LinkedHashMap<>();
    for (YamlTree node : listUnder(tree, file, "roles")) {
      RoleDef def = readRole(node, file, source);
      if (seen.put(def.id(), def) != null) {
        throw new LoadException(file.toString(), node.line(), "角色 id 重复: " + def.id());
      }
      roles.add(def);
    }
    return roles;
  }

  /**
   * 从一个 YAML 文档中取出条目列表。
   *
   * <p>支持三种形态：顶层就是列表；顶层是含 {@code key} 的映射；顶层是单个条目（带 {@code id} 的映射）。
   *
   * <p><b>都不满足时报错</b> —— 静默返回空列表会让「键名拼错（如 {@code objectType:}）」看起来像
   * 「该文件没有定义任何对象类型」。
   */
  private List<YamlTree> listUnder(YamlTree tree, Path file, String key) {
    if (tree.isSeq()) {
      return tree.items();
    }
    if (!tree.isMap()) {
      throw new LoadException(file.toString(), tree.line(), "期望映射或列表");
    }
    YamlTree list = tree.get(key);
    if (list != null) {
      if (!list.isSeq()) {
        throw new LoadException(file.toString(), tree.lineOf(key), key + " 必须是列表");
      }
      return list.items();
    }
    if (tree.has("id")) {
      return List.of(tree);
    }
    List<String> actual = new ArrayList<>();
    for (YamlTree.Entry entry : tree.entries()) {
      actual.add(entry.key());
    }
    throw new LoadException(
        file.toString(),
        tree.line(),
        "顶层既没有列表键 " + key + "，也没有单个带 id 的条目；实际顶层键为 " + actual);
  }

  // ------------------------------------------------------------------
  // record 映射
  // ------------------------------------------------------------------

  private ObjectTypeDef readObjectType(YamlTree node, Path file, String sourceFile) {
    checkKeys(
        node,
        file,
        Set.of(
            "id",
            "name",
            "description",
            "domain",
            "identityKeys",
            "properties",
            "lifecycle",
            "permissions",
            "extension",
            "extensionRef"));
    String id = requiredString(node, file, "id");
    List<PropertyDef> properties = new ArrayList<>();
    YamlTree props = node.get("properties");
    if (props != null) {
      if (!props.isSeq()) {
        throw new LoadException(file.toString(), node.lineOf("properties"), "properties 必须是列表");
      }
      for (YamlTree item : props.items()) {
        properties.add(readProperty(item, file, sourceFile));
      }
    }
    LifecycleDef lifecycle = null;
    YamlTree life = node.get("lifecycle");
    if (life != null) {
      lifecycle = readLifecycle(life, file);
    }
    return new ObjectTypeDef(
        id,
        optionalString(node, file, "name"),
        optionalString(node, file, "description"),
        optionalString(node, file, "domain"),
        readStringList(node, file, "identityKeys"),
        properties,
        lifecycle,
        readPermissions(node, file),
        readBoolean(node, file, "extension"),
        optionalString(node, file, "extensionRef"),
        sourceFile);
  }

  /**
   * 解析 permissions 映射（维度 → 角色列表）。
   *
   * <p>关系与对象类型共用同一套语法 —— 维度名不同但结构一致，
   * 抽成共用方法避免两处解析规则漂移。
   */
  private Map<String, List<String>> readPermissions(YamlTree node, Path file) {
    Map<String, List<String>> permissions = new LinkedHashMap<>();
    YamlTree perms = node.get("permissions");
    if (perms == null) {
      return permissions;
    }
    if (!perms.isMap()) {
      throw new LoadException(file.toString(), node.lineOf("permissions"), "permissions 必须是映射");
    }
    for (YamlTree.Entry entry : perms.entries()) {
      List<String> roles = new ArrayList<>();
      if (entry.value().isSeq()) {
        for (YamlTree item : entry.value().items()) {
          roles.add(item.scalar());
        }
      } else if (!entry.value().isNull()) {
        roles.add(entry.value().scalar());
      }
      permissions.put(entry.key(), roles);
    }
    return permissions;
  }

  private PropertyDef readProperty(YamlTree node, Path file, String sourceFile) {
    checkKeys(
        node,
        file,
        Set.of(
            "name",
            "type",
            "required",
            "description",
            "enum",
            "enumValues",
            "default",
            "defaultValue",
            "collection",
            "auto"));
    String name = requiredString(node, file, "name");
    String type = requiredString(node, file, "type");
    if (!PropertyDef.ALLOWED_TYPES.contains(type)) {
      throw new LoadException(
          file.toString(),
          node.lineOf("type"),
          "属性类型非法: " + type + "，允许值 " + PropertyDef.ALLOWED_TYPES);
    }
    List<String> enumValues = readStringList(node, file, "enum");
    if (enumValues.isEmpty()) {
      enumValues = readStringList(node, file, "enumValues");
    }
    Object defaultValue = optionalValue(node, file, "default");
    if (defaultValue == null) {
      defaultValue = optionalValue(node, file, "defaultValue");
    }
    return new PropertyDef(
        name,
        type,
        readBoolean(node, file, "required"),
        optionalString(node, file, "description"),
        enumValues,
        defaultValue,
        readCollectionFlag(node, file, "collection"),
        readAutoFlag(node, file, "auto"),
        sourceFile);
  }

  /**
   * 读取 {@code collection} 标记。
   *
   * <p>设计文档中 {@code collection} 的取值是集合类型名（{@code list}）；布尔写法 {@code true} 亦接受，
   * 两者都表示「集合属性」，统一折算为 {@code true}。
   */
  private boolean readCollectionFlag(YamlTree node, Path file, String key) {
    YamlTree value = node.get(key);
    if (value == null) {
      return false;
    }
    String raw = value.scalar();
    if ("true".equalsIgnoreCase(raw) || "list".equalsIgnoreCase(raw) || "set".equalsIgnoreCase(raw)) {
      return true;
    }
    if ("false".equalsIgnoreCase(raw)) {
      return false;
    }
    throw new LoadException(
        file.toAbsolutePath().normalize().toString(),
        node.lineOf(key),
        "字段 " + key + " 必须是布尔值或集合类型名，实际为: " + raw);
  }

  /**
   * 读取 {@code auto} 标记。
   *
   * <p>设计文档中 {@code auto} 既可以是布尔值（{@code true}），也可以是生成策略字面量（{@code now}）；
   * 两种写法都表示「由框架自动填充」，因此统一折算为 {@code true}。
   */
  private boolean readAutoFlag(YamlTree node, Path file, String key) {
    YamlTree value = node.get(key);
    if (value == null) {
      return false;
    }
    String raw = value.scalar();
    if ("true".equalsIgnoreCase(raw) || "now".equalsIgnoreCase(raw)) {
      return true;
    }
    if ("false".equalsIgnoreCase(raw)) {
      return false;
    }
    throw new LoadException(
        file.toAbsolutePath().normalize().toString(),
        node.lineOf(key),
        "字段 " + key + " 必须是布尔值或 now，实际为: " + raw);
  }

  private LifecycleDef readLifecycle(YamlTree node, Path file) {
    checkKeys(node, file, Set.of("stateField", "initial", "transitions", "externalStates"));
    List<TransitionDef> transitions = new ArrayList<>();
    YamlTree list = node.get("transitions");
    if (list != null) {
      if (!list.isSeq()) {
        throw new LoadException(file.toString(), node.lineOf("transitions"), "transitions 必须是列表");
      }
      for (YamlTree item : list.items()) {
        checkKeys(item, file, Set.of("from", "to", "action"));
        transitions.add(
            new TransitionDef(
                requiredString(item, file, "from"),
                requiredString(item, file, "to"),
                requiredString(item, file, "action")));
      }
    }
    return new LifecycleDef(
        requiredString(node, file, "stateField"),
        requiredString(node, file, "initial"),
        transitions,
        readStringList(node, file, "externalStates"));
  }

  private LinkTypeDef readLinkType(YamlTree node, Path file, String sourceFile) {
    checkKeys(
        node,
        file,
        Set.of(
            "id",
            "name",
            "description",
            "source",
            "target",
            "cardinality",
            "inverse",
            "joinTable",
            "permissions"));
    String cardinality = requiredString(node, file, "cardinality");
    if (!LinkTypeDef.ALLOWED_CARDINALITIES.contains(cardinality)) {
      throw new LoadException(
          file.toString(),
          node.lineOf("cardinality"),
          "关系基数非法: " + cardinality + "，允许值 " + LinkTypeDef.ALLOWED_CARDINALITIES);
    }
    Map<String, List<String>> permissions = readPermissions(node, file);
    return new LinkTypeDef(
        requiredString(node, file, "id"),
        optionalString(node, file, "name"),
        optionalString(node, file, "description"),
        requiredString(node, file, "source"),
        requiredString(node, file, "target"),
        cardinality,
        optionalString(node, file, "inverse"),
        optionalString(node, file, "joinTable"),
        permissions,
        sourceFile);
  }

  private ActionTypeDef readActionType(YamlTree node, Path file, String sourceFile) {
    checkKeys(
        node,
        file,
        Set.of(
            "id",
            "name",
            "target",
            "targetKey",
            "riskLevel",
            "summary",
            "request",
            "validation",
            "authorization",
            "effects",
            "outcome",
            "audit",
            "auditLogFields"));
    String riskLevel = requiredString(node, file, "riskLevel");
    if (!ActionTypeDef.ALLOWED_RISK_LEVELS.contains(riskLevel)) {
      throw new LoadException(
          file.toString(),
          node.lineOf("riskLevel"),
          "风险等级非法: " + riskLevel + "，允许值 " + ActionTypeDef.ALLOWED_RISK_LEVELS);
    }

    RequestDef request = null;
    YamlTree requestNode = node.get("request");
    if (requestNode != null) {
      checkKeys(requestNode, file, Set.of("properties"));
      List<PropertyDef> props = new ArrayList<>();
      YamlTree propList = requestNode.get("properties");
      if (propList != null) {
        if (!propList.isSeq()) {
          throw new LoadException(
              file.toString(), requestNode.lineOf("properties"), "request.properties 必须是列表");
        }
        for (YamlTree item : propList.items()) {
          props.add(readProperty(item, file, sourceFile));
        }
      }
      request = new RequestDef(props);
    }

    List<RuleDef> validation = new ArrayList<>();
    YamlTree validationNode = node.get("validation");
    if (validationNode != null) {
      if (validationNode.isSeq()) {
        for (YamlTree item : validationNode.items()) {
          validation.add(readRule(item, file));
        }
      } else {
        checkKeys(validationNode, file, Set.of("rules"));
        YamlTree rules = validationNode.get("rules");
        if (rules != null) {
          if (!rules.isSeq()) {
            throw new LoadException(
                file.toString(), validationNode.lineOf("rules"), "validation.rules 必须是列表");
          }
          for (YamlTree item : rules.items()) {
            validation.add(readRule(item, file));
          }
        }
      }
    }

    AuthorizationDef authorization = null;
    YamlTree authNode = node.get("authorization");
    if (authNode != null) {
      checkKeys(authNode, file, Set.of("allow", "deny", "requireApproval"));
      authorization =
          new AuthorizationDef(
              readStringList(authNode, file, "allow"),
              readStringList(authNode, file, "deny"),
              readBoolean(authNode, file, "requireApproval"));
    }

    EffectDef effects = null;
    YamlTree effectsNode = node.get("effects");
    if (effectsNode != null) {
      checkKeys(effectsNode, file, Set.of("update", "create", "links"));
      UpdateEffect update = null;
      YamlTree updateNode = effectsNode.get("update");
      if (updateNode != null) {
        checkKeys(updateNode, file, Set.of("object", "set"));
        update =
            new UpdateEffect(
                requiredString(updateNode, file, "object"),
                readValueExprMap(updateNode, file, "set"));
      }
      List<CreateEffect> creates = new ArrayList<>();
      YamlTree createNode = effectsNode.get("create");
      if (createNode != null) {
        if (!createNode.isSeq()) {
          throw new LoadException(
              file.toString(), effectsNode.lineOf("create"), "effects.create 必须是列表");
        }
        for (YamlTree item : createNode.items()) {
          checkKeys(item, file, Set.of("object", "set", "links"));
          creates.add(
              new CreateEffect(
                  requiredString(item, file, "object"),
                  readValueExprMap(item, file, "set"),
                  readLinkEffects(item, file, "links")));
        }
      }
      List<LinkEffect> links = readLinkEffects(effectsNode, file, "links");
      effects = new EffectDef(update, creates, links);
    }

    OutcomeDef outcome = null;
    YamlTree outcomeNode = node.get("outcome");
    if (outcomeNode != null) {
      checkKeys(outcomeNode, file, Set.of("field", "outcomes"));
      List<OutcomeBranch> branches = new ArrayList<>();
      YamlTree branchList = outcomeNode.get("outcomes");
      if (branchList != null) {
        if (!branchList.isSeq()) {
          throw new LoadException(
              file.toString(), outcomeNode.lineOf("outcomes"), "outcome.outcomes 必须是列表");
        }
        for (YamlTree item : branchList.items()) {
          branches.add(readOutcomeBranch(item, file));
        }
      }
      outcome = new OutcomeDef(requiredString(outcomeNode, file, "field"), branches);
    }

    // audit.logFields 与顶层 auditLogFields 是同一条通道的两种写法，同时出现会导致审计字段重复。
    YamlTree auditNode = node.get("audit");
    YamlTree topLevelAudit = node.get("auditLogFields");
    if (auditNode != null && topLevelAudit != null) {
      throw new LoadException(
          file.toString(),
          node.lineOf("auditLogFields"),
          "audit.logFields 与顶层 auditLogFields 不能同时声明");
    }
    List<String> auditLogFields = new ArrayList<>();
    if (auditNode != null) {
      checkKeys(auditNode, file, Set.of("logFields"));
      auditLogFields.addAll(readStringList(auditNode, file, "logFields"));
    } else if (topLevelAudit != null) {
      auditLogFields.addAll(readStringList(node, file, "auditLogFields"));
    }

    return new ActionTypeDef(
        requiredString(node, file, "id"),
        optionalString(node, file, "name"),
        requiredString(node, file, "target"),
        optionalString(node, file, "targetKey"),
        riskLevel,
        optionalString(node, file, "summary"),
        request,
        validation,
        authorization,
        effects,
        outcome,
        auditLogFields,
        sourceFile);
  }

  private RuleDef readRule(YamlTree node, Path file) {
    checkKeys(node, file, Set.of("expr", "message"));
    return new RuleDef(requiredString(node, file, "expr"), optionalString(node, file, "message"));
  }

  private OutcomeBranch readOutcomeBranch(YamlTree node, Path file) {
    checkKeys(node, file, Set.of("when", "then"));
    ConditionDef when = null;
    YamlTree whenNode = node.get("when");
    if (whenNode != null) {
      when = readCondition(whenNode, file);
    }
    List<PendingActionDef> pendingActions = new ArrayList<>();
    List<RequiredApprovalDef> requiredApproval = new ArrayList<>();
    List<EventDef> events = new ArrayList<>();
    YamlTree then = node.get("then");
    if (then != null) {
      checkKeys(then, file, Set.of("pendingActions", "requiredApproval", "events"));
      YamlTree pending = then.get("pendingActions");
      if (pending != null) {
        if (!pending.isSeq()) {
          throw new LoadException(
              file.toString(), then.lineOf("pendingActions"), "pendingActions 必须是列表");
        }
        for (YamlTree item : pending.items()) {
          checkKeys(item, file, Set.of("action", "params"));
          pendingActions.add(
              new PendingActionDef(
                  requiredString(item, file, "action"), readValueExprMap(item, file, "params")));
        }
      }
      YamlTree approval = then.get("requiredApproval");
      if (approval != null) {
        if (!approval.isSeq()) {
          throw new LoadException(
              file.toString(), then.lineOf("requiredApproval"), "requiredApproval 必须是列表");
        }
        for (YamlTree item : approval.items()) {
          checkKeys(item, file, Set.of("action", "params"));
          requiredApproval.add(
              new RequiredApprovalDef(
                  requiredString(item, file, "action"), readValueExprMap(item, file, "params")));
        }
      }
      YamlTree eventList = then.get("events");
      if (eventList != null) {
        if (!eventList.isSeq()) {
          throw new LoadException(file.toString(), then.lineOf("events"), "events 必须是列表");
        }
        for (YamlTree item : eventList.items()) {
          checkKeys(item, file, Set.of("type", "payload"));
          events.add(
              new EventDef(
                  requiredString(item, file, "type"), readValueExprMap(item, file, "payload")));
        }
      }
    }
    return new OutcomeBranch(when, pendingActions, requiredApproval, events);
  }

  private ConditionDef readCondition(YamlTree node, Path file) {
    checkKeys(node, file, Set.of("equals", "notEquals", "in", "exists"));
    if (node.has("equals")) {
      return new ConditionDef("equals", node.get("equals").value());
    }
    if (node.has("notEquals")) {
      return new ConditionDef("notEquals", node.get("notEquals").value());
    }
    if (node.has("in")) {
      List<Object> values = new ArrayList<>();
      YamlTree in = node.get("in");
      if (in.isSeq()) {
        for (YamlTree item : in.items()) {
          values.add(item.value());
        }
      } else {
        values.add(in.value());
      }
      return new ConditionDef("in", values);
    }
    if (node.has("exists")) {
      return new ConditionDef("exists", node.get("exists").value());
    }
    throw new LoadException(file.toString(), node.line(), "分支条件缺少操作符");
  }

  private List<LinkEffect> readLinkEffects(YamlTree node, Path file, String key) {
    List<LinkEffect> links = new ArrayList<>();
    YamlTree list = node.get(key);
    if (list == null) {
      return links;
    }
    if (!list.isSeq()) {
      throw new LoadException(file.toString(), node.lineOf(key), key + " 必须是列表");
    }
    for (YamlTree item : list.items()) {
      checkKeys(item, file, Set.of("link", "target"));
      YamlTree target = item.get("target");
      if (target == null) {
        throw new LoadException(file.toString(), item.lineOf("link"), "缺少必填字段 target");
      }
      links.add(new LinkEffect(requiredString(item, file, "link"), readValueExpr(target, file)));
    }
    return links;
  }

  private FunctionDef readFunction(YamlTree node, Path file, String sourceFile) {
    checkKeys(node, file, Set.of("id", "name", "kind", "inputs", "implementation", "language", "ref"));
    String kind = requiredString(node, file, "kind");
    if (!FunctionDef.ALLOWED_KINDS.contains(kind)) {
      throw new LoadException(
          file.toString(),
          node.lineOf("kind"),
          "Function kind 非法: " + kind + "，允许值 " + FunctionDef.ALLOWED_KINDS);
    }
    List<FunctionParam> inputs = new ArrayList<>();
    YamlTree inputList = node.get("inputs");
    if (inputList != null) {
      if (!inputList.isSeq()) {
        throw new LoadException(file.toString(), node.lineOf("inputs"), "inputs 必须是列表");
      }
      for (YamlTree item : inputList.items()) {
        checkKeys(item, file, Set.of("name", "type", "default", "defaultValue"));
        Object defaultValue = optionalValue(item, file, "default");
        if (defaultValue == null) {
          defaultValue = optionalValue(item, file, "defaultValue");
        }
        inputs.add(
            new FunctionParam(
                requiredString(item, file, "name"), optionalString(item, file, "type"), defaultValue));
      }
    }
    String language = optionalString(node, file, "language");
    String ref = optionalString(node, file, "ref");
    YamlTree impl = node.get("implementation");
    if (impl != null) {
      checkKeys(impl, file, Set.of("language", "ref"));
      if (language == null) {
        language = optionalString(impl, file, "language");
      }
      if (ref == null) {
        ref = optionalString(impl, file, "ref");
      }
    }
    return new FunctionDef(
        requiredString(node, file, "id"),
        optionalString(node, file, "name"),
        kind,
        inputs,
        language,
        ref,
        sourceFile);
  }

  private RoleDef readRole(YamlTree node, Path file, String sourceFile) {
    checkKeys(node, file, Set.of("id", "name", "iamRole", "internal", "permissions"));
    return new RoleDef(
        requiredString(node, file, "id"),
        optionalString(node, file, "name"),
        optionalString(node, file, "iamRole"),
        readBoolean(node, file, "internal"),
        readStringList(node, file, "permissions"),
        sourceFile);
  }

  // ------------------------------------------------------------------
  // 值表达式
  // ------------------------------------------------------------------

  private Map<String, ValueExpr> readValueExprMap(YamlTree node, Path file, String key) {
    Map<String, ValueExpr> result = new LinkedHashMap<>();
    YamlTree map = node.get(key);
    if (map == null) {
      return result;
    }
    if (!map.isMap()) {
      throw new LoadException(file.toString(), node.lineOf(key), key + " 必须是映射");
    }
    for (YamlTree.Entry entry : map.entries()) {
      result.put(entry.key(), readValueExpr(entry.value(), file));
    }
    return result;
  }

  /**
   * 解析值表达式。
   *
   * <p>{@code {const: V}} → {@code CONST} + {@code literal=V}（保留 YAML 原始标量类型）；
   * {@code {from: request.x}} → {@code REQUEST} + {@code path=x}（按前缀分派）。
   *
   * <p><b>{@code params}</b>：只对 {@code FN} 来源有意义（其它来源声明了要报错），
   * 每个参数的值递归调用本方法解析为一个嵌套的值表达式。
   */
  private ValueExpr readValueExpr(YamlTree node, Path file) {
    if (node == null) {
      throw new LoadException(file.toString(), 0, "缺少必填的值表达式");
    }
    if (!node.isMap()) {
      throw new LoadException(file.toString(), node.line(), "值表达式必须是映射");
    }
    checkKeys(node, file, Set.of("from", "const", "transform", "params"));
    String transform = optionalString(node, file, "transform");
    YamlTree constNode = node.get("const");
    YamlTree fromNode = node.get("from");
    if (constNode != null && fromNode != null) {
      throw new LoadException(file.toString(), node.line(), "值表达式不能同时声明 const 与 from");
    }
    if (constNode != null) {
      requireNoParams(node, file, ValueSource.CONST);
      return new ValueExpr(ValueSource.CONST, null, constNode.value(), transform, Map.of());
    }
    if (fromNode == null) {
      throw new LoadException(file.toString(), node.line(), "值表达式必须声明 const 或 from");
    }
    String raw = fromNode.scalar();
    ValueSource source;
    String path;
    if (raw.startsWith("request.")) {
      source = ValueSource.REQUEST;
      path = raw.substring("request.".length());
    } else if (raw.startsWith("target.")) {
      source = ValueSource.TARGET;
      path = raw.substring("target.".length());
    } else if (raw.startsWith("context.")) {
      source = ValueSource.CONTEXT;
      path = raw.substring("context.".length());
    } else if (raw.startsWith("fn.")) {
      source = ValueSource.FN;
      path = raw.substring("fn.".length());
    } else {
      throw new LoadException(
          file.toString(),
          fromNode.line(),
          "值表达式来源前缀非法: " + raw + "，允许 request./target./context./fn.");
    }
    if (path.isEmpty()) {
      throw new LoadException(file.toString(), fromNode.line(), "值表达式路径为空: " + raw);
    }
    if (source != ValueSource.FN) {
      requireNoParams(node, file, source);
      return new ValueExpr(source, path, null, transform, Map.of());
    }
    return new ValueExpr(source, path, null, transform, readParams(node, file));
  }

  /**
   * 非 {@code FN} 来源声明了 {@code params} ⇒ 报错。
   *
   * <p><b>不静默忽略</b>：参数只对函数来源有意义，若在常量 / 入参 / 目标 / 上下文来源上写了
   * {@code params}，那一定是本体作者以为它会生效 —— 静默忽略会让求值结果与作者预期不一致，
   * 且问题要到运行时才暴露。
   *
   * <p>判据是<b>键是否出现</b>（而不是值是否为 null）—— {@code params:} 写了个空值同样是
   * 「声明了 params」，同样报错。
   */
  private void requireNoParams(YamlTree node, Path file, ValueSource source) {
    if (hasKey(node, "params")) {
      throw new LoadException(
          file.toString(),
          node.lineOf("params"),
          "params 只允许在 fn. 来源的值表达式上声明，当前来源为 " + source);
    }
  }

  /**
   * 读取 {@code params} 映射。
   *
   * <p>每个参数的值递归解析为一个嵌套的值表达式（因此参数本身也能是 {@code {from: target.x}}）。
   * 参数名保持 YAML 声明顺序。
   */
  private Map<String, ValueExpr> readParams(YamlTree node, Path file) {
    if (!hasKey(node, "params")) {
      return Map.of();
    }
    YamlTree paramsNode = node.get("params");
    if (paramsNode == null || !paramsNode.isMap()) {
      throw new LoadException(file.toString(), node.lineOf("params"), "params 必须是映射");
    }
    Map<String, ValueExpr> params = new LinkedHashMap<>();
    for (YamlTree.Entry entry : paramsNode.entries()) {
      params.put(entry.key(), readValueExpr(entry.value(), file));
    }
    return params;
  }

  /** 映射里是否出现某个键（区别于「键存在但值为 null」）。 */
  private static boolean hasKey(YamlTree node, String key) {
    for (YamlTree.Entry entry : node.entries()) {
      if (entry.key().equals(key)) {
        return true;
      }
    }
    return false;
  }

  // ------------------------------------------------------------------
  // 冻结参考
  // ------------------------------------------------------------------

  private MdmObjectTypes loadMdm(Path file) {
    YamlTree root = YamlTree.parse(file);
    if (root == null || !root.isMap()) {
      throw new LoadException(file.toString(), 1, "mdm-object-types.yaml 必须是映射");
    }
    checkKeys(root, file, MDM_ROOT_KEYS);
    List<MdmObjectType> types = new ArrayList<>();
    YamlTree list = root.get("objectTypes");
    if (list != null) {
      if (!list.isSeq()) {
        throw new LoadException(file.toString(), root.lineOf("objectTypes"), "objectTypes 必须是列表");
      }
      for (YamlTree item : list.items()) {
        checkKeys(
            item,
            file,
            Set.of("id", "name", "domain", "identityKeys", "relationWhitelist", "extension",
                "extensionRef"));
        List<RelationEntry> whitelist = new ArrayList<>();
        YamlTree rel = item.get("relationWhitelist");
        if (rel != null) {
          if (!rel.isSeq()) {
            throw new LoadException(
                file.toString(), item.lineOf("relationWhitelist"), "relationWhitelist 必须是列表");
          }
          for (YamlTree entry : rel.items()) {
            checkKeys(entry, file, Set.of("link", "target"));
            whitelist.add(
                new RelationEntry(
                    requiredString(entry, file, "link"), requiredString(entry, file, "target")));
          }
        }
        types.add(
            new MdmObjectType(
                requiredString(item, file, "id"),
                optionalString(item, file, "name"),
                optionalString(item, file, "domain"),
                requiredStringList(item, file, "identityKeys"),
                whitelist,
                readBoolean(item, file, "extension"),
                optionalString(item, file, "extensionRef")));
      }
    }
    return new MdmObjectTypes(types, optionalString(root, file, "domainProduct"));
  }

  private EventCatalog loadEvents(Path file) {
    YamlTree root = YamlTree.parse(file);
    if (root == null || !root.isMap()) {
      throw new LoadException(file.toString(), 1, "event-catalog.yaml 必须是映射");
    }
    checkKeys(root, file, EVENT_ROOT_KEYS);
    List<CatalogEvent> frozen = new ArrayList<>();
    List<PendingEvent> pending = new ArrayList<>();
    YamlTree frozenList = root.get("frozen");
    if (frozenList != null) {
      if (!frozenList.isSeq()) {
        throw new LoadException(file.toString(), root.lineOf("frozen"), "frozen 必须是列表");
      }
      for (YamlTree item : frozenList.items()) {
        checkKeys(item, file, Set.of("eventType", "producer", "consumers", "payloadSchema"));
        frozen.add(
            new CatalogEvent(
                requiredString(item, file, "eventType"),
                requiredString(item, file, "producer"),
                readStringList(item, file, "consumers"),
                optionalString(item, file, "payloadSchema")));
      }
    }
    YamlTree pendingList = root.get("pendingAddition");
    if (pendingList != null) {
      if (!pendingList.isSeq()) {
        throw new LoadException(file.toString(), root.lineOf("pendingAddition"), "pendingAddition 必须是列表");
      }
      for (YamlTree item : pendingList.items()) {
        checkKeys(
            item, file, Set.of("eventType", "reason", "proposedProducer", "proposedConsumers"));
        pending.add(
            new PendingEvent(
                requiredString(item, file, "eventType"),
                requiredString(item, file, "reason"),
                requiredString(item, file, "proposedProducer"),
                readStringList(item, file, "proposedConsumers")));
      }
    }
    return new EventCatalog(frozen, pending, optionalString(root, file, "domainProduct"));
  }

  private IamRoles loadIam(Path file) {
    YamlTree root = YamlTree.parse(file);
    if (root == null || !root.isMap()) {
      throw new LoadException(file.toString(), 1, "iam-roles.yaml 必须是映射");
    }
    checkKeys(root, file, IAM_ROOT_KEYS);
    List<IamRole> roles = new ArrayList<>();
    List<InternalIdentity> internalIdentities = new ArrayList<>();
    YamlTree roleList = root.get("iamRoles");
    if (roleList != null) {
      if (!roleList.isSeq()) {
        throw new LoadException(file.toString(), root.lineOf("iamRoles"), "iamRoles 必须是列表");
      }
      for (YamlTree item : roleList.items()) {
        checkKeys(item, file, Set.of("id", "name", "description"));
        roles.add(
            new IamRole(
                requiredString(item, file, "id"),
                optionalString(item, file, "name"),
                optionalString(item, file, "description")));
      }
    }
    YamlTree internalList = root.get("internalIdentities");
    if (internalList != null) {
      if (!internalList.isSeq()) {
        throw new LoadException(
            file.toString(), root.lineOf("internalIdentities"), "internalIdentities 必须是列表");
      }
      for (YamlTree item : internalList.items()) {
        checkKeys(item, file, Set.of("id", "description"));
        internalIdentities.add(
            new InternalIdentity(
                requiredString(item, file, "id"), optionalString(item, file, "description")));
      }
    }
    return new IamRoles(
        roles,
        optionalString(root, file, "scopeNaming"),
        optionalString(root, file, "dataScopeDefault"),
        internalIdentities,
        optionalString(root, file, "domainProduct"));
  }

  // ------------------------------------------------------------------
  // 基础工具
  // ------------------------------------------------------------------

  /** 未知字段检查：键不在允许集合中且不是注释字段时抛 {@link LoadException}。 */
  private void checkKeys(YamlTree node, Path file, Set<String> allowed) {
    for (YamlTree.Entry entry : node.entries()) {
      String key = entry.key();
      if (allowed.contains(key) || ANNOTATION_KEYS.contains(key)) {
        continue;
      }
      throw LoadException.unknownField(file.toAbsolutePath().normalize().toString(), entry.keyLine(), key);
    }
  }

  private String requiredString(YamlTree node, Path file, String key) {
    YamlTree value = node.get(key);
    if (value == null || value.kind() != YamlTree.Kind.SCALAR) {
      throw new LoadException(
          file.toAbsolutePath().normalize().toString(), node.lineOf(key), "缺少必填字段 " + key);
    }
    return value.scalar();
  }

  private String optionalString(YamlTree node, Path file, String key) {
    YamlTree value = node.get(key);
    if (value == null) {
      return null;
    }
    if (value.kind() != YamlTree.Kind.SCALAR) {
      throw new LoadException(
          file.toAbsolutePath().normalize().toString(), node.lineOf(key), "字段 " + key + " 必须是标量");
    }
    return value.scalar();
  }

  /** 读取强类型标量值（保留 Integer / Double / Boolean / String 的区分）。 */
  private Object optionalValue(YamlTree node, Path file, String key) {
    YamlTree value = node.get(key);
    if (value == null) {
      return null;
    }
    if (value.kind() != YamlTree.Kind.SCALAR) {
      throw new LoadException(
          file.toAbsolutePath().normalize().toString(), node.lineOf(key), "字段 " + key + " 必须是标量");
    }
    return value.value();
  }

  private boolean readBoolean(YamlTree node, Path file, String key) {
    YamlTree value = node.get(key);
    if (value == null) {
      return false;
    }
    String raw = value.scalar();
    if ("true".equalsIgnoreCase(raw)) {
      return true;
    }
    if ("false".equalsIgnoreCase(raw)) {
      return false;
    }
    throw new LoadException(
        file.toAbsolutePath().normalize().toString(),
        node.lineOf(key),
        "字段 " + key + " 必须是布尔值，实际为: " + raw);
  }

  private List<String> readStringList(YamlTree node, Path file, String key) {
    List<String> result = new ArrayList<>();
    YamlTree value = node.get(key);
    if (value == null) {
      return result;
    }
    if (!value.isSeq()) {
      throw new LoadException(
          file.toAbsolutePath().normalize().toString(), node.lineOf(key), "字段 " + key + " 必须是列表");
    }
    for (YamlTree item : value.items()) {
      result.add(item.scalar());
    }
    return result;
  }

  /** 必填的字符串列表：键缺失或非列表时报错（避免拼写错误被静默读成空列表）。 */
  private List<String> requiredStringList(YamlTree node, Path file, String key) {
    YamlTree value = node.get(key);
    if (value == null) {
      throw new LoadException(
          file.toAbsolutePath().normalize().toString(), node.lineOf(key), "缺少必填字段 " + key);
    }
    if (!value.isSeq()) {
      throw new LoadException(
          file.toAbsolutePath().normalize().toString(), node.lineOf(key), "字段 " + key + " 必须是列表");
    }
    List<String> result = new ArrayList<>();
    for (YamlTree item : value.items()) {
      result.add(item.scalar());
    }
    return result;
  }

  /**
   * 计算定义文件相对本体根目录的路径（POSIX 分隔符）。
   *
   * <p>用于生成物的溯源标记（Task 4.4「每个生成文件头写入源 YAML 路径」），
   * 因此必须稳定且与机器无关 —— 用相对路径而不是绝对路径。
   */
  private String relativeSource(Path ontologyRoot, Path file) {
    Path root = ontologyRoot.toAbsolutePath().normalize();
    Path target = file.toAbsolutePath().normalize();
    if (target.startsWith(root)) {
      return toPosix(root.relativize(target));
    }
    return toPosix(target);
  }

  private static String toPosix(Path path) {
    return path.toString().replace('\\', '/');
  }

  /** 把「定义 → 源文件相对路径」转成「定义 → 源文件绝对路径」，供 {@link OntologySources} 使用。 */
  private Map<String, Path> toPathMap(Map<String, ? extends Object> definitions, Path root) {
    Map<String, Path> result = new LinkedHashMap<>();
    definitions.forEach(
        (id, def) -> {
          String source = sourceFileOf(def);
          if (source == null) {
            return;
          }
          Path path = root.resolve(source).normalize();
          result.put(id, path.toAbsolutePath().normalize());
        });
    return result;
  }

  /** 角色是列表而非映射，需要单独构造「角色 id → 源文件」的映射。 */
  private Map<String, Path> rolesToPathMap(List<RoleDef> roles, Path root) {
    Map<String, Path> result = new LinkedHashMap<>();
    for (RoleDef role : roles) {
      if (role.sourceFile() == null) {
        continue;
      }
      result.put(role.id(), root.resolve(role.sourceFile()).toAbsolutePath().normalize());
    }
    return result;
  }

  private static String sourceFileOf(Object def) {
    if (def instanceof ObjectTypeDef v) {
      return v.sourceFile();
    }
    if (def instanceof LinkTypeDef v) {
      return v.sourceFile();
    }
    if (def instanceof ActionTypeDef v) {
      return v.sourceFile();
    }
    if (def instanceof FunctionDef v) {
      return v.sourceFile();
    }
    if (def instanceof PropertyDef v) {
      return v.sourceFile();
    }
    if (def instanceof RoleDef v) {
      return v.sourceFile();
    }
    return null;
  }
}
