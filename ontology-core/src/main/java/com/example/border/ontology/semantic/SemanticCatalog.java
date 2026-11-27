package com.example.border.ontology.semantic;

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
import com.example.border.ontology.model.OutcomeBranch;
import com.example.border.ontology.model.OutcomeDef;
import com.example.border.ontology.model.PendingActionDef;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.model.RequiredApprovalDef;
import com.example.border.ontology.model.RoleDef;
import com.example.border.ontology.model.RuleDef;
import com.example.border.ontology.model.TransitionDef;
import com.example.border.ontology.model.UpdateEffect;
import com.example.border.ontology.model.ValueExpr;
import com.example.border.ontology.model.ValueSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语义目录 —— 把本体快照投影成「智能体看得懂」的语义视图。
 *
 * <h2>它解决什么</h2>
 *
 * <p>智能体要回答四个问题：<b>有哪些实体</b>、<b>实体之间有什么关系</b>、
 * <b>有哪些规则</b>、<b>能执行什么动作</b>。
 * 本体 YAML 里这些信息<b>全都有</b>，但它们是「写给人和代码生成器看的」——
 * 散在七个文件里，字段名是本体的内部语言。
 *
 * <p>本类把它们聚成一份<b>自洽的、结构化的</b>视图：每个对象类型带身份键、
 * 属性与状态机；每条关系带方向、基数与语义；每个动作带入参、规则、权限、
 * 副作用与分支。
 *
 * <h2>为什么是「投影」而不是「再读一遍 YAML」</h2>
 *
 * <p>目录必须与<b>运行时真正在跑的那一版本体</b>一致。
 * 直接读 YAML 会出现「文件改了但热加载没做」的情形 ——
 * 智能体看到的语义与实际执行的行为分叉，那是最难查的一类不一致。
 * 所以本类只接受一份 {@link Ontology} 快照，由调用方保证它来自运行时。
 *
 * <h2>为什么保留声明顺序</h2>
 *
 * <p>本体里 {@code Map} 全部按 YAML 声明顺序保序，本目录原样透传 ——
 * 智能体看到的「第一个动作」「第一个关系」应当与本体作者写下的顺序一致，
 * 而不是取决于哈希表的迭代顺序。
 */
