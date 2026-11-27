package com.example.border.app.runtime;

import com.example.border.app.action.ActionEventPublisher;
import com.example.border.app.action.ApprovalService;
import com.example.border.app.action.AuditService;
import com.example.border.app.action.IdempotencyRecordEntity;
import com.example.border.app.action.IdempotencyService;
import com.example.border.app.action.PendingActionService;
import com.example.border.app.entity.ControlOrderEntity;
import com.example.border.app.entity.DisposalTaskEntity;
import com.example.border.app.entity.InspectionTaskEntity;
import com.example.border.app.entity.PersonEntity;
import com.example.border.app.entity.TerminalEntity;
import com.example.border.app.entity.VesselEntity;
import com.example.border.app.entity.WardEntity;
import com.example.border.app.repository.ControlOrderRepository;
import com.example.border.app.repository.DisposalTaskRepository;
import com.example.border.app.repository.InspectionTaskRepository;
import com.example.border.app.repository.PersonRepository;
import com.example.border.app.repository.TerminalRepository;
import com.example.border.app.repository.VesselRepository;
import com.example.border.app.repository.WardRepository;
import com.example.border.app.support.UlidGenerator;
import com.example.border.ontology.action.ActionRequest;
import com.example.border.ontology.action.ActionResult;
import com.example.border.ontology.action.IdempotencyException;
import com.example.border.ontology.action.expression.RuleEvaluator;
import com.example.border.ontology.action.value.ValueResolver;
import com.example.border.ontology.loader.OntologyLoader;
import com.example.border.ontology.model.ObjectTypeDef;
import com.example.border.ontology.model.Ontology;
import com.example.border.ontology.model.PropertyDef;
import com.example.border.ontology.runtime.InterpretedActionExecutor;
import com.example.border.ontology.runtime.ReflectiveObjectAccessor;
import com.example.border.ontology.runtime.RuntimeActionEngine;
import jakarta.annotation.PostConstruct;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 运行时动作引擎的装配 —— 把解释器接到真实的治理设施与数据访问上。
 *
 * <p><b>它做什么</b>：从本体目录读 YAML，装配出一个由本体驱动的动作引擎。
 * 引擎可以<b>在运行中整体替换</b> —— 这就是「改本体不用重启」的落点。
 *
 * <p><b>为什么可以整体替换</b>：引擎是<b>不可变</b>的 ——
 * 它持有的动作声明、值求值器、规则求值器在构造后不再变。
 * 换版就是换掉一个引用，正在执行的动作用旧版跑完，新动作用新版。
 * 这让「热加载」不需要暂停业务，也不需要在换版中途处理一半新一半旧的请求。
 *
 * <p><b>换版必须原子</b>：{@link AtomicReference} 的读是无锁的，
 * 换版是一次 {@code set}。不存在「读到半新半旧的引擎」这种状态。
 *
 * <p><b>治理设施与生成物共用</b>：待办、审批单、审计、幂等、事件发布
 * 全部是生成物里的服务，本类只是把它们适配成引擎要的接口。
 * <b>不另建一套治理实现</b> —— 那会造成「两条治理链」，
 * 审计与事件都记两份，是治理体系最不能出的错。
 *
 * <p><b>事务边界</b>：用 {@code TransactionTemplate} 显式划界 ——
 * 解释器是普通对象，没有 Spring 代理，注解不会生效。
 */
@Component
public class RuntimeActionEngineFactory {

  /** 本体目录。 */
  private final Path ontologyDir;

  private final ControlOrderRepository controlOrderRepository;
  private final DisposalTaskRepository disposalTaskRepository;
  private final InspectionTaskRepository inspectionTaskRepository;
  private final PersonRepository personRepository;
  private final TerminalRepository terminalRepository;
  private final VesselRepository vesselRepository;
  private final WardRepository wardRepository;
  private final PendingActionService pendingActionService;
  private final ApprovalService approvalService;
  private final AuditService auditService;
  private final IdempotencyService idempotencyService;
  private final ActionEventPublisher eventPublisher;
  private final org.springframework.transaction.support.TransactionTemplate transactionTemplate;

