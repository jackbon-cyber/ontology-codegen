package com.example.border.ontology.validator;

import com.example.border.ontology.model.ActionTypeDef;
import com.example.border.ontology.model.AuthorizationDef;
import com.example.border.ontology.model.CreateEffect;
import com.example.border.ontology.model.EffectDef;
import com.example.border.ontology.model.FunctionDef;
import com.example.border.ontology.model.FunctionParam;
import com.example.border.ontology.model.LifecycleDef;
import com.example.border.ontology.model.LinkEffect;
import com.example.border.ontology.model.LinkTypeDef;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.PendingActionDef;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.RequiredApprovalDef;
import com.example.border.ontology.model.RoleDef;
import com.example.border.ontology.model.TransitionDef;
import com.example.border.ontology.model.UpdateEffect;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import com.example.border.ontology.reference.MdmObjectType;
import com.example.border.ontology.reference.RelationEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 本体校验器：校验本体内部引用的完整性、关系基数与反向关系、状态机与权限完备性。
 *
 * <p><b>加载期与校验期的边界</b>：
 *
 * <ul>
 *   <li><b>加载期</b>（{@code OntologyLoader}）：字段是否存在、必填字段是否缺失、枚举取值是否合法。
 *       这类问题由加载器抛 {@code LoadException}，带文件与行号，<b>在校验器之前就失败了</b>。
 *   <li><b>校验期</b>（本类）：字段都合法，但<b>字段之间的引用</b>不成立 —— target 指向不存在的对象、
 *       inverse 指向不存在的关系、状态机的状态值越界、权限角色未声明等。这类问题必须聚合成一份报告
 *       一次性给出，而不是在首个失败处中断。
 * </ul>
 *
 * <p><b>行号定位</b>：见 {@link SourceLines} —— 用 SnakeYAML 的 {@code compose} 节点树重新解析源文件，
 * 把「作用域定义内的某个字段」定位到具体行。定位不到时使用哨兵值 {@link ValidationError#UNKNOWN_LINE}
 * （0）并在原因中说明「无法定位到具体行」，<b>不伪造行号</b>。
 *
 * <p><b>检查段隔离</b>：各检查段之间互相隔离 —— 某一段的意外崩溃不会中断其余检查，
 * 崩溃本身被记为一条失败项（文件位置使用哨兵值 {@link ValidationError#INTERNAL_FILE}）。
 * 详见 {@link CheckIsolation}。
 *
 * <p><b>Function 类存在性</b>：{@code implementation.ref} 指向的 Java 类若可加载，则检查通过；
 * 不可加载时按<b>失败原因</b>分流：
 *
 * <ul>
 *   <li>{@link ClassNotFoundException} —— 类确实不存在（本体写错了类名）⇒ <b>错误</b>。
 *   <li>{@link LinkageError} —— 类在 classpath 上但链接失败（缺依赖 / 版本不符）⇒ <b>警告</b>，
 *       不记为错误 —— 这是环境问题，不是本体写错了类名。
 * </ul>
 *
 * <p><b>线程安全</b>：本类<b>无状态</b>。每次 {@link #validate} 调用都在独立的 {@link Checker} 里进行，
 * 错误集、提示集与源文件缓存都是该次调用的局部数据 —— 因此同一个校验器实例可被并发使用。
 */
public final class OntologyValidator {

  public OntologyValidator() {}

  /**
   * 校验本体。
   *
   * @param ontology 待校验的本体快照
   * @param ontologyDir 本体根目录（用于定位源文件；为 {@code null} 时只用定义自带的相对路径）
   * @return 聚合了全部失败项与提示的校验结果
   */
  public ValidationResult validate(Ontology ontology, Path ontologyDir) {
    return new Checker(ontology, ontologyDir).run();
  }

  /**
   * 单次校验的执行体。
   *
   * <p>错误集、提示集与源文件缓存都是<b>本次调用独占</b>的局部数据 ——
   * 校验器因此无状态、可并发复用，也不存在「忘记 clear」导致上一次结果泄漏的问题。
   */
  private static final class Checker {

    /** 审批权前缀 —— 与生成侧 {@code ApprovalTemplate.APPROVE_PERMISSION_PREFIX} 一致。 */
    private static final String APPROVE_PERMISSION_PREFIX = "approve:";

    /** 执行权前缀 —— 与生成侧的角色权限投影一致。 */
    private static final String EXECUTE_PERMISSION_PREFIX = "execute:";

    /** 直写权前缀 —— 与生成侧的角色权限投影一致。 */
    private static final String WRITE_PERMISSION_PREFIX = "write:";

    private final Ontology ontology;
    private final Path ontologyDir;
    private final List<ValidationError> errors = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private final Map<Path, SourceLines> sourceCache = new HashMap<>();

    Checker(Ontology ontology, Path ontologyDir) {
      this.ontology = ontology;
      this.ontologyDir = ontologyDir == null ? null : ontologyDir.toAbsolutePath().normalize();
    }

    /**
     * 执行全部检查。
     *
     * <p>各检查之间有<b>隔离</b>：任一检查抛出的运行时异常不会中断其余检查 ——
     * 「一次性报告全部失败项」是本类的强要求，单个检查的意外崩溃不应吞掉其余问题。
     * 崩溃本身会被记为一条失败项（而不是被静默吞掉），以免问题隐形。
     */
    ValidationResult run() {
      runIsolated("objectTypes", this::checkObjectTypes);
      runIsolated("linkTypes", this::checkLinkTypes);
      runIsolated("actionTypes", this::checkActionTypes);
      runIsolated("functions", this::checkFunctions);
      runIsolated("roles", this::checkRoles);
      return new ValidationResult(List.copyOf(errors), List.copyOf(warnings));
    }

    /**
     * 执行一个检查段；异常被隔离并记为一条失败项。
     *
     * <p>捕获范围与致命异常的例外见 {@link CheckIsolation}。
     */
    private void runIsolated(String section, Runnable check) {
      CheckIsolation.run(section, check, errors::add);
    }

    // ----------------------------------------------------------------
    // Object Type：状态机
    // ----------------------------------------------------------------

    private void checkObjectTypes() {
      for (ObjectTypeDef objectType : ontology.objectTypes().values()) {
        String id = objectType.id();
        checkObjectTypePermissions(id, objectType);
        PropertyDef status = propertyNamed(objectType, "status");
        if (status == null) {
          continue;
        }
        if (!objectType.hasLifecycle()) {
          error(
              id,
              objectType.sourceFile(),
              // status 写在 flow-mapping 的值位置上（- {name: status, ...}），
              // 因此锚点必须「键或值」都能命中，否则定位不到行号。
              SourceLines.Anchor.keyOrValue("status"),
              "对象声明了 status 属性但未声明 lifecycle",
              "为该对象补充 lifecycle（stateField / initial / transitions）");
          continue;
        }
        checkLifecycle(id, objectType, status, objectType.lifecycle());
      }
    }

    private void checkLifecycle(
        String id, ObjectTypeDef objectType, PropertyDef status, LifecycleDef lifecycle) {
      String sourceFile = objectType.sourceFile();

      // stateField 必须是该对象的一个属性
      if (propertyNamed(objectType, lifecycle.stateField()) == null) {
        error(
            id,
            sourceFile,
            SourceLines.Anchor.keyOnly("stateField"),
            "lifecycle.stateField 指向的属性 " + lifecycle.stateField() + " 未在对象上声明",
            "把 stateField 改为该对象已声明的属性名，或补充该属性");
      }

      Set<String> enumValues = new LinkedHashSet<>(status.enumValues());
      // status 属性在 properties 列表中的下标 —— 用于把「不可达状态」的定位锚定到
      // <b>status 自己的枚举列表</b>，而不是整个对象作用域（同一状态词还可能出现在
      // transition 的 from/to 里）。
      int statusIndex = propertyIndex(objectType, status.name());

      // externalStates 的每个取值都必须出现在状态字段的枚举内 —— 外部置入的状态也必须是合法状态值。
      checkExternalStates(id, sourceFile, lifecycle, enumValues);

      if (enumValues.isEmpty()) {
        // 状态字段没有枚举取值时，状态值级别的检查无从谈起（不制造假阳性）。
        checkTransitionActions(id, sourceFile, lifecycle);
        return;
      }

      boolean initialValid = enumValues.contains(lifecycle.initial());
      if (!initialValid) {
        error(
            id,
            sourceFile,
            SourceLines.Anchor.keyAndValue("initial", lifecycle.initial()),
            "lifecycle.initial 的取值 " + lifecycle.initial() + " 不在 status 的枚举内",
            "把 initial 改为 status 枚举中的一个取值");
      }

      for (int index = 0; index < lifecycle.transitions().size(); index++) {
        TransitionDef transition = lifecycle.transitions().get(index);
        if (!enumValues.contains(transition.from())) {
          // 行号必须落在<b>出问题的那一条 transition</b> 上：`lifecycle.transitions` 里
          // 每条 transition 都有同名的 `from:` / `to:` 键，按对象作用域定位会命中第一条 ——
          // 那是「精确但错误」的定位。故按 transition 下标定位。
          errorInTransition(
              id,
              sourceFile,
              index,
              SourceLines.Anchor.keyAndValue("from", transition.from()),
              "transition 的 from 取值 " + transition.from() + " 不在 status 的枚举内",
              "把 from 改为 status 枚举中的一个取值");
        }
        if (!enumValues.contains(transition.to())) {
          errorInTransition(
              id,
              sourceFile,
              index,
              SourceLines.Anchor.keyAndValue("to", transition.to()),
              "transition 的 to 取值 " + transition.to() + " 不在 status 的枚举内",
              "把 to 改为 status 枚举中的一个取值，或把该取值补进 status 的枚举");
        }
      }

      checkTransitionActions(id, sourceFile, lifecycle);

      // 可达性：从 initial 出发沿 transitions 走一遍。
      // initial 本身非法时可达性无从谈起（遍历起点不存在），跳过该检查以免产生级联的假错误。
      if (!initialValid) {
        return;
      }
      Set<String> reachable = reachableStates(lifecycle, enumValues);
      for (String value : enumValues) {
        if (reachable.contains(value)) {
          continue;
        }
        if (lifecycle.isExternalState(value)) {
          // 外部置入的状态（如超时扫描置入的 OVERDUE）本就不经 Action 触发，
          // 不要求从 initial 可达 —— 但它必须出现在状态字段的枚举内（上面已校验）。
          continue;
        }
        errorAt(
            id,
            sourceFile,
            statusEnumPath(statusIndex),
            SourceLines.Anchor.valueOnly(value),
            "status 的枚举取值 " + value + " 从 initial " + lifecycle.initial() + " 出发不可达",
            "补充一条能到达 " + value + " 的 transition，或从 status 的枚举中移除该取值");
      }
    }

    /**
     * status 属性枚举列表的定位路径。
     *
     * <p>{@code properties[index].enum} —— {@code enum} 与 {@code enumValues} 是同义键，
     * 两个都尝试。
     */
    private static List<SourceLines.Step> statusEnumPath(int propertyIndex) {
      if (propertyIndex < 0) {
        return List.of(SourceLines.Step.key("properties"));
      }
      return List.of(
          SourceLines.Step.key("properties"),
          SourceLines.Step.index(propertyIndex),
          SourceLines.Step.key("enum", "enumValues"));
    }

    /**
     * 外部置入状态（{@code externalStates}）的取值必须出现在状态字段的枚举内。
     *
     * <p>这是「外部置入状态的豁免」Requirement 的另一半：外部状态免的是<b>可达性</b>要求，
     * <b>不免</b>「必须是合法状态值」的要求。一个不在枚举里的外部状态永远不会被任何代码置入，
     * 声明它等于把一个拼错的死值写进本体 —— 必须报错。
     */
    private void checkExternalStates(
        String id, String sourceFile, LifecycleDef lifecycle, Set<String> enumValues) {
      for (String external : lifecycle.externalStates()) {
        if (external == null || external.isBlank()) {
          continue;
        }
        if (enumValues.contains(external)) {
          continue;
        }
        // 行号必须落在 <b>lifecycle.externalStates</b> 里 —— 状态值在整个对象作用域内可能
        // 出现多次（transition 的 from/to 取值、status 的枚举取值都可能是同一个词），
        // 按对象作用域定位 valueOnly 会命中<b>另一个</b>语义位置（「精确但错误」）。
        errorAt(
            id,
            sourceFile,
            List.of(SourceLines.Step.key("lifecycle"), SourceLines.Step.key("externalStates")),
            SourceLines.Anchor.valueOnly(external),
            "lifecycle.externalStates 中的外部置入状态 "
                + external
                + " 不在 status 的枚举内，不是合法状态值",
            "把 " + external + " 补进 status 的枚举，或从 externalStates 中移除该取值");
      }
    }

    /**
     * transition 引用的 Action 必须已声明。
     *
     * <p><b>行号定位</b>：多条 transition 可能有<b>同一个</b> {@code action} 取值
     * （Task 10 的真实本体 {@code otp_control_order} 就有两条 transition 都走
     * {@code closeControlOrder}），此时按取值定位会命中其中一条 —— 但究竟是哪一条
     * <b>无从判定</b>（语义上两者等价）。因此这里的规则是：
     *
     * <ul>
     *   <li>该 Action 取值在 {@code lifecycle.transitions} 内<b>只出现一次</b> ⇒ 定位到那一条；
     *   <li>出现<b>多次</b> ⇒ <b>放弃定位</b>（哨兵行号 + reason 说明「无法定位到具体行」），
     *       绝不取第一条冒充精确位置。
     * </ul>
     */
    private void checkTransitionActions(String id, String sourceFile, LifecycleDef lifecycle) {
      List<TransitionDef> transitions = lifecycle.transitions();
      // 同一个未声明的 Action 可能被多条 transition 引用 —— 语义上它们等价，
      // 无法判定「指的是哪一条」，故对每个<b>取值</b>只报一次，且行号放弃定位。
      Set<String> reported = new LinkedHashSet<>();
      for (int index = 0; index < transitions.size(); index++) {
        TransitionDef transition = transitions.get(index);
        if (ontology.actionTypes().containsKey(transition.action())) {
          continue;
        }
        long sameAction =
            transitions.stream().filter(t -> t.action().equals(transition.action())).count();
        if (sameAction > 1) {
          if (!reported.add(transition.action())) {
            continue;
          }
          // 多条 transition 引用同一个未声明的 Action —— 行号无法区分是哪一条，放弃定位
          // （哨兵行号 0），绝不取第一条冒充精确位置。
          errorWithoutLine(
              id,
              sourceFile,
              "transition 引用的 Action "
                  + transition.action()
                  + " 未在 action-types/ 中声明（该 Action 被 "
                  + sameAction
                  + " 条 transition 引用，无法定位到具体行）",
              "在 action-types/ 中声明 " + transition.action() + "，或改用已声明的 Action");
          continue;
        }
        errorInTransition(
            id,
            sourceFile,
            index,
            SourceLines.Anchor.keyAndValue("action", transition.action()),
            "transition 引用的 Action " + transition.action() + " 未在 action-types/ 中声明",
            "在 action-types/ 中声明 " + transition.action() + "，或改用已声明的 Action");
      }
    }

    /** 从 initial 出发沿 transitions 做可达性遍历。 */
    private Set<String> reachableStates(LifecycleDef lifecycle, Set<String> enumValues) {
      Set<String> reachable = new HashSet<>();
      if (!enumValues.contains(lifecycle.initial())) {
        return reachable;
      }
      Deque<String> queue = new ArrayDeque<>();
      reachable.add(lifecycle.initial());
      queue.add(lifecycle.initial());
      while (!queue.isEmpty()) {
        String current = queue.poll();
        for (TransitionDef transition : lifecycle.transitions()) {
          if (current.equals(transition.from()) && enumValues.contains(transition.to())) {
            if (reachable.add(transition.to())) {
              queue.add(transition.to());
            }
          }
        }
      }
      return reachable;
    }

    // ----------------------------------------------------------------
    // Link Type：基数、反向关系、权限
    // ----------------------------------------------------------------

    private void checkLinkTypes() {
      for (LinkTypeDef linkType : ontology.linkTypes().values()) {
        String id = linkType.id();
        String sourceFile = linkType.sourceFile();

        if (!ontology.objectTypes().containsKey(linkType.source())) {
          error(
              id,
              sourceFile,
              SourceLines.Anchor.keyAndValue("source", linkType.source()),
              "关系的 source 指向未声明的对象类型 " + linkType.source(),
              "在 object-types/ 中声明 " + linkType.source() + "，或改用已声明的对象类型");
        }
        if (!ontology.objectTypes().containsKey(linkType.target())) {
          error(
              id,
              sourceFile,
              SourceLines.Anchor.keyAndValue("target", linkType.target()),
              "关系的 target 指向未声明的对象类型 " + linkType.target(),
              "在 object-types/ 中声明 " + linkType.target() + "，或改用已声明的对象类型");
        }

        if ("many_to_many".equals(linkType.cardinality())
            && (linkType.joinTable() == null || linkType.joinTable().isBlank())) {
          error(
              id,
              sourceFile,
              SourceLines.Anchor.keyOnly("cardinality"),
              "cardinality 为 many_to_many 但未声明 joinTable",
              "补充 joinTable（中间表名），否则无法生成多对多关系的映射");
        }

        checkInverse(id, sourceFile, linkType);
        checkLinkPermissions(id, sourceFile, linkType);
      }
    }

    /**
     * 反向关系校验。
     *
     * <p>三个层次：① {@code inverse} 必须已在本体中声明（否则「悬空」）；② 已声明时它自身的三元组
     * {@code (source, target)} 必须落在冻结参考的关系白名单内（不得自造反向关系 id）；
     * ③ 其 source/target 必须与本关系相反。
     */
    private void checkInverse(String id, String sourceFile, LinkTypeDef linkType) {
      String inverse = linkType.inverse();
      if (inverse == null || inverse.isBlank()) {
        return;
      }
      LinkTypeDef inverseLink = ontology.linkTypes().get(inverse);
      if (inverseLink == null) {
        error(
            id,
            sourceFile,
            SourceLines.Anchor.keyAndValue("inverse", inverse),
            "inverse 指向的关系 " + inverse + " 未在本体中声明（悬空）",
            "在 link-types/ 中补声明 " + inverse + "，或把 inverse 留空");
        return;
      }
      if (!whitelisted(inverse, inverseLink.source(), inverseLink.target())) {
        error(
            id,
            sourceFile,
            SourceLines.Anchor.keyAndValue("inverse", inverse),
            "inverse " + inverse + " 不在冻结参考的关系白名单中（自造反向关系）",
            "在冻结参考中为 " + inverseLink.source() + " 补上 " + inverse + " 的白名单条目，或把 inverse 留空");
        return;
      }
      if (!inverseLink.target().equals(linkType.source())
          || !inverseLink.source().equals(linkType.target())) {
        error(
            id,
            sourceFile,
            SourceLines.Anchor.keyAndValue("inverse", inverse),
            "inverse "
                + inverse
                + " 的方向与本关系相反的要求不符（"
                + inverseLink.source()
                + " -> "
                + inverseLink.target()
                + "）",
            "让 " + inverse + " 的 source/target 与本关系相反，或把 inverse 留空");
      }
    }

    /** 冻结参考的关系白名单中是否存在 {@code (link, target)}。 */
    private boolean whitelisted(String link, String sourceObject, String targetObject) {
      for (MdmObjectType type : ontology.mdm().objectTypes()) {
        if (!type.id().equals(sourceObject)) {
          continue;
        }
        for (RelationEntry entry : type.relationWhitelist()) {
          if (entry.link().equals(link) && entry.target().equals(targetObject)) {
            return true;
          }
        }
      }
      return false;
    }

    /**
     * 对象类型的 {@code permissions} 校验。
     *
     * <p><b>两条规则</b>：
     *
     * <ol>
     *   <li>引用的角色必须已声明 —— 与关系的同名规则一致。
     *   <li>{@code permissions.write} 里的角色必须在 {@code roles.yaml} 持有
     *       {@code write:<对象id>} —— 与「{@code authorization.allow} 的角色必须持有
     *       {@code execute:<动作id>}」同构。
     * </ol>
     *
     * <p><b>为什么是同构的两份声明</b>：{@code permissions.write} 决定「哪些角色可以直写这个对象」，
     * {@code roles.yaml} 的 {@code permissions} 决定「这个角色在 IAM 侧被授予了什么」。
     * 两处对同一件事各写一遍，就必须对得上 —— 对不上时两份声明<b>分家</b>：
     * 一处说「可以直写」，另一处说「没有直写权」。
     *
     * <p><b>反方向不报错</b>：{@code roles.yaml} 里有 {@code write:X} 但
     * {@code permissions.write} 里没有该角色 —— 那是治理上的收窄，不构成不一致。
     *
     * <p><b>「没有写权限」是合法状态</b>：像 {@code otp_control_order} 这样的对象，
     * 它的状态<b>只能</b>由 Action 改（布控/解除布控/标记处置都是 R3），
     * 直写通道必须关闭 —— 否则绕过 Action 就绕过了人工审批闸门。
     * 生成器据此<b>不产出</b>该对象的 CRUD 写端点。
     */
    private void checkObjectTypePermissions(String id, ObjectTypeDef objectType) {
      String sourceFile = objectType.sourceFile();

      // 规则 1：引用的角色必须已声明。
      for (Map.Entry<String, List<String>> permission : objectType.permissions().entrySet()) {
        for (String role : permission.getValue()) {
          if (!roleExists(role)) {
            errorAt(
                id,
                sourceFile,
                List.of(
                    SourceLines.Step.key("permissions"),
                    SourceLines.Step.key(permission.getKey())),
                SourceLines.Anchor.valueOnly(role),
                "对象类型的 permissions（" + permission.getKey() + "）引用了未声明的角色 " + role,
                "在 roles.yaml 中声明 " + role + "，或改用已声明的角色");
          }
        }
      }

      // 规则 2：permissions.write 里的角色必须持有对应的 write:<对象id>。
      String required = WRITE_PERMISSION_PREFIX + objectType.id();
      for (String role : objectType.rolesFor(ObjectTypeDef.PERMISSION_WRITE)) {
        RoleDef declared = roleById(role);
        if (declared == null) {
          continue;
        }
        if (declared.permissions().contains("*") || declared.permissions().contains(required)) {
          continue;
        }
        errorAt(
            id,
            sourceFile,
            List.of(SourceLines.Step.key("permissions"), SourceLines.Step.key("write")),
            SourceLines.Anchor.valueOnly(role),
            "角色 "
                + role
                + " 被允许直写对象 "
                + objectType.id()
                + "，但未在 roles.yaml 中持有权限 "
                + required,
            "在 roles.yaml 的 " + role + " 角色里加上 " + required);
      }
    }

    /**
     * 关系 {@code permissions} 引用的角色必须已声明。
     *
     * <p><b>行号定位</b>：{@code permissions} 的键（read / write 等）与值（角色列表）都在<b>同一个映射</b>里，
     * 角色名既可能出现在值位置（{@code read: [admin]}）也可能出现在键位置 ——
     * 用 {@code valueOnly} 定位到的是<b>值</b>所在行。同一个角色名若在多个权限键下重复出现，
     * 按对象作用域定位会命中第一个 —— 那是「精确但错误」的定位。
     * 故按 {@code permissions.<权限键>} 的路径定位。
     */
    private void checkLinkPermissions(String id, String sourceFile, LinkTypeDef linkType) {
      for (Map.Entry<String, List<String>> permission : linkType.permissions().entrySet()) {
        for (String role : permission.getValue()) {
          if (!roleExists(role)) {
            errorAt(
                id,
                sourceFile,
                List.of(
                    SourceLines.Step.key("permissions"),
                    SourceLines.Step.key(permission.getKey())),
                SourceLines.Anchor.valueOnly(role),
                "关系的 permissions（" + permission.getKey() + "）引用了未声明的角色 " + role,
                "在 roles.yaml 中声明 " + role + "，或改用已声明的角色");
          }
        }
      }
    }

    // ----------------------------------------------------------------
    // Action Type：引用完整性
    // ----------------------------------------------------------------

    private void checkActionTypes() {
      for (ActionTypeDef actionType : ontology.actionTypes().values()) {
        String id = actionType.id();
        String sourceFile = actionType.sourceFile();

        ObjectTypeDef target = ontology.objectTypes().get(actionType.target());
        if (target == null) {
          error(
              id,
              sourceFile,
              SourceLines.Anchor.keyAndValue("target", actionType.target()),
              "Action 的 target 指向未声明的对象类型 " + actionType.target(),
              "在 object-types/ 中声明 " + actionType.target() + "，或改用已声明的对象类型");
        } else if (actionType.targetKey() != null && !actionType.targetKey().isBlank()) {
          if (!target.identityKeys().contains(actionType.targetKey())) {
            error(
                id,
                sourceFile,
                SourceLines.Anchor.keyAndValue("targetKey", actionType.targetKey()),
                "Action 的 targetKey "
                    + actionType.targetKey()
                    + " 不是 "
                    + actionType.target()
                    + " 的身份键（合法值："
                    + target.identityKeys()
                    + "）",
                "把 targetKey 改为目标对象的身份键，或补齐对象类型的 identityKeys 声明");
          }
        }

        if (actionType.hasEffects()) {
          checkEffects(id, sourceFile, actionType.effects());
        }
        if (actionType.hasAuthorization()) {
          checkAuthorization(id, sourceFile, actionType.authorization());
        }
        if (actionType.hasOutcome()) {
          checkOutcome(id, sourceFile, actionType);
        }
      }
    }

    private void checkEffects(String id, String sourceFile, EffectDef effects) {
      UpdateEffect update = effects.update();
      if (update != null) {
        // 路径：effects.update —— 同一个 Action 的 effects.update.object 与 effects.create[].object
        // 是同名键，按 Action 作用域定位会命中前者（那可能是完全合法的一段）。
        List<SourceLines.Step> updatePath =
            List.of(SourceLines.Step.key("effects"), SourceLines.Step.key("update"));
        checkEffectObject(id, sourceFile, update.object(), updatePath);
        checkEffectSet(
            id, sourceFile, update.object(), update.set().keySet(), append(updatePath, SourceLines.Step.key("set")));
        checkFunctionReferences(
            id, sourceFile, update.set(), append(updatePath, SourceLines.Step.key("set")));
      }
      List<CreateEffect> creates = effects.create();
      for (int index = 0; index < creates.size(); index++) {
        CreateEffect create = creates.get(index);
        // 路径：effects.create[index] —— 多个 create 各有自己的 object / set / links。
        List<SourceLines.Step> createPath =
            List.of(
                SourceLines.Step.key("effects"),
                SourceLines.Step.key("create"),
                SourceLines.Step.index(index));
        checkEffectObject(id, sourceFile, create.object(), createPath);
        checkEffectSet(
            id, sourceFile, create.object(), create.set().keySet(), append(createPath, SourceLines.Step.key("set")));
        checkFunctionReferences(
            id, sourceFile, create.set(), append(createPath, SourceLines.Step.key("set")));
        checkLinkEffects(id, sourceFile, create.links(), append(createPath, SourceLines.Step.key("links")));
      }
      checkLinkEffects(
          id, sourceFile, effects.links(), List.of(SourceLines.Step.key("effects"), SourceLines.Step.key("links")));
      // effects.links 里的 target 也是值表达式（可能是 fn. 来源）。
      for (int index = 0; index < effects.links().size(); index++) {
        checkFunctionReference(
            id,
            sourceFile,
            effects.links().get(index).target(),
            List.of(SourceLines.Step.key("effects"), SourceLines.Step.key("links"), SourceLines.Step.index(index)),
            effects.links().get(index).link());
      }
    }

    /** 路径追加一步。 */
    private static List<SourceLines.Step> append(List<SourceLines.Step> path, SourceLines.Step step) {
      List<SourceLines.Step> extended = new ArrayList<>(path.size() + 1);
      extended.addAll(path);
      extended.add(step);
      return extended;
    }

    private void checkEffectObject(
        String id, String sourceFile, String objectType, List<SourceLines.Step> path) {
      if (objectType == null || objectType.isBlank()) {
        return;
      }
      if (!ontology.objectTypes().containsKey(objectType)) {
        errorAt(
            id,
            sourceFile,
            path,
            SourceLines.Anchor.keyAndValue("object", objectType),
            "effects 引用的对象类型 " + objectType + " 未在 object-types/ 中声明",
            "在 object-types/ 中声明 " + objectType + "，或改用已声明的对象类型");
      }
    }

    /**
     * {@code effects.*.set} 的键必须是目标对象的属性名（自身属性 ∪ 共享属性）。
     *
     * <p><b>行号定位</b>：属性名本身是 {@code set} 映射的<b>键</b>，而 {@code effects.update.set}
     * 与 {@code effects.create[].set} 各自的键空间相互独立 ——
     * 同名属性可能在一处合法（该对象有这个属性）、在另一处非法（目标对象没这个属性）。
     * 按 Action 作用域定位会命中<b>第一个</b>同名键，那可能是完全合法的那一处 ——
     * 「精确但错误」。故按 {@code set} 所在的路径定位。
     */
    private void checkEffectSet(
        String id,
        String sourceFile,
        String objectType,
        Set<String> propertyNames,
        List<SourceLines.Step> setPath) {
      if (objectType == null || !ontology.objectTypes().containsKey(objectType)) {
        return;
      }
      ObjectTypeDef target = ontology.objectTypes().get(objectType);
      for (String property : propertyNames) {
        if (!propertyKnown(target, property)) {
          errorAt(
              id,
              sourceFile,
              setPath,
              SourceLines.Anchor.keyOnly(property),
              "effects.set 引用了 " + objectType + " 上不存在的属性 " + property,
              "在 " + objectType + " 的 properties 中声明 " + property + "，或改用已声明的属性");
        }
      }
    }

    /**
     * {@code effects.links} 引用的关系必须已声明。
     *
     * <p><b>行号定位</b>：{@code effects.links} 与 {@code effects.create[].links} 是两处独立的
     * 关系列表，各自的元素互不重叠 —— 按路径定位到具体那个元素。
     */
    private void checkLinkEffects(
        String id, String sourceFile, List<LinkEffect> links, List<SourceLines.Step> linksPath) {
      for (int index = 0; index < links.size(); index++) {
        LinkEffect link = links.get(index);
        if (!ontology.linkTypes().containsKey(link.link())) {
          errorAt(
              id,
              sourceFile,
              append(linksPath, SourceLines.Step.index(index)),
              SourceLines.Anchor.valueOnly(link.link()),
              "effects.links 引用了未声明的关系 " + link.link(),
              "在 link-types/ 中声明 " + link.link() + "，或改用已声明的关系");
        }
      }
    }

    private void checkAuthorization(String id, String sourceFile, AuthorizationDef authorization) {
      checkAuthorizationRoles(id, sourceFile, "allow", authorization.allow());
      checkAuthorizationRoles(id, sourceFile, "deny", authorization.deny());
    }

    /**
     * {@code authorization.allow} / {@code authorization.deny} 引用的角色必须已声明。
     *
     * <p><b>行号定位</b>：allow 与 deny 是两个独立列表 —— 同一个角色名若同时出现在两处，
     * 按 Action 作用域定位会命中 allow 那一处。故按列表路径定位。
     */
    private void checkAuthorizationRoles(
        String id, String sourceFile, String listKey, List<String> roles) {
      for (String role : roles) {
        if (!roleExists(role)) {
          errorAt(
              id,
              sourceFile,
              List.of(SourceLines.Step.key("authorization"), SourceLines.Step.key(listKey)),
              SourceLines.Anchor.valueOnly(role),
              "authorization." + listKey + " 引用了未声明的角色 " + role,
              "在 roles.yaml 中声明 " + role + "，或改用已声明的角色");
        }
      }
    }

    private void checkOutcome(String id, String sourceFile, ActionTypeDef actionType) {
      List<OutcomeBranch> branches = actionType.outcome().outcomes();
      for (int branchIndex = 0; branchIndex < branches.size(); branchIndex++) {
        OutcomeBranch branch = branches.get(branchIndex);
        for (int pendingIndex = 0; pendingIndex < branch.pendingActions().size(); pendingIndex++) {
          PendingActionDef pending = branch.pendingActions().get(pendingIndex);
          if (!ontology.actionTypes().containsKey(pending.action())) {
            // 行号必须落在<b>出问题的那一个分支</b>上：多个分支都有同名的 `action:` 键
            // （`then.pendingActions[]` / `then.requiredApproval[]` 下各有一个），
            // 按 Action 作用域定位会命中第一个分支的行号 —— 那是「精确但错误」的定位，
            // 比诚实的哨兵行号 0 更有害。故按「分支下标 + 分支内元素下标」定位。
            errorInBranchAt(
                id,
                sourceFile,
                branchIndex,
                branchElementPath("pendingActions", pendingIndex),
                SourceLines.Anchor.keyAndValue("action", pending.action()),
                "pendingActions 引用的 Action " + pending.action() + " 未在 action-types/ 中声明",
                "在 action-types/ 中声明 " + pending.action() + "，或改用已声明的 Action");
          }
        }
        for (int approvalIndex = 0;
            approvalIndex < branch.requiredApproval().size();
            approvalIndex++) {
          RequiredApprovalDef approval = branch.requiredApproval().get(approvalIndex);
          if (!ontology.actionTypes().containsKey(approval.action())) {
            errorInBranchAt(
                id,
                sourceFile,
                branchIndex,
                branchElementPath("requiredApproval", approvalIndex),
                SourceLines.Anchor.keyAndValue("action", approval.action()),
                "requiredApproval 引用的 Action "
                    + approval.action()
                    + " 未在 action-types/ 中声明",
                "在 action-types/ 中声明 " + approval.action() + "，或改用已声明的 Action");
          }
        }
      }
    }

    /**
     * 分支内某个待办 / 审批元素的定位路径（相对分支节点）。
     *
     * <p>即 {@code then.<collection>[index]} —— 精确到「哪个分支里的第几个待办 / 审批」。
     */
    private static List<SourceLines.Step> branchElementPath(String collection, int index) {
      return List.of(
          SourceLines.Step.key("then"), SourceLines.Step.key(collection), SourceLines.Step.index(index));
    }

    /**
     * {@code fn.<name>} 来源的引用完整性检查。
     *
     * <p>检查两条：
     *
     * <ol>
     *   <li><b>函数名必须已声明</b> —— {@code fn.<name>} 指向的 {@link FunctionDef} 必须存在；
     *   <li><b>参数名必须与该函数的 {@code inputs} 对得上</b> —— 多余的参数名报错，
     *       缺失的必填参数（没有 {@code default} 的）也报错。
     * </ol>
     *
     * <p><b>为什么这两条属于校验期而不是加载期</b>：加载器逐文件解析，看不到跨文件的
     * {@code functions/} 声明；而「函数名存不存在」「参数名对不对得上」正是<b>引用完整性</b>问题 ——
     * 与本类已有的「target 指向未声明的对象类型」「effects.set 引用了不存在的属性」同类。
     *
     * <p><b>缺参的判定</b>：{@link FunctionParam#defaultValue()} 为 {@code null} 的入参是必填的；
     * 有默认值的入参可以省略（由函数实现自行取默认值）。
     */
    private void checkFunctionReferences(
        String id, String sourceFile, Map<String, ValueExpr> exprs, List<SourceLines.Step> path) {
      for (Map.Entry<String, ValueExpr> entry : exprs.entrySet()) {
        checkFunctionReference(id, sourceFile, entry.getValue(), path, entry.getKey());
      }
    }

    /**
     * 检查单个值表达式里的 {@code fn.} 引用及其参数。
     *
     * @param propertyKey 该表达式所在的键名（用于缺参时的行号定位锚点）
     */
    private void checkFunctionReference(
        String id,
        String sourceFile,
        ValueExpr expr,
        List<SourceLines.Step> path,
        String propertyKey) {
      if (expr == null || expr.source() != ValueSource.FN) {
        return;
      }
      String functionName = expr.path();
      FunctionDef function = ontology.functions().get(functionName);
      if (function == null) {
        errorAt(
            id,
            sourceFile,
            path,
            SourceLines.Anchor.valueOnly(functionName),
            "值表达式引用的函数 " + functionName + " 未在 functions/ 中声明",
            "在 functions/ 中声明 " + functionName + "，或改用已声明的函数");
        return;
      }
      checkFunctionParams(id, sourceFile, expr, function, path, propertyKey);
      // 参数本身可以是嵌套的函数调用 —— 递归下去检查，否则嵌套层的问题会被漏掉。
      for (Map.Entry<String, ValueExpr> entry : expr.params().entrySet()) {
        checkFunctionReference(id, sourceFile, entry.getValue(), path, entry.getKey());
      }
    }

    /**
     * 检查函数实参名与该函数声明的 {@code inputs} 是否对得上。
     *
     * <p><b>多参数报错</b>：实参名不在 {@code inputs} 里 —— 本体作者拼错了参数名，
     * 而函数实现会静默忽略它（拿到的是 {@code null}），结果是「参数没生效」却无从察觉。
     *
     * <p><b>缺参数报错</b>：{@code inputs} 里没有默认值的必填入参没有被传 —— 函数实现
     * 拿不到必需的输入，只能返回「无法判定」或直接 NPE。
     */
    private void checkFunctionParams(
        String id,
        String sourceFile,
        ValueExpr expr,
        FunctionDef function,
        List<SourceLines.Step> path,
        String propertyKey) {
      Map<String, ValueExpr> declared = expr.params();
      List<String> inputNames = new ArrayList<>();
      List<String> required = new ArrayList<>();
      for (FunctionParam input : function.inputs()) {
        inputNames.add(input.name());
        if (input.defaultValue() == null) {
          required.add(input.name());
        }
      }
      for (String paramName : declared.keySet()) {
        if (!inputNames.contains(paramName)) {
          errorAt(
              id,
              sourceFile,
              path,
              SourceLines.Anchor.keyOnly(paramName),
              "函数 " + function.id() + " 没有名为 " + paramName + " 的入参（合法值：" + inputNames + "）",
              "把参数名改为 " + inputNames + " 之一，或在 functions/ 中补齐该入参声明");
        }
      }
      for (String requiredName : required) {
        if (!declared.containsKey(requiredName)) {
          errorAt(
              id,
              sourceFile,
              path,
              SourceLines.Anchor.keyOnly(propertyKey),
              "函数 " + function.id() + " 的必填入参 " + requiredName + " 未传值",
              "在 params 中补上 " + requiredName + "，或给该入参声明默认值");
        }
      }
    }

    // ----------------------------------------------------------------
    // Function：实现类存在性
    // ----------------------------------------------------------------

    /**
     * Function 类存在性检查。
     *
     * <p>「类不存在」与「类加载失败」是<b>两件事</b>，必须分开：
     *
     * <ul>
     *   <li>类可加载 —— 通过。
     *   <li>{@link ClassNotFoundException} —— 类确实不存在 ⇒ <b>错误</b>（本体写错了类名）。
     *   <li>{@link LinkageError} —— 类在 classpath 上但链接失败（缺依赖 / 版本不符）⇒ <b>警告</b>。
     *       这是环境或构建问题，把它报成「类不存在」会把人引向错误的方向。
     * </ul>
     *
     * <p><b>不再按命名空间放行</b>：实现类真实存在于 classpath 上，
     * 「类不存在」确实意味着本体写错了类名（最典型的是类名拼错）。
     */
    private void checkFunctions() {
      for (FunctionDef function : ontology.functions().values()) {
        String ref = function.ref();
        if (ref == null || ref.isBlank()) {
          continue;
        }
        LoadOutcome outcome = loadOutcome(ref);
        if (outcome == LoadOutcome.LOADABLE) {
          continue;
        }
        if (outcome == LoadOutcome.LINKAGE_FAILED) {
          warnings.add(
              "Function "
                  + function.id()
                  + " 引用的类 "
                  + ref
                  + " 存在于 classpath 但链接失败（缺依赖 / 版本不符），无法判定其可用性："
                  + function.sourceFile());
          continue;
        }
        error(
            function.id(),
            function.sourceFile(),
            SourceLines.Anchor.keyAndValue("ref", ref),
            "Function 引用了不存在的 Java 类 " + ref,
            "实现 " + ref + " 并让编译产物进入 classpath，或改用已存在的类");
      }
    }

    /** 类加载的判定结果。 */
    private enum LoadOutcome {
      /** 类可加载。 */
      LOADABLE,
      /** 类确实不存在（{@link ClassNotFoundException}）。 */
      NOT_FOUND,
      /** 类在 classpath 上但链接失败（{@link LinkageError}）。 */
      LINKAGE_FAILED
    }

    /**
     * 判定类是否可用，并区分「不存在」与「链接失败」。
     *
     * <p>依次尝试线程上下文类加载器与本类自身的类加载器 —— 后者保证在上下文类加载器
     * 看不到本模块 jar 时仍能正确判定。语义细节见 {@link ClassAvailability}。
     */
    private LoadOutcome loadOutcome(String ref) {
      ClassAvailability.Status status =
          ClassAvailability.probe(ref, candidateClassLoaders().toArray(new ClassLoader[0]));
      return switch (status) {
        case LOADABLE -> LoadOutcome.LOADABLE;
        case NOT_FOUND -> LoadOutcome.NOT_FOUND;
        case LINKAGE_FAILED -> LoadOutcome.LINKAGE_FAILED;
      };
    }

    /** 候选类加载器：线程上下文类加载器 + 本类自身的类加载器。 */
    private List<ClassLoader> candidateClassLoaders() {
      List<ClassLoader> loaders = new ArrayList<>(2);
      ClassLoader context = Thread.currentThread().getContextClassLoader();
      if (context != null) {
        loaders.add(context);
      }
      ClassLoader own = OntologyValidator.class.getClassLoader();
      if (own != null && !loaders.contains(own)) {
        loaders.add(own);
      }
      return loaders;
    }

    // ----------------------------------------------------------------
    // Role：IAM 角色码完备性
    // ----------------------------------------------------------------

    private void checkRoles() {
      for (RoleDef role : ontology.roles()) {
        String iamRole = role.iamRole();
        if (role.internal()) {
          if (iamRole != null && !iamRole.isBlank()) {
            error(
                role.id(),
                role.sourceFile(),
                SourceLines.Anchor.keyOnly("iamRole"),
                "内部身份（internal: true）不得声明 iamRole " + iamRole,
                "去掉 iamRole 声明 —— 内部身份不占用 IAM 角色码");
          }
          continue;
        }
        if (iamRole != null && !iamRole.isBlank() && !iamRoleExists(iamRole)) {
          error(
              role.id(),
              role.sourceFile(),
              SourceLines.Anchor.keyAndValue("iamRole", iamRole),
              "角色声明的 iamRole " + iamRole + " 不在冻结参考的 IAM 角色表中",
              "改用冻结参考中已存在的 IAM 角色码，或补齐 IAM 角色表");
        }
      }

      checkApprovalReachability();
      checkExecutePermissions();
    }

    // ----------------------------------------------------------------
    // Role：审批权可达性与执行权一致性
    // ----------------------------------------------------------------

    /**
     * 要求审批的动作必须至少有一个角色持有对应的 {@code approve:<actionId>}。
     *
     * <p><b>为什么这是错误而不是警告</b>：R3 动作的<b>唯一</b>合法执行路径是
     * 「提案 → 人工审批 → 执行」。若没有任何角色持有该动作的审批权，
     * 这条路径<b>在结构上就是断的</b> —— 提案能提出来，但永远没有人能批准，
     * 动作永远执行不了。这不是「配置可能不完整」，是「这个动作不可用」。
     *
     * <p><b>为什么原来没人发现</b>：{@code authorization.allow} 与
     * {@code roles.yaml} 的 {@code permissions} 是<b>两份独立的声明</b>，
     * 谁也不校验谁。执行路径与审批路径分属两份清单，于是可以各自漂移 ——
     * 一边声明了「commander 可以执行」，另一边漏了「commander 可以审批」，
     * 结果是动作永远卡在提案阶段。
     */
    private void checkApprovalReachability() {
      for (ActionTypeDef actionType : ontology.actionTypes().values()) {
        if (!actionType.hasAuthorization() || !actionType.authorization().requireApproval()) {
          continue;
        }
        String actionId = actionType.id();
        String required = APPROVE_PERMISSION_PREFIX + actionId;
        for (RoleDef role : ontology.roles()) {
          if (role.permissions().contains(required)) {
            return;
          }
        }
        // 一个角色都没有 —— 审批通道在结构上不可达。
        error(
            actionId,
            actionType.sourceFile(),
            SourceLines.Anchor.keyOnly("requireApproval"),
            "动作 " + actionId + " 要求审批，但没有任何角色持有权限 " + required,
            "在 roles.yaml 中给至少一个角色加上 " + required + " —— 否则该动作的审批通道不可达");
      }
    }

    /**
     * {@code authorization.allow} 里的角色必须持有对应的 {@code execute:<actionId>}。
     *
     * <p><b>为什么要求一致</b>：{@code authorization.allow} 决定「谁可以执行这个动作」
     * （生成物投影成执行器的 {@code ALLOWED_ROLES}），{@code roles.yaml} 的
     * {@code permissions} 决定「这个角色在 IAM 侧被授予了什么」。两处对同一件事
     * （执行权）各写一遍，就必须对得上 —— 对不上时，两份声明<b>分家</b>：
     * 一处说「可以执行」，另一处说「没有执行权」。
     *
     * <p><b>超集还是子集</b>：这里只要求「{@code allow} 里的角色必须有 {@code execute:}」，
     * 即 {@code permissions} 是 {@code allow} 的<b>超集</b>。反方向（{@code permissions}
     * 里有 {@code execute:X} 但 {@code allow} 里没有 X）<b>不报错</b> ——
     * 那是「角色持有某个动作的执行权，但这个动作当前不开放给该角色」，
     * 属于治理上的收窄，不构成不一致。
     *
     * <p><b>admin 的豁免</b>：{@code admin} 的权限清单是 {@code ["*"]}，
     * 语义是「一切权限」。展开它需要引入通配符语义，此处按「显式列举」处理：
     * 持有 {@code "*"} 的角色视为拥有全部权限。
     */
    private void checkExecutePermissions() {
      for (ActionTypeDef actionType : ontology.actionTypes().values()) {
        if (!actionType.hasAuthorization()) {
          continue;
        }
        String actionId = actionType.id();
        String required = EXECUTE_PERMISSION_PREFIX + actionId;
        for (String role : actionType.authorization().allow()) {
          RoleDef declared = roleById(role);
          if (declared == null) {
            // 角色未声明 —— 由 checkAuthorizationRoles 报，这里不重复报。
            continue;
          }
          if (declared.permissions().contains("*")
              || declared.permissions().contains(required)) {
            continue;
          }
          errorAt(
              actionId,
              actionType.sourceFile(),
              List.of(SourceLines.Step.key("authorization"), SourceLines.Step.key("allow")),
              SourceLines.Anchor.valueOnly(role),
              "角色 "
                  + role
                  + " 在 authorization.allow 中可执行动作 "
                  + actionId
                  + "，但未在 roles.yaml 中持有权限 "
                  + required,
              "在 roles.yaml 的 " + role + " 角色里加上 " + required);
        }
      }
    }

    // ----------------------------------------------------------------
    // 基础工具
    // ----------------------------------------------------------------

    private boolean roleExists(String role) {
      for (RoleDef known : ontology.roles()) {
        if (known.id().equals(role)) {
          return true;
        }
      }
      return false;
    }

    /**
     * 按 id 取角色声明；未声明时返回 {@code null}。
     *
     * <p>与 {@link #roleExists(String)} 的区别：那个判「是否存在」，这个取「是哪一个」——
     * 权限一致性检查需要拿到角色自己的 {@code permissions} 清单。
     */
    private RoleDef roleById(String role) {
      for (RoleDef known : ontology.roles()) {
        if (known.id().equals(role)) {
          return known;
        }
      }
      return null;
    }

    private boolean iamRoleExists(String iamRole) {
      for (var role : ontology.iam().iamRoles()) {
        if (role.id().equals(iamRole)) {
          return true;
        }
      }
      return false;
    }

  private static PropertyDef propertyNamed(ObjectTypeDef objectType, String name) {
    for (PropertyDef property : objectType.properties()) {
      if (property.name().equals(name)) {
        return property;
      }
    }
    return null;
  }

  /**
   * 属性在 {@code properties} 列表中的下标。
   *
   * @return 下标；找不到时返回 {@code -1}（调用方据此放弃精确定位）
   */
  private static int propertyIndex(ObjectTypeDef objectType, String name) {
    List<PropertyDef> properties = objectType.properties();
    for (int index = 0; index < properties.size(); index++) {
      if (properties.get(index).name().equals(name)) {
        return index;
      }
    }
    return -1;
  }

    /** 属性是否已知：自身属性 ∪ 共享属性。 */
    private boolean propertyKnown(ObjectTypeDef objectType, String name) {
      if (propertyNamed(objectType, name) != null) {
        return true;
      }
      return ontology.sharedProperties().containsKey(name);
    }

    /**
     * 记录一条失败项。
     *
     * <p>行号定位不到时使用哨兵值 0，并在原因里显式说明「无法定位到具体行」。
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

    /** 定位一条失败项的行号；定位不到时返回哨兵值 0。 */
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
     * 记录一条失败项，行号定位在<b>指定分支内的指定路径</b>上。
     *
     * <p>用于「多个分支有同名键」的场景 —— 同一个 Action 的每个分支都有
     * {@code then.pendingActions} / {@code then.requiredApproval} 下的 {@code action:} 键，
     * 只按作用域定位会命中第一个分支的行号（「精确但错误」）。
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

    /**
     * 记录一条失败项，行号定位在<b>指定的 transition</b> 内。
     *
     * <p>{@code lifecycle.transitions} 里每条 transition 都有同名的 {@code from:} / {@code to:} /
     * {@code action:} 键 —— 按对象作用域定位会命中第一条 transition 的行号，
     * 那可能是<b>完全合法</b>的那一条（「精确但错误」）。
     */
    private void errorInTransition(
        String itemId,
        String sourceFile,
        int transitionIndex,
        SourceLines.Anchor anchor,
        String reason,
        String suggestion) {
      int line = lineOfTransition(itemId, sourceFile, transitionIndex, anchor);
      String fullReason =
          line == ValidationError.UNKNOWN_LINE ? reason + "（无法定位到具体行）" : reason;
      errors.add(new ValidationError(itemId, sourceFile, line, fullReason, suggestion));
    }

    private int lineOfTransition(
        String itemId, String sourceFile, int transitionIndex, SourceLines.Anchor anchor) {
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
          .locateAt(
              itemId,
              List.of(
                  SourceLines.Step.key("lifecycle"),
                  SourceLines.Step.key("transitions"),
                  SourceLines.Step.index(transitionIndex)),
              anchor)
          .orElse(ValidationError.UNKNOWN_LINE);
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

    /**
     * 记录一条失败项，行号定位在<b>作用域内的指定路径</b>上。
     *
     * <p>用于「同名键散落在定义的多个子结构里」的场景 ——
     * 例如 {@code effects.update.set} 与 {@code effects.create[].set} 各有独立的键空间。
     * 路径圈定后若锚点仍命中多处，定位器会放弃定位（哨兵行号），绝不取第一个冒充精确位置。
     */
    private void errorAt(
        String itemId,
        String sourceFile,
        List<SourceLines.Step> path,
        SourceLines.Anchor anchor,
        String reason,
        String suggestion) {
      int line = lineOfAt(itemId, sourceFile, path, anchor);
      String fullReason =
          line == ValidationError.UNKNOWN_LINE ? reason + "（无法定位到具体行）" : reason;
      errors.add(new ValidationError(itemId, sourceFile, line, fullReason, suggestion));
    }

    /**
     * 记录一条失败项，<b>明确放弃行号定位</b>（哨兵值 {@link ValidationError#UNKNOWN_LINE}）。
     *
     * <p>用于「问题位置在语义上无法唯一确定」的场景 —— 例如多条 transition 引用同一个
     * 未声明的 Action：报出哪一条 transition 都是对的，但行号只能指向其中一条，
     * 那就是「精确但错误」。此处选择诚实地不提供行号。
     */
    private void errorWithoutLine(
        String itemId, String sourceFile, String reason, String suggestion) {
      errors.add(
          new ValidationError(
              itemId,
              sourceFile,
              ValidationError.UNKNOWN_LINE,
              reason + "（无法定位到具体行）",
              suggestion));
    }

    private int lineOfAt(
        String itemId,
        String sourceFile,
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
      return lines.locateAt(itemId, path, anchor).orElse(ValidationError.UNKNOWN_LINE);
    }

    /**
     * 解析源文件的绝对路径。
     *
     * <p>优先用本体根目录 + 相对 POSIX 路径；失败时回落到 {@code OntologySources} 的绝对路径索引。
     */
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
