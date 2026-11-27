package com.example.border.ontology.validator;

import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.ConditionDef;
import com.example.border.ontology.model.EventDef;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.reference.CatalogEvent;
import com.example.border.ontology.reference.MdmObjectType;
import com.example.border.ontology.reference.PendingEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 与既有平台契约的<b>一致性</b>校验器。
 *
 * <p><b>与 {@link OntologyValidator} 的分工</b>：{@code OntologyValidator} 校验<b>本体内部</b>的自洽性
 * （引用完整性、基数、状态机、权限）；本类校验<b>本体 vs 冻结参考</b>的一致性 ——
   * 本体声明的对象类型、关系、产出事件是否与既有平台的 MDM 表 / 关系白名单 / 事件目录对得上。
 * 两者互补，不重复：任何一方单独通过都不能推出另一方通过。
 *
 * <p><b>单向性</b>：一致性是<b>单向</b>的 —— 本体声明的每个对象类型与关系都必须在冻结参考内找得到；
 * 但<b>冻结参考中存在而本体未声明的条目不构成失败</b>。冻结参考是源文档 §9.2 的全量提取
 * （21 条关系白名单），本体只需声明闭环所需的那几条（7 条）。
 *
 * <p><b>行号定位</b>：复用 {@link SourceLines}（与 {@code OntologyValidator} 同一套定位机制），
 * 定位不到时使用哨兵值 {@link ValidationError#UNKNOWN_LINE}（0），<b>不伪造行号</b>。
 *
 * <p><b>内部错误</b>：检查段之间互相隔离（见 {@link CheckIsolation}）——
 * 某段崩溃被记为一条失败项，其文件位置使用哨兵值 {@link ValidationError#INTERNAL_FILE}，
 * 它<b>不是路径</b>；按文件分组时必须先识别该哨兵（见 {@link #errorsByFile}）。
 *
 * <p><b>线程安全</b>：本类<b>无状态</b>。每次 {@link #validate} 调用都在独立的 {@link Checker} 里进行，
 * 错误集、告警集与源文件缓存都是该次调用的局部数据 —— 同一个校验器实例可被并发使用。
 */
public final class ReferenceConsistencyValidator {

  public ReferenceConsistencyValidator() {}

  /**
   * 校验本体与冻结参考的一致性。
   *
   * @param ontology 待校验的本体快照
   * @param ontologyDir 本体根目录（用于解析扩展类变更单的引用路径与定位源文件；可为 {@code null}）
   * @return 聚合了全部失败项与提示的校验结果
   */
  public ValidationResult validate(Ontology ontology, Path ontologyDir) {
    return new Checker(ontology, ontologyDir).run();
  }

  /**
   * 按源文件分组失败项。
   *
   * <p><b>哨兵值必须先识别</b>：{@link ValidationError#INTERNAL_FILE} 表示「无法归属到具体源文件」
   * 的失败项（校验器内部异常）—— 它<b>不是路径</b>。本方法把它单独归入
   * {@link ValidationError#INTERNAL_FILE} 这一组，使它<b>不会混进某个真实文件的错误列表</b>，
   * 让使用者误以为那个文件有问题。
   *
   * <p>同理，组内失败项的行号可能为 {@link ValidationError#UNKNOWN_LINE}（0），
   * 表示「无法定位到具体行」而非「第 0 行」。
   *
   * @param result 校验结果
   * @return 以文件（相对本体根目录的 POSIX 路径，或内部哨兵）为键的分组，保持首次出现顺序
   */
  public static Map<String, List<ValidationError>> errorsByFile(ValidationResult result) {
    Map<String, List<ValidationError>> grouped = new LinkedHashMap<>();
    for (ValidationError error : result.errors()) {
      grouped.computeIfAbsent(error.file(), key -> new ArrayList<>()).add(error);
    }
    for (Map.Entry<String, List<ValidationError>> entry : grouped.entrySet()) {
      entry.setValue(List.copyOf(entry.getValue()));
    }
    return Collections.unmodifiableMap(grouped);
  }

  /**
   * 单次校验的执行体。
   *
   * <p>错误集、告警集与源文件缓存都是<b>本次调用独占</b>的局部数据 ——
   * 校验器因此无状态、可并发复用。
   */
  private static final class Checker {

    private final Ontology ontology;
    private final Path ontologyDir;
    private final List<ValidationError> errors = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final Map<Path, SourceLines> sourceCache = new HashMap<>();

    /** MDM 对象类型表按 id 建立的索引。 */
    private final Map<String, MdmObjectType> mdmById;

    /** 关系白名单索引：source 对象 → link id → 该 link 允许的 target 集合。 */
    private final Map<String, Map<String, List<String>>> whitelistBySource;

    /** 冻结事件目录按事件类型建立的索引。 */
    private final Map<String, CatalogEvent> frozenByType;

    /** 待新增申请区按事件类型建立的索引。 */
    private final Map<String, PendingEvent> pendingByType;

    /** 本域产品标识（取自事件目录的 {@code domainProduct}；缺失时回落到 MDM 表的同名字段）。 */
    private final String domainProduct;

    Checker(Ontology ontology, Path ontologyDir) {
      this.ontology = ontology;
      this.ontologyDir = ontologyDir == null ? null : ontologyDir.toAbsolutePath().normalize();
      this.mdmById = indexMdm(ontology);
      this.whitelistBySource = indexWhitelist(ontology);
      this.frozenByType = indexFrozen(ontology);
      this.pendingByType = indexPending(ontology);
      this.domainProduct = resolveDomainProduct(ontology);
    }

    ValidationResult run() {
      runIsolated("objectTypes", this::checkObjectTypes);
      runIsolated("linkTypes", this::checkLinkTypes);
      runIsolated("actionTypes", this::checkActionTypes);
      return new ValidationResult(List.copyOf(errors), List.copyOf(warnings));
    }

    private void runIsolated(String section, Runnable check) {
      CheckIsolation.run(section, check, errors::add);
    }

    // ----------------------------------------------------------------
    // Object Type：MDM 表一致性
    // ----------------------------------------------------------------

    private void checkObjectTypes() {
      for (ObjectTypeDef objectType : ontology.objectTypes().values()) {
        String id = objectType.id();
        MdmObjectType mdm = mdmById.get(id);
        if (mdm == null) {
          error(
              id,
              objectType.sourceFile(),
              SourceLines.Anchor.keyAndValue("id", id),
              "对象类型 "
                  + id
                  + " 不在冻结参考的 MDM 对象类型表中；新增对象类型需走 MDM 扩展变更单，"
                  + "并回写源文档 §9.2 的对象类型表",
              "为 "
                  + id
                  + " 编写 MDM 扩展变更单并先在冻结参考的 MDM 表中登记，再在本体中声明");
          continue;
        }
        checkIdentityKeys(id, objectType, mdm);
        checkExtension(id, objectType, mdm);
      }
    }

    /**
     * {@code identityKeys} 须与 MDM 冻结参考完全一致。
     *
     * <p>比较<b>忽略顺序</b>：身份键是一个集合（多键组合），声明顺序不同不构成契约不一致；
     * 但两个实际值都必须出现在 reason 里，让使用者一眼看出差在哪。
     */
    private void checkIdentityKeys(String id, ObjectTypeDef objectType, MdmObjectType mdm) {
      Set<String> declared = new LinkedHashSet<>(objectType.identityKeys());
      Set<String> expected = new LinkedHashSet<>(mdm.identityKeys());
      if (declared.equals(expected)) {
        return;
      }
      error(
          id,
          objectType.sourceFile(),
          SourceLines.Anchor.keyOnly("identityKeys"),
          "对象类型 "
              + id
              + " 的 identityKeys 与冻结参考的 MDM 表不一致：本体声明 "
              + objectType.identityKeys()
              + "，MDM 表为 "
              + mdm.identityKeys(),
          "把 identityKeys 改为与 MDM 表一致（"
              + mdm.identityKeys()
              + "），或走 MDM 变更单修正冻结参考");
    }

    /**
     * 扩展类须有变更单引用，且被引用的文件<b>真实存在</b>。
     *
     * <p>「扩展类」的判定依据是两处的<b>或</b>：本体声明了 {@code extension: true}，
     * 或冻结参考的 MDM 表把它登记为 {@code extension: true} ——
     * 后者说明它<b>本来就是一个</b>扩展类，本体却没给出变更单引用同样是不一致。
     *
     * <p>变更单是「本体引用了外部文档」的契约 —— 引用一个不存在的文件，
     * 等于让评审流程指向一份没人能打开的材料。
     */
    private void checkExtension(String id, ObjectTypeDef objectType, MdmObjectType mdm) {
      if (!objectType.extension() && !mdm.extension()) {
        return;
      }
      String ref = objectType.extensionRef();
      if (ref == null || ref.isBlank()) {
        error(
            id,
            objectType.sourceFile(),
            SourceLines.Anchor.keyOnly("extensionRef"),
            "扩展类 " + id + " 声明了 extension: true 但没有 extensionRef（变更单引用）",
            "补上 extensionRef，指向该扩展类的 MDM 变更单");
        return;
      }
      if (extensionRefExists(ref)) {
        return;
      }
      error(
          id,
          objectType.sourceFile(),
          SourceLines.Anchor.keyAndValue("extensionRef", ref),
          "扩展类 " + id + " 的 extensionRef 指向的文件不存在：" + ref,
          "创建变更单文件 " + ref + "，或把 extensionRef 改为已存在的变更单路径");
    }

    /**
     * 变更单文件是否存在。
     *
     * <p>解析基准有两个：本体根目录本身，以及本体根目录的<b>上级目录</b>（项目根）——
     * 变更单通常与本体目录平级放在项目的 {@code docs/} 下。
     */
    private boolean extensionRefExists(String ref) {
      if (ontologyDir == null) {
        return false;
      }
      if (Files.isRegularFile(ontologyDir.resolve(ref).normalize())) {
        return true;
      }
      Path parent = ontologyDir.getParent();
      return parent != null && Files.isRegularFile(parent.resolve(ref).normalize());
    }

    // ----------------------------------------------------------------
    // Link：关系白名单一致性
    // ----------------------------------------------------------------

    /**
     * 本体声明的每个关系，其 {@code (id, source, target)} 三元组都必须在源对象的白名单内。
     *
     * <p><b>单向</b>：白名单里有而本体没声明的关系不构成失败。
     */
    private void checkLinkTypes() {
      for (LinkTypeDef linkType : ontology.linkTypes().values()) {
        String id = linkType.id();
        String sourceFile = linkType.sourceFile();
        String source = linkType.source();
        String target = linkType.target();

        if (!mdmById.containsKey(source)) {
          error(
              id,
              sourceFile,
              SourceLines.Anchor.keyAndValue("source", source),
              "关系 "
                  + id
                  + " 的 source 对象类型 "
                  + source
                  + " 不在冻结参考的 MDM 对象类型表中，无法核对其关系白名单",
              "先把 " + source + " 登记进 MDM 表，或改用已登记的对象类型作为 source");
          continue;
        }

        List<String> allowedTargets = allowedTargets(source, id);
        if (allowedTargets == null) {
          error(
              id,
              sourceFile,
              SourceLines.Anchor.keyAndValue("id", id),
              "关系 "
                  + id
                  + " 不在冻结参考中 "
                  + source
                  + " 的关系白名单内（该对象允许的关系为 "
                  + allowedLinks(source)
                  + "）",
              "在冻结参考的关系白名单中为 " + source + " 补上 " + id + " 的条目，或改用白名单内的关系");
          continue;
        }
        if (allowedTargets.contains(target)) {
          continue;
        }
        error(
            id,
            sourceFile,
            SourceLines.Anchor.keyAndValue("target", target),
            "关系 "
                + id
                + " 的 target "
                + target
                + " 与冻结参考的关系白名单不符（"
                + source
                + " → "
                + id
                + " 的合法 target 为 "
                + allowedTargets
                + "）",
            "把 target 改为 "
                + allowedTargets
                + "，或走 MDM 变更单修正冻结参考的关系白名单");
      }
    }

    /**
     * 查白名单：返回该 link 在源对象下允许的 target 列表。
     *
     * @return 允许的 target 列表；{@code null} 表示该 link 压根不在白名单内
     */
    private List<String> allowedTargets(String sourceObject, String link) {
      Map<String, List<String>> links = whitelistBySource.get(sourceObject);
      if (links == null) {
        return null;
      }
      return links.get(link);
    }

    /** 该源对象在白名单中允许的关系 id 列表（用于错误提示）。 */
    private List<String> allowedLinks(String sourceObject) {
      Map<String, List<String>> links = whitelistBySource.get(sourceObject);
      return links == null ? List.of() : List.copyOf(links.keySet());
    }

    // ----------------------------------------------------------------
    // Action：产出事件的一致性与跨域判定
    // ----------------------------------------------------------------

    private void checkActionTypes() {
      for (ActionTypeDef actionType : ontology.actionTypes().values()) {
        String id = actionType.id();
        if (!actionType.hasOutcome()) {
          continue;
        }
        List<OutcomeBranch> branches = actionType.outcome().outcomes();
        for (int index = 0; index < branches.size(); index++) {
          OutcomeBranch branch = branches.get(index);
          for (int eventIndex = 0; eventIndex < branch.events().size(); eventIndex++) {
            checkEvent(id, actionType.sourceFile(), index, eventIndex, branch.events().get(eventIndex));
          }
        }
        checkBranchCoverage(id, actionType, branches);
      }
    }

    /**
     * 产出事件的一致性校验 + 跨域判定。
     *
     * <p>三段判定：
     *
     * <ol>
     *   <li>事件类型既不在冻结目录的 {@code frozen} 区也不在 {@code pendingAddition} 区 ⇒ <b>错误</b>。
     *   <li>事件的唯一生产方（frozen 取 {@code producer}，pendingAddition 取 {@code proposedProducer}）
     *       不等于本域产品 ⇒ <b>错误</b>（他域事件不得由本域 Action 产出）。
     *   <li>事件在 {@code pendingAddition} 区但生产方是本域 ⇒ <b>放行但告警</b> ——
     *       该类型尚未获批，须走 EventHub 变更评审（申请单由
     *       {@link EventChangeRequestGenerator} 产出）。
     * </ol>
     *
     * @param branchIndex 分支下标（{@code outcome.outcomes} 中的序号）
     * @param eventIndex 该分支内的事件下标（{@code then.events} 中的序号）
     */
    private void checkEvent(
        String actionId, String sourceFile, int branchIndex, int eventIndex, EventDef event) {
      String type = event.type();
      CatalogEvent frozen = frozenByType.get(type);
      PendingEvent pending = pendingByType.get(type);

      if (frozen == null && pending == null) {
        // 行号必须落在<b>出问题的那一个事件</b>上：多个分支可能产出<b>同名</b>的事件类型
        // （设计文档 §5.6 的 submitInspectionResult：HIT 与 MISS 都产出 otp.task.completed），
        // 按 Action 作用域定位 `type:` 键会命中第一个分支的行号 —— 那是「精确但错误」的定位，
        // 比诚实的哨兵行号 0 更有害。故按「分支下标 + 分支内事件下标」定位。
        errorInBranchAt(
            actionId,
            sourceFile,
            branchIndex,
            branchEventPath(eventIndex),
            SourceLines.Anchor.keyAndValue("type", type),
            "产出事件 "
                + type
                + " 既不在冻结参考的 EventHub 事件目录中，也不在待新增申请区中",
            "改用事件目录中已冻结的事件类型，或把该类型登记进待新增申请区并走 EventHub 变更评审");
        return;
      }

      String producer = frozen != null ? frozen.producer() : pending.proposedProducer();
      if (!producer.equals(domainProduct)) {
        errorInBranchAt(
            actionId,
            sourceFile,
            branchIndex,
            branchEventPath(eventIndex),
            SourceLines.Anchor.keyAndValue("type", type),
            "产出事件 "
                + type
                + " 由 "
                + producer
                + " 域产出，本域（"
                + domainProduct
                + "）的 Action 不得产出他域事件",
            "改用本域（"
                + domainProduct
                + "）产出的事件类型，或让 "
                + producer
                + " 域自行产出该事件");
        return;
      }

      if (frozen == null) {
        warnings.add(
            "产出事件 "
                + type
                + " 位于冻结参考事件目录的待新增申请区（尚未获批），须走 EventHub 变更评审；"
                + "申请单由 EventChangeRequestGenerator 产出");
      }
    }

    /**
     * 分支内某个事件的定位路径（相对分支节点）。
     *
     * <p>即 {@code then.events[eventIndex]} —— 精确到「哪个分支里的第几个事件」。
     */
    private static List<SourceLines.Step> branchEventPath(int eventIndex) {
      return List.of(
          SourceLines.Step.key("then"), SourceLines.Step.key("events"), SourceLines.Step.index(eventIndex));
    }

    // ----------------------------------------------------------------
    // Action：分支覆盖
    // ----------------------------------------------------------------

    /**
     * 分支覆盖校验：{@code outcome.field} 指向枚举字段时，分支须覆盖该字段的全部枚举取值；
     * 且<b>每个</b>分支的 {@code events} 不得为空。
     *
     * <p>字段解析不出来（非枚举字段、字段不存在）或条件无法枚举（{@code exists} / {@code notEquals}）
     * 时<b>跳过</b>覆盖检查 —— 无法判定不等于失败，不制造假阳性。
     */
    private void checkBranchCoverage(
        String id, ActionTypeDef actionType, List<OutcomeBranch> branches) {
      for (int index = 0; index < branches.size(); index++) {
        OutcomeBranch branch = branches.get(index);
        if (branch.events().isEmpty()) {
          // 行号必须落在<b>出问题的那一个分支</b>里：同一个 Action 的每个分支都有同名的
          // `events:` 键，按 Action 作用域定位会命中第一个分支的行号 —— 那是「精确但错误」的
          // 行号（指向另一个分支），比诚实的哨兵行号 0 更有害。故用分支下标定位。
          errorInBranch(
              id,
              actionType.sourceFile(),
              index,
              "events",
              "Action "
                  + id
                  + " 的分支（when "
                  + describe(branch)
                  + "）的 events 为空：每个分支都必须至少产出一个事件",
              "在该分支的 events 中声明产出的事件，或删掉这个分支");
        }
      }

      List<String> enumValues = enumValuesOfOutcomeField(actionType);
      if (enumValues.isEmpty()) {
        return;
      }
      Set<String> covered = coveredValues(branches);
      if (covered == null) {
        // 条件无法枚举（exists / notEquals）—— 无法判定覆盖率，跳过。
        return;
      }
      List<String> missing = new ArrayList<>();
      for (String value : enumValues) {
        if (!covered.contains(value)) {
          missing.add(value);
        }
      }
      if (missing.isEmpty()) {
        return;
      }
      // 行号锚点 = 未覆盖的那个枚举取值。
      // 该取值的<b>声明处</b>在 request/target 的属性枚举里 —— 但同一个词也可能出现在 Action 的
      // 其它位置（如 effects.set 的 const: MISS）。按 Action 作用域定位会取第一个命中，
      // 那可能是完全无关的一处（「精确但错误」）。故用「值唯一」锚点：
      // 命中多处 ⇒ 放弃定位（哨兵行号 0），绝不取第一个冒充精确位置。
      error(
          id,
          actionType.sourceFile(),
          SourceLines.Anchor.valueOnlyUnique(missing.get(0)),
          "Action "
              + id
              + " 的 outcome.field（"
              + actionType.outcome().field()
              + "）是枚举字段，但分支未覆盖其全部取值；未覆盖的取值为 "
              + missing
              + "（该字段的全部取值为 "
              + enumValues
              + "）",
          "为未覆盖的取值补上分支（when: {equals: <取值>}），或从字段的枚举中移除这些取值");
    }

    /**
     * {@code outcome.field} 指向的枚举字段的全部取值。
     *
     * <p>支持 {@code request.<名>} 与 {@code target.<名>} 两种路径；
     * 解析不到枚举字段时返回空列表（跳过覆盖检查）。
     */
    private List<String> enumValuesOfOutcomeField(ActionTypeDef actionType) {
      String field = actionType.outcome().field();
      if (field == null || field.isBlank()) {
        return List.of();
      }
      int dot = field.indexOf('.');
      String scope = dot < 0 ? "" : field.substring(0, dot);
      String name = dot < 0 ? field : field.substring(dot + 1);
      if (name.isBlank()) {
        return List.of();
      }
      if ("request".equals(scope)) {
        if (!actionType.hasRequest()) {
          return List.of();
        }
        for (PropertyDef property : actionType.request().properties()) {
          if (property.name().equals(name)) {
            return property.enumValues();
          }
        }
        return List.of();
      }
      if ("target".equals(scope)) {
        ObjectTypeDef target = ontology.objectTypes().get(actionType.target());
        if (target == null) {
          return List.of();
        }
        for (PropertyDef property : target.properties()) {
          if (property.name().equals(name)) {
            return property.enumValues();
          }
        }
        return List.of();
      }
      return List.of();
    }

    /**
     * 分支条件覆盖到的枚举取值。
     *
     * @return 覆盖到的取值集合；{@code null} 表示存在无法枚举的条件（{@code exists} / {@code notEquals}）
     */
    private Set<String> coveredValues(List<OutcomeBranch> branches) {
      Set<String> covered = new LinkedHashSet<>();
      for (OutcomeBranch branch : branches) {
        ConditionDef when = branch.when();
        if (when == null) {
          continue;
        }
        switch (when.operator()) {
          case "equals" -> covered.add(String.valueOf(when.value()));
          case "in" -> {
            Object value = when.value();
            if (value instanceof List<?> list) {
              for (Object item : list) {
                covered.add(String.valueOf(item));
              }
            } else {
              covered.add(String.valueOf(value));
            }
          }
          default -> {
            // exists / notEquals 无法枚举出「覆盖了哪些取值」。
            return null;
          }
        }
      }
      return covered;
    }

    /** 分支条件的简短描述（用于错误提示）。 */
    private String describe(OutcomeBranch branch) {
      ConditionDef when = branch.when();
      if (when == null) {
        return "无条件";
      }
      return when.operator() + " " + when.value();
    }

    // ----------------------------------------------------------------
    // 索引构建
    // ----------------------------------------------------------------

    private static Map<String, MdmObjectType> indexMdm(Ontology ontology) {
      Map<String, MdmObjectType> index = new LinkedHashMap<>();
      for (MdmObjectType type : ontology.mdm().objectTypes()) {
        index.put(type.id(), type);
      }
      return index;
    }

    /**
     * 构建关系白名单索引：source 对象 → link id → 允许的 target 列表。
     *
     * <p><b>与 {@code OntologyValidator.whitelisted()} 的区别</b>：后者是私有方法，
     * 语义是「某个 link id 是否在源对象的白名单里出现过」（用于 inverse 自检）；
     * 本索引是<b>三元组</b>级别的查询 —— 同一 link id 下有多个合法 target，
     * 只判断「id 在不在」不足以回答「target 对不对」。
     */
    private static Map<String, Map<String, List<String>>> indexWhitelist(Ontology ontology) {
      Map<String, Map<String, List<String>>> index = new LinkedHashMap<>();
      for (MdmObjectType type : ontology.mdm().objectTypes()) {
        Map<String, List<String>> links = new LinkedHashMap<>();
        for (var entry : type.relationWhitelist()) {
          links.computeIfAbsent(entry.link(), key -> new ArrayList<>()).add(entry.target());
        }
        index.put(type.id(), Collections.unmodifiableMap(links));
      }
      return index;
    }

    private static Map<String, CatalogEvent> indexFrozen(Ontology ontology) {
      Map<String, CatalogEvent> index = new LinkedHashMap<>();
      for (CatalogEvent event : ontology.events().frozen()) {
        index.put(event.eventType(), event);
      }
      return index;
    }

    private static Map<String, PendingEvent> indexPending(Ontology ontology) {
      Map<String, PendingEvent> index = new LinkedHashMap<>();
      for (PendingEvent event : ontology.events().pendingAddition()) {
        index.put(event.eventType(), event);
      }
      return index;
    }

    /** 本域产品标识：取事件目录的 {@code domainProduct}，缺失时回落到 MDM 表的同名字段。 */
    private static String resolveDomainProduct(Ontology ontology) {
      String fromEvents = ontology.events().domainProduct();
      if (fromEvents != null && !fromEvents.isBlank()) {
        return fromEvents;
      }
      String fromMdm = ontology.mdm().domainProduct();
      return fromMdm == null ? "" : fromMdm;
    }

    // ----------------------------------------------------------------
    // 错误记录与行号定位
    // ----------------------------------------------------------------

    /**
     * 记录一条失败项。
     *
     * <p>行号定位不到时使用哨兵值 {@link ValidationError#UNKNOWN_LINE}（0），
     * 并在原因里显式说明「无法定位到具体行」。
     */
    private void error(
        String itemId,
        String sourceFile,
        SourceLines.Anchor anchor,
        String reason,
        String suggestion) {
      int line = lineOf(itemId, sourceFile, anchor);
      String fullReason =
          line == ValidationError.UNKNOWN_LINE ? reason + "（无法定位到具体行）" : reason;
      errors.add(new ValidationError(itemId, sourceFile, line, fullReason, suggestion));
    }

    private int lineOf(String itemId, String sourceFile, SourceLines.Anchor anchor) {
      if (sourceFile == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      Path absolute = resolveSource(itemId, sourceFile);
      if (absolute == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      SourceLines lines = sourceCache.computeIfAbsent(absolute, SourceLines::parse);
      if (lines == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      return lines.locate(itemId, anchor).orElse(ValidationError.UNKNOWN_LINE);
    }

    /**
     * 记录一条失败项，行号定位在<b>指定的 outcome 分支</b>内。
     *
     * <p>用于「同一个 Action 的多个分支有同名键」的场景（如每个分支都有 {@code events:}）——
     * 必须按分支下标定位，否则会命中<b>另一个分支</b>的行号。
     */
    private void errorInBranch(
        String itemId,
        String sourceFile,
        int branchIndex,
        String key,
        String reason,
        String suggestion) {
      int line = lineOfBranch(itemId, sourceFile, branchIndex, key);
      String fullReason =
          line == ValidationError.UNKNOWN_LINE ? reason + "（无法定位到具体行）" : reason;
      errors.add(new ValidationError(itemId, sourceFile, line, fullReason, suggestion));
    }

    private int lineOfBranch(String itemId, String sourceFile, int branchIndex, String key) {
      if (sourceFile == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      Path absolute = resolveSource(itemId, sourceFile);
      if (absolute == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      SourceLines lines = sourceCache.computeIfAbsent(absolute, SourceLines::parse);
      if (lines == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      return lines.locateInBranch(itemId, branchIndex, key).orElse(ValidationError.UNKNOWN_LINE);
    }

    /**
     * 记录一条失败项，行号定位在<b>指定分支内的指定路径</b>上。
     *
     * <p>用于「多个分支产出同名事件类型」这类场景 —— 同一个 Action 的不同分支可以有
     * 完全相同的事件类型（设计文档 §5.6 的 {@code submitInspectionResult}：
     * HIT 与 MISS 都产出 {@code otp.task.completed}），此时只按分支定位还不够 ——
     * 必须再带上分支内的事件下标，才能落到<b>出问题的那一个事件</b>上。
     */
    private void errorInBranchAt(
        String itemId,
        String sourceFile,
        int branchIndex,
        List<SourceLines.Step> path,
        SourceLines.Anchor anchor,
        String reason,
        String suggestion) {
      int line = lineOfBranchAt(itemId, sourceFile, branchIndex, path, anchor);
      String fullReason =
          line == ValidationError.UNKNOWN_LINE ? reason + "（无法定位到具体行）" : reason;
      errors.add(new ValidationError(itemId, sourceFile, line, fullReason, suggestion));
    }

    private int lineOfBranchAt(
        String itemId,
        String sourceFile,
        int branchIndex,
        List<SourceLines.Step> path,
        SourceLines.Anchor anchor) {
      if (sourceFile == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      Path absolute = resolveSource(itemId, sourceFile);
      if (absolute == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      SourceLines lines = sourceCache.computeIfAbsent(absolute, SourceLines::parse);
      if (lines == null) {
        return ValidationError.UNKNOWN_LINE;
      }
      return lines
          .locateInBranchAt(itemId, branchIndex, path, anchor)
          .orElse(ValidationError.UNKNOWN_LINE);
    }

    /** 解析源文件的绝对路径：本体根目录 + 相对 POSIX 路径；失败时回落到来源索引。 */
    private Path resolveSource(String itemId, String sourceFile) {
      if (ontologyDir != null) {
        Path resolved = ontologyDir.resolve(sourceFile).normalize();
        if (Files.isRegularFile(resolved)) {
          return resolved;
        }
      }
      Path known = ontology.sources().sourceOf(itemId);
      return known != null && Files.isRegularFile(known) ? known : null;
    }
  }
}