  /**
   * 当前生效的引擎版本。
   *
   * <p>{@code volatile} 引用 + 不可变引擎 —— 读不加锁，换版只写一次引用。
   */
  private final AtomicReference<EngineVersion> current = new AtomicReference<>();

  public RuntimeActionEngineFactory(
      @Value("${app.ontology.dir:../ontology}") String ontologyDir,
      ControlOrderRepository controlOrderRepository,
      DisposalTaskRepository disposalTaskRepository,
      InspectionTaskRepository inspectionTaskRepository,
      PersonRepository personRepository,
      TerminalRepository terminalRepository,
      VesselRepository vesselRepository,
      WardRepository wardRepository,
      PendingActionService pendingActionService,
      ApprovalService approvalService,
      AuditService auditService,
      IdempotencyService idempotencyService,
      ActionEventPublisher eventPublisher,
      org.springframework.transaction.support.TransactionTemplate transactionTemplate) {
    this.ontologyDir = Path.of(ontologyDir).toAbsolutePath().normalize();
    this.controlOrderRepository = controlOrderRepository;
    this.disposalTaskRepository = disposalTaskRepository;
    this.inspectionTaskRepository = inspectionTaskRepository;
    this.personRepository = personRepository;
    this.terminalRepository = terminalRepository;
    this.vesselRepository = vesselRepository;
    this.wardRepository = wardRepository;
    this.pendingActionService = pendingActionService;
    this.approvalService = approvalService;
    this.auditService = auditService;
    this.idempotencyService = idempotencyService;
    this.eventPublisher = eventPublisher;
    this.transactionTemplate = transactionTemplate;
  }

  @PostConstruct
  void initialize() {
    Ontology ontology = new OntologyLoader().load(ontologyDir);
    current.set(buildEngine(ontology));
  }

  // ==================================================================
  // 换版
  // ==================================================================

  /**
   * 重新加载本体并整体替换引擎。
   *
   * <p><b>先建新版，成功才换</b>：新版本在<b>完全构造成功</b>之前，
   * 旧版本照常服务。若加载或校验失败，抛异常，<b>旧版本原封不动继续跑</b>。
   *
   * <p><b>绝不做「半生效」</b>：换版要么全成、要么全不成。
   * 半生效的症状是「有的动作按新规则跑、有的按旧规则跑」——
   * 那比「没生效」危险得多，因为没人知道哪个动作是新的。
   *
   * @param newOntology 新版本本体（已由调用方加载并校验通过）
   * @return 换版结果 —— 新旧版本对比
   */
  public ReloadResult reload(Ontology newOntology) {
    EngineVersion previous = current.get();
    EngineVersion next = buildEngine(newOntology);

    // 构建成功后才换 —— 换版是最后一步，且只有一步。
    current.set(next);

    return ReloadResult.between(previous, next);
  }

  /** 装配一个引擎版本。 */
  private EngineVersion buildEngine(Ontology ontology) {
    ReflectiveObjectAccessor objects =
        new ReflectiveObjectAccessor().withIdGenerator(UlidGenerator::newUlid);
    bindObjectTypes(objects, ontology);

    RuntimeActionEngine engine =
        new RuntimeActionEngine(
            ontology.actionTypes(),
            objects,
            new AppGovernance(),
            ValueResolver.of(Map.of()),
            RuleEvaluator.create(),
            transactionRunner(),
            ontology.linkTypes(),
            ontology.objectTypes());

    return new EngineVersion(ontology, engine, objects, System.currentTimeMillis());
  }

  /**
   * 当前生效的对象访问器 —— 供通用对象查询与关系遍历使用。
   *
   * <p><b>为什么把它暴露出去</b>：智能体要「按业务条件查对象」与「沿关系走到下一个对象」，
   * 这两件事都需要知道「对象类型对应哪个实体、关系落在哪个字段上」。
   * 那些信息只在<b>绑定表</b>里 —— 绑定表是运行时根据本体 + 生成物装配出来的，
   * 从本体 YAML 推导不出来（实体与字段名是生成期的裁决结果）。
   *
   * <p><b>取的是当前版本</b>：与 {@link #engine()} 一样，每次都取当前生效的那一版，
   * 否则热加载后查询会走旧的绑定。
   *
   * @return 当前版本的对象访问器
   */
  public ReflectiveObjectAccessor objects() {
    return current.get().objects();
  }