public record SemanticCatalog(
    String version,
    String domain,
    List<ObjectType> objectTypes,
    List<LinkType> linkTypes,
    List<Action> actions,
    List<Function> functions,
    List<Role> roles) {

  public SemanticCatalog {
    objectTypes = List.copyOf(objectTypes);
    linkTypes = List.copyOf(linkTypes);
    actions = List.copyOf(actions);
    functions = List.copyOf(functions);
    roles = List.copyOf(roles);
  }

  /**
   * 把本体快照投影成语义目录。
   *
   * @param ontology 本体快照
   * @return 语义目录
   */
  public static SemanticCatalog project(Ontology ontology) {
    return new SemanticCatalog(
        ontology.version(),
        ontology.domain(),
        projectObjectTypes(ontology),
        projectLinkTypes(ontology),
        projectActions(ontology),
        projectFunctions(ontology),
        projectRoles(ontology));
  }

  // ==================================================================
  // 查找
  // ==================================================================

  /** 按 id 取对象类型；不存在时返回 {@code null}。 */
  public ObjectType objectType(String id) {
    for (ObjectType type : objectTypes) {
      if (type.id().equals(id)) {
        return type;
      }
    }
    return null;
  }

  /** 按 id 取关系类型；不存在时返回 {@code null}。 */
  public LinkType linkType(String id) {
    for (LinkType link : linkTypes) {
      if (link.id().equals(id)) {
        return link;
      }
    }
    return null;
  }

  /** 按 id 取动作；不存在时返回 {@code null}。 */
  public Action action(String id) {
    for (Action action : actions) {
      if (action.id().equals(id)) {
        return action;
      }
    }
    return null;
  }

  /** 以某个对象类型为源或目标的关系类型。 */
  public List<LinkType> linksOf(String objectTypeId) {
    List<LinkType> result = new ArrayList<>();
    for (LinkType link : linkTypes) {
      if (link.source().equals(objectTypeId) || link.target().equals(objectTypeId)) {
        result.add(link);
      }
    }
    return result;
  }

  /** 作用在某个对象类型上的动作。 */
  public List<Action> actionsOn(String objectTypeId) {
    List<Action> result = new ArrayList<>();
    for (Action action : actions) {
      if (action.target().equals(objectTypeId)) {
        result.add(action);
      }
    }
    return result;
  }

  // ==================================================================
  // 投影
  // ==================================================================

  private static List<ObjectType> projectObjectTypes(Ontology ontology) {
    List<ObjectType> result = new ArrayList<>();
    for (ObjectTypeDef def : ontology.objectTypes().values()) {
      result.add(
          new ObjectType(
              def.id(),
              def.name(),
              def.description(),
              def.domain(),
              List.copyOf(def.identityKeys()),
              projectProperties(def.properties()),
              projectLifecycle(def),
              projectPermissions(def.permissions())));
    }
    return result;
  }

  private static List<Property> projectProperties(List<PropertyDef> definitions) {
    List<Property> result = new ArrayList<>();
    for (PropertyDef def : definitions) {
      result.add(
          new Property(
              def.name(),
              def.type(),
              def.required(),
              def.description(),
              List.copyOf(def.enumValues()),
              def.defaultValue(),
              def.collection(),
              def.auto()));
    }
    return result;
  }

  /** 状态机 —— 「哪些动作能把对象从哪个状态推到哪个状态」就是本体里的规则之一。 */
  private static Lifecycle projectLifecycle(ObjectTypeDef def) {
    if (!def.hasLifecycle()) {
      return null;
    }
    LifecycleDef lifecycle = def.lifecycle();
    List<Transition> transitions = new ArrayList<>();
    for (TransitionDef transition : lifecycle.transitions()) {
      transitions.add(
          new Transition(transition.from(), transition.to(), transition.action()));
    }
    return new Lifecycle(
        lifecycle.stateField(),
        lifecycle.initial(),
        List.copyOf(transitions),
        List.copyOf(lifecycle.externalStates()));
  }

  private static Map<String, List<String>> projectPermissions(
      Map<String, List<String>> permissions) {
    Map<String, List<String>> copy = new LinkedHashMap<>();
    permissions.forEach((dimension, roles) -> copy.put(dimension, List.copyOf(roles)));
    return Collections.unmodifiableMap(copy);
  }

  private static List<LinkType> projectLinkTypes(Ontology ontology) {
    List<LinkType> result = new ArrayList<>();
    for (LinkTypeDef def : ontology.linkTypes().values()) {
      result.add(
          new LinkType(
              def.id(),
              def.name(),
              def.description(),
              def.source(),
              def.target(),
              def.cardinality(),
              def.inverse(),
              List.copyOf(def.permissions().getOrDefault("read", List.of()))));
    }
    return result;
  }

  private static List<Action> projectActions(Ontology ontology) {
    List<Action> result = new ArrayList<>();
    for (ActionTypeDef def : ontology.actionTypes().values()) {
      result.add(
          new Action(
              def.id(),
              def.name(),
              def.summary(),
              def.riskLevel(),
              def.target(),
              def.targetKey(),
              projectParameters(def),
              projectRules(def),
              projectAuthorization(def),
              projectEffects(def),
              projectOutcomes(def),
              List.copyOf(def.auditLogFields()),
              def.sourceFile(),
              Action.computeRequiresApproval(def)));
    }
    return result;
  }

  private static List<Parameter> projectParameters(ActionTypeDef def) {
    if (!def.hasRequest()) {
      return List.of();
    }
    List<Parameter> result = new ArrayList<>();
    for (PropertyDef property : def.request().properties()) {
      result.add(
          new Parameter(
              property.name(),
              property.type(),
              property.required(),
              property.description(),
              List.copyOf(property.enumValues()),
              property.defaultValue(),
              property.collection()));
    }
    return result;
  }

  private static List<Rule> projectRules(ActionTypeDef def) {
    List<Rule> result = new ArrayList<>();
    for (RuleDef rule : def.validation()) {
      result.add(new Rule(rule.expr(), rule.message()));
    }
    return result;
  }

  private static Authorization projectAuthorization(ActionTypeDef def) {
    if (!def.hasAuthorization()) {
      return null;
    }
    AuthorizationDef authorization = def.authorization();
    return new Authorization(
        List.copyOf(authorization.allow()),
        List.copyOf(authorization.deny()),
        authorization.requireApproval());
  }

  private static Effects projectEffects(ActionTypeDef def) {
    if (!def.hasEffects()) {
      return null;
    }
    EffectDef effects = def.effects();
    List<PropertyUpdate> updates = new ArrayList<>();
    UpdateEffect update = effects.update();
    if (update != null) {
      update
          .set()
          .forEach(
              (property, expression) ->
                  updates.add(new PropertyUpdate(update.object(), property, projectValue(expression))));
    }
    List<ObjectCreation> creations = new ArrayList<>();
    for (CreateEffect create : effects.create()) {
      Map<String, ValueExpression> values = new LinkedHashMap<>();
      create.set().forEach((key, expression) -> values.put(key, projectValue(expression)));
      creations.add(new ObjectCreation(create.object(), values));
    }
    List<RelationChange> relations = new ArrayList<>();
    for (LinkEffect link : effects.links()) {
      relations.add(new RelationChange(link.link(), projectValue(link.target())));
    }
    return new Effects(List.copyOf(updates), List.copyOf(creations), List.copyOf(relations));
  }

  private static List<Outcome> projectOutcomes(ActionTypeDef def) {
    if (!def.hasOutcome()) {
      return List.of();
    }
    OutcomeDef outcome = def.outcome();
    List<Branch> branches = new ArrayList<>();
    for (OutcomeBranch branch : outcome.outcomes()) {
      branches.add(
          new Branch(
              projectCondition(branch.when()),
              projectPendingActions(branch.pendingActions()),
              projectApprovals(branch.requiredApproval()),
              projectEvents(branch.events())));
    }
    return List.of(new Outcome(outcome.field(), List.copyOf(branches)));
  }

  private static Condition projectCondition(ConditionDef condition) {
    if (condition == null) {
      return null;
    }
    return new Condition(condition.operator(), condition.value());
  }

  /** 需人工审批的后续动作 —— 只留动作 id，参数由运行时按分支求值算出。 */
  private static List<String> projectApprovals(List<RequiredApprovalDef> approvals) {
    List<String> result = new ArrayList<>();
    for (RequiredApprovalDef approval : approvals) {
      result.add(approval.action());
    }
    return result;
  }

  /**
   * 分支触发的后续动作 —— 只留动作 id。
   *
   * <p>参数不在此处展开：分支参数是<b>值表达式</b>，要等运行时才知道取值。
   * 智能体需要真实参数时，走「试运行（dry-run）」—— 那条路径返回求值后的分支与实参。
   */
  private static List<String> projectPendingActions(List<PendingActionDef> pendingActions) {
    List<String> result = new ArrayList<>();
    for (PendingActionDef pending : pendingActions) {
      result.add(pending.action());
    }
    return result;
  }

  private static List<EventSpec> projectEvents(List<EventDef> events) {
    List<EventSpec> result = new ArrayList<>();
    for (EventDef event : events) {
      Map<String, ValueExpression> payload = new LinkedHashMap<>();
      event.payload().forEach((key, expression) -> payload.put(key, projectValue(expression)));
      result.add(new EventSpec(event.type(), payload));
    }
    return result;
  }

  private static List<Function> projectFunctions(Ontology ontology) {
    List<Function> result = new ArrayList<>();
    for (FunctionDef def : ontology.functions().values()) {
      List<FunctionInput> inputs = new ArrayList<>();
      for (FunctionParam input : def.inputs()) {
        inputs.add(new FunctionInput(input.name(), input.type(), input.defaultValue()));
      }
      result.add(
          new Function(
              def.id(),
              def.name(),
              def.kind(),
              List.copyOf(inputs),
              def.language(),
              def.ref()));
    }
    return result;
  }

  private static List<Role> projectRoles(Ontology ontology) {
    List<Role> result = new ArrayList<>();
    for (RoleDef def : ontology.roles()) {
      result.add(
          new Role(
              def.id(),
              def.name(),
              def.iamRole(),
              def.internal(),
              List.copyOf(def.permissions())));
    }
    return result;
  }

  // ==================================================================
  // 视图类型
  // ==================================================================

  /**
   * 一个对象类型 —— 「有哪些实体」以及每个实体的属性与状态机。
   *
   * @param id 对象类型 id
   * @param name 中文名
   * @param description 业务语义说明（可空）
   * @param domain 业务域（可空，回落到本体级 domain）
   * @param identityKeys 身份键 —— 业务上唯一识别一个对象的那几个属性
   * @param properties 属性清单
   * @param lifecycle 状态机（可空）
   * @param permissions 读/写权限维度 → 角色清单
   */
  public record ObjectType(
      String id,
      String name,
      String description,
      String domain,
      List<String> identityKeys,
      List<Property> properties,
      Lifecycle lifecycle,
      Map<String, List<String>> permissions) {}

  /** 一个属性。 */
  public record Property(
      String name,
      String type,
      boolean required,
      String description,
      List<String> enumValues,
      Object defaultValue,
      boolean collection,
      boolean auto) {}

  /** 状态机 —— 「动作如何驱动状态流转」的规则。 */
  public record Lifecycle(
      String stateField, String initial, List<Transition> transitions, List<String> externalStates) {}

  /** 一条状态迁移。 */
  public record Transition(String from, String to, String action) {}

  /**
   * 一个关系类型 —— 「实体之间有什么关系」。
   *
   * @param id 关系 id
   * @param name 中文名
   * @param description 业务语义说明（可空）
   * @param source 源对象类型
   * @param target 目标对象类型
   * @param cardinality 基数
   * @param inverse 反向关系 id（可空）
   * @param readableBy 可读该关系的角色
   */
  public record LinkType(
      String id,
      String name,
      String description,
      String source,
      String target,
      String cardinality,
      String inverse,
      List<String> readableBy) {}

  /**
   * 一个动作类型 —— 「能执行什么动作」及其全部契约。
   *
   * @param id 动作 id
   * @param name 中文名
   * @param summary 业务说明（可空）
   * @param riskLevel 风险等级 R1/R2/R3
   * @param target 目标对象类型
   * @param targetKey 目标定位键（可空 —— 创建型动作没有）
   * @param parameters 入参声明
   * @param rules 业务前置规则
   * @param authorization 授权声明（可空）
   * @param effects 副作用声明（可空）
   * @param outcomes 条件化分支
   * @param auditFields 审计留痕字段
   * @param sourceFile 声明所在的本体文件
   * @param requiresApproval 该动作是否需要人工审批
   */
  public record Action(
      String id,
      String name,
      String summary,
      String riskLevel,
      String target,
      String targetKey,
      List<Parameter> parameters,
      List<Rule> rules,
      Authorization authorization,
      Effects effects,
      List<Outcome> outcomes,
      List<String> auditFields,
      String sourceFile,
      boolean requiresApproval) {

    /**
     * 该动作是否需要人工审批 —— <b>判据与运行时完全一致</b>。
     *
     * <p>风险等级为 R3，或显式声明了 {@code authorization.requireApproval}。
     * 两处判据若分家，智能体会得到「以为可以直接执行、实际被闸门拦下」的错误预期。
     *
     * <p><b>为什么它是 record 的一个组件而不是一个普通方法</b>：
     * 它必须<b>出现在目录的 JSON 里</b> —— 智能体是通过读目录来判断
     * 「这个动作要不要走审批」的。普通方法不会被序列化器输出，
     * 那等于这个字段对智能体不存在。
     */
    public static boolean computeRequiresApproval(ActionTypeDef def) {
      return "R3".equals(def.riskLevel())
          || (def.hasAuthorization() && def.authorization().requireApproval());
    }
  }

  /** 一个入参。 */
  public record Parameter(
      String name,
      String type,
      boolean required,
      String description,
      List<String> enumValues,
      Object defaultValue,
      boolean collection) {}

  /** 一条业务前置规则。 */
  public record Rule(String expression, String message) {}

  /** 授权声明。 */
  public record Authorization(
      List<String> allow, List<String> deny, boolean requireApproval) {}

  /** 副作用声明。 */
  public record Effects(
      List<PropertyUpdate> updates,
      List<ObjectCreation> creations,
      List<RelationChange> relations) {}

  /** 一条属性更新。 */
  public record PropertyUpdate(String object, String property, ValueExpression value) {}

  /** 一个待创建对象。 */
  public record ObjectCreation(String object, Map<String, ValueExpression> values) {}

  /** 一条待建立关系。 */
  public record RelationChange(String link, ValueExpression target) {}

  /** 值表达式 —— 「这个值从哪来」。 */
  public record ValueExpression(
      ValueSource source, String path, Object literal, String transform, Map<String, ValueExpression> params) {}

  /** 条件化分支。 */
  public record Outcome(String field, List<Branch> branches) {}

  /** 一个分支。 */
  public record Branch(
      Condition condition,
      List<String> pendingActions,
      List<String> requiredApprovals,
      List<EventSpec> events) {}

  /** 分支条件。 */
  public record Condition(String operator, Object value) {}

  /**
   * 把本体里的值表达式投影成语义视图。
   *
   * @param expr 本体值表达式（可空 —— 创建型动作的某些值允许缺省）
   * @return 语义值表达式（可空）
   */
  private static ValueExpression projectValue(ValueExpr expr) {
    if (expr == null) {
      return null;
    }
    Map<String, ValueExpression> params = new LinkedHashMap<>();
    if (expr.params() != null) {
      expr.params().forEach((key, value) -> params.put(key, projectValue(value)));
    }
    return new ValueExpression(
        expr.source(), expr.path(), expr.literal(), expr.transform(), params);
  }

  /** 分支产出的事件。 */
  public record EventSpec(String type, Map<String, ValueExpression> payload) {}
  /** 一个函数 —— 「规则由哪个函数算出」。 */
  public record Function(
      String id,
      String name,
      String kind,
      List<FunctionInput> inputs,
      String language,
      String ref) {}

  /** 一个函数入参。 */
  public record FunctionInput(String name, String type, Object defaultValue) {}

  /** 一个角色 —— 「谁可以做这个动作」。 */
  public record Role(
      String id, String name, String iamRole, boolean internal, List<String> permissions) {}
}