  /** 装配好的引擎 —— 当前生效的那一版。 */
  public RuntimeActionEngine engine() {
    return current.get().engine();
  }

  /** 当前生效的本体快照。 */
  public Ontology currentOntology() {
    return current.get().ontology();
  }

  /** 当前版本的装载时刻。 */
  public long currentLoadedAt() {
    return current.get().loadedAt();
  }

  // ==================================================================
  // 事务边界
  // ==================================================================

  /**
   * 事务边界 —— 与生成物里 {@code <Action>Transaction} 上的 {@code @Transactional} 等价。
   *
   * <p><b>为什么用 {@code TransactionTemplate} 而不是注解</b>：
   * 解释器是普通对象，没有 Spring 代理，注解不会生效。
   * {@code TransactionTemplate} 是显式的事务边界，语义与注解完全一致，
   * 且<b>回滚语义只有一处</b> —— 与生成物「事务边界只在事务段一处」的约定相同。
   */
  private InterpretedActionExecutor.TransactionRunner transactionRunner() {
    return new InterpretedActionExecutor.TransactionRunner() {
      @Override
      public <T> T inTransaction(java.util.function.Supplier<T> action) {
        return transactionTemplate.execute(status -> action.get());
      }
    };
  }

  // ==================================================================
  // 对象类型绑定
  // ==================================================================

  /** 把本体里的对象类型绑定到实体与仓储。 */
  private void bindObjectTypes(ReflectiveObjectAccessor objects, Ontology ontology) {
    // 共享属性所有对象类型都继承 —— 快照必须包含它们，
    // 否则「快照相等」的对拍会因字段集不同而失败。
    List<PropertyDef> shared = new ArrayList<>(ontology.sharedProperties().values());

    bind(objects, ontology, "otp_control_order", shared, ControlOrderEntity.class, controlOrderRepository, "findByOrderCode");
    bind(objects, ontology, "otp_disposal_task", shared, DisposalTaskEntity.class, disposalTaskRepository, "findByTaskCode");
    bind(objects, ontology, "otp_inspection_task", shared, InspectionTaskEntity.class, inspectionTaskRepository, "findByTaskCode");
    bind(objects, ontology, "otp_person", shared, PersonEntity.class, personRepository, "findByPersonId");
    bind(objects, ontology, "otp_terminal", shared, TerminalEntity.class, terminalRepository, "findByTerminalCode");
    bind(objects, ontology, "otp_vessel", shared, VesselEntity.class, vesselRepository, "findByVesselId");
    bind(objects, ontology, "otp_ward", shared, WardEntity.class, wardRepository, "findByWardCode");

    bindLinks(objects, ontology);
  }

  /** 绑定一个对象类型（本体里没有该类型就跳过）。 */
  private void bind(
      ReflectiveObjectAccessor objects,
      Ontology ontology,
      String objectTypeId,
      List<PropertyDef> shared,
      Class<?> entityClass,
      Object repository,
      String finder) {
    ObjectTypeDef type = ontology.objectTypes().get(objectTypeId);
    if (type == null) {
      return;
    }
    objects.bind(type, shared, entityClass, repository, finder);
  }

  /**
   * 绑定关系类型。
   *
   * <p><b>为什么必须显式绑定</b>：关系的持久化形态（外键落在哪张表的哪一列、
   * 实体上的关联字段叫什么）由<b>生成期的关系裁决</b>决定 ——
   * 运行时从本体 YAML 读不出来，也不该读出来：
   * 那套裁决已经固化在实体类里，运行时再裁决一遍必然与它分叉。
   *
   * <p>这里绑的是<b>已生成实体的形状</b>，不是重新推导形状。
   */
  private void bindLinks(ReflectiveObjectAccessor objects, Ontology ontology) {
    // link id → (源对象类型, 目标对象类型, 源实体上的关联字段)
    // 字段名与生成器的 toCamelCase(link.id()) 口径一致。
    bindLink(objects, ontology, "BELONGS_TO_WARD", "otp_control_order", "otp_ward", "belongsToWard");
    bindLink(objects, ontology, "MATCHES_VESSEL", "otp_control_order", "otp_vessel", "matchesVessel");
    bindLink(objects, ontology, "GENERATES_TASK", "otp_control_order", "otp_inspection_task", "generatesTask");
    bindLink(objects, ontology, "DERIVED_FROM_ORDER", "otp_inspection_task", "otp_control_order", "generatesTask");
    bindLink(objects, ontology, "ASSIGNED_TO", "otp_inspection_task", "otp_person", "assignedTo");
    bindLink(objects, ontology, "AT_BERTH", "otp_vessel", "otp_terminal", "atBerth");
    bindLink(objects, ontology, "HAS_ORDER", "otp_vessel", "otp_control_order", "hasOrder");
  }

  /** 绑定一条关系（本体里没有该关系就跳过）。 */
  private void bindLink(
      ReflectiveObjectAccessor objects,
      Ontology ontology,
      String linkId,
      String sourceObjectType,
      String targetObjectType,
      String fieldName) {
    com.example.border.ontology.model.LinkTypeDef linkType = ontology.linkTypes().get(linkId);
    if (linkType == null) {
      return;
    }
    objects.bindLink(
        new ReflectiveObjectAccessor.LinkBinding(
            linkType.id(),
            sourceObjectType,
            targetObjectType,
            linkType.cardinality(),
            fieldName,
            null));
  }

  // ==================================================================
  // 治理设施适配
  // ==================================================================

  /**
   * 治理设施适配 —— 把生成物里的服务接到引擎要的接口上。
   *
   * <p><b>刻意复用生成物里的服务，而不是另写一套</b>：
   * 待办、审批单、审计、幂等、事件发布都是治理四表的写入入口，
   * 另写一套意味着同一份事实落两处 —— 审计与事件都会记两份。
   */
  private final class AppGovernance implements RuntimeActionEngine.Governance {

    @Override
    public void claimIdempotency(ActionRequest request) {
      idempotencyService.claim(
          request.idempotencyKey(),
          request.actionId(),
          idempotencyService.hashRequest(request.params()));
    }

    @Override
    public void completeIdempotency(ActionRequest request, ActionResult result) {
      idempotencyService.complete(
          request.idempotencyKey(), idempotencyService.toJson(result));
    }

    @Override
    public ActionResult checkIdempotency(ActionRequest request) {
      String key = request.idempotencyKey();
      if (key == null || key.isBlank()) {
        // 缺键的判断在解释器里 —— 它知道本动作是否要求幂等键
        // （声明了 effects 的写操作，或 R3 动作）。
        // 这里不重复判断，否则两处判据可能分叉。
        return null;
      }
      IdempotencyRecordEntity existing = idempotencyService.find(key);
      if (existing == null) {
        return null;
      }
      String hash = idempotencyService.hashRequest(request.params());
      if (!hash.equals(existing.getRequestHash())
          || !request.actionId().equals(existing.getActionId())) {
        throw new IdempotencyException(
            "幂等键 " + key + " 已用于不同的请求体（错误码 IDEMPOTENCY_MISMATCH）", key);
      }
      return idempotencyService.toResult(existing);
    }

    @Override
    public String createPendingAction(
        String sourceAction,
        String targetObjectType,
        String targetKey,
        com.example.border.ontology.model.PendingActionDef spec,
        Map<String, Object> params) {
      return pendingActionService
          .create(sourceAction, targetObjectType, targetKey, spec.action(), params)
          .getId();
    }

    @Override
    public String createApproval(
        String action,
        Map<String, Object> params,
        String requestedBy,
        String sourceAction,
        String targetObjectType,
        String targetKey) {
      return approvalService.create(action, params, requestedBy).getId();
    }

    @Override
    public void recordAudit(
        String actionId,
        String targetObjectType,
        String targetKey,
        String operator,
        String approvedBy,
        List<String> logFields,
        Map<String, Object> before,
        Map<String, Object> after) {
      auditService.record(
          actionId, targetObjectType, targetKey, operator, approvedBy, logFields, before, after);
    }

    @Override
    public List<String> publishEvents(List<Map<String, Object>> events) {
      return eventPublisher.publishAfterCommit(events);
    }
  }

  // ==================================================================
  // 版本
  // ==================================================================

  /**
   * 一个引擎版本。
   *
   * @param ontology 该版本对应的本体快照
   * @param engine 该版本的引擎
   * @param objects 该版本的对象访问器（实体与关系的绑定）
   * @param loadedAt 装载时刻（毫秒）
   */
  public record EngineVersion(
      Ontology ontology, RuntimeActionEngine engine, ReflectiveObjectAccessor objects, long loadedAt) {}

  /**
   * 换版结果 —— 告诉使用者「什么变了、什么没变」。
   *
   * @param actionIds 新版本认识的动作 id
   * @param changedActions 声明发生变化的动作 id
   * @param addedActions 新增的动作 id
   * @param removedActions 移除的动作 id
   * @param objectTypeIds 新版本认识的对象类型 id
   * @param changedObjectTypes 声明发生变化的对象类型 id
   * @param loadedAt 换版时刻
   */
  public record ReloadResult(
      List<String> actionIds,
      List<String> changedActions,
      List<String> addedActions,
      List<String> removedActions,
      List<String> objectTypeIds,
      List<String> changedObjectTypes,
      long loadedAt) {

    public ReloadResult {
      actionIds = actionIds == null ? List.of() : List.copyOf(actionIds);
      changedActions = changedActions == null ? List.of() : List.copyOf(changedActions);
      addedActions = addedActions == null ? List.of() : List.copyOf(addedActions);
      removedActions = removedActions == null ? List.of() : List.copyOf(removedActions);
      objectTypeIds = objectTypeIds == null ? List.of() : List.copyOf(objectTypeIds);
      changedObjectTypes =
          changedObjectTypes == null ? List.of() : List.copyOf(changedObjectTypes);
    }

    /** 是否有任何变化。 */
    public boolean hasChanges() {
      return !changedActions.isEmpty()
          || !addedActions.isEmpty()
          || !removedActions.isEmpty()
          || !changedObjectTypes.isEmpty();
    }

    /** 对比新旧两个版本，算出差异。 */
    static ReloadResult between(EngineVersion previous, EngineVersion next) {
      Ontology oldOntology = previous == null ? null : previous.ontology();
      Ontology newOntology = next.ontology();

      List<String> changedActions = new ArrayList<>();
      List<String> addedActions = new ArrayList<>();
      List<String> removedActions = new ArrayList<>();

      if (oldOntology == null) {
        addedActions.addAll(newOntology.actionTypes().keySet());
      } else {
        for (Map.Entry<String, com.example.border.ontology.model.ActionTypeDef> entry :
            newOntology.actionTypes().entrySet()) {
          com.example.border.ontology.model.ActionTypeDef old =
              oldOntology.actionTypes().get(entry.getKey());
          if (old == null) {
            addedActions.add(entry.getKey());
          } else if (!old.equals(entry.getValue())) {
            changedActions.add(entry.getKey());
          }
        }
        for (String oldId : oldOntology.actionTypes().keySet()) {
          if (!newOntology.actionTypes().containsKey(oldId)) {
            removedActions.add(oldId);
          }
        }
      }

      List<String> changedObjectTypes = new ArrayList<>();
      if (oldOntology != null) {
        for (Map.Entry<String, ObjectTypeDef> entry : newOntology.objectTypes().entrySet()) {
          ObjectTypeDef old = oldOntology.objectTypes().get(entry.getKey());
          if (old != null && !old.equals(entry.getValue())) {
            changedObjectTypes.add(entry.getKey());
          }
        }
      }

      return new ReloadResult(
          new ArrayList<>(newOntology.actionTypes().keySet()),
          changedActions,
          addedActions,
          removedActions,
          new ArrayList<>(newOntology.objectTypes().keySet()),
          changedObjectTypes,
          next.loadedAt());
    }
  }
}
