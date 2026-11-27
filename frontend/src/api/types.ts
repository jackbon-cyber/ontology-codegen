/**
 * 接口契约类型定义。
 *
 * <p>字段名与后端<b>逐字段对齐</b>，来源有二：
 * ① 运行中的服务实测响应（`/api/v1/otp-*` 与 `/api/v1/pending-actions` 等）；
 * ② 生成的 `openapi.yaml` 中的治理端点说明。
 *
 * <p>本文件是前端与后端之间的<b>唯一契约载体</b> —— 字段名或类型对不上，
 * 页面就会在运行时拿到 undefined 而不报错。改后端字段时必须同步改这里。
 */

/** 治理四表的分页响应体 —— 治理端点统一用这个形状。 */
export interface PagedResponse<T> {
  content: T[]
  total: number
  page: number
  size: number
}

/** 待办（pending_action 表）。 */
export interface PendingAction {
  id: string
  /** 来源动作 id，如 submitInspectionResult。 */
  sourceAction: string
  /** 待办目标的对象类型，如 otp_inspection_task。 */
  targetObjectType: string
  /** 目标对象的定位键值。 */
  targetKey: string
  /** 待执行的动作 id —— 执行时按这个动作自身的契约走。 */
  actionId: string
  /** 待办状态：PENDING / DONE。 */
  status: string
  createdAt: string
  /** 登记的参数 —— 执行时作为动作的入参。 */
  params: Record<string, unknown>
}

/** 审批单（approval_request 表）。 */
export interface ApprovalRequest {
  id: string
  actionId: string
  status: string
  requestedBy: string | null
  approvedBy: string | null
  requestedAt: string
  decidedAt: string | null
  params: Record<string, unknown>
}

/** 动作提案（action_proposal 表）。 */
export interface ActionProposal {
  id: string
  actionId: string
  status: string
  requestedBy: string | null
  approvedBy: string | null
  requestedAt: string
  decidedAt: string | null
  params: Record<string, unknown>
}

/** 审计留痕（action_audit 表）。 */
export interface ActionAudit {
  id: string
  actionId: string
  targetObjectType: string
  targetKey: string
  /** 实际执行者。 */
  operator: string
  /** 批准者 —— 与执行者分列，不覆盖。 */
  approvedBy: string | null
  executedAt: string
  logFieldsJson: string
  beforeJson: string
  afterJson: string
}

/** 船舶（otp_vessel）。 */
export interface Vessel {
  vesselId: string
  vesselName: string
  vesselType: string
  flag: string | null
  grossTonnage: number | null
  isDangerous: boolean
}

/** 布控指令（otp_control_order）。 */
export interface ControlOrder {
  orderCode: string
  vesselId: string
  controlType: string
  status: string
  effectiveFrom: string
  effectiveTo: string | null
  ruleRef: string | null
  releaseReason: string | null
}

/** 查验任务（otp_inspection_task）。 */
export interface InspectionTask {
  taskCode: string
  taskType: string
  status: string
  assigneeId: string | null
  sourceOrderCode: string | null
  verificationResult: string | null
  verifiedBy: string | null
  verifiedAt: string | null
  conclusion: string | null
  evidenceRefs: string[]
  alertRef: string | null
}

/** 处置任务（otp_disposal_task）。 */
export interface DisposalTask {
  taskCode: string
  taskType: string
  status: string
  assigneeId: string | null
  sourceOrderCode: string | null
  conclusion: string | null
  feedback: string | null
}

/** Action 执行的响应体。 */
export interface ActionResult {
  data: Record<string, unknown>
  emittedEvents: string[]
  pendingActions: string[]
  approvals: string[]
}

/** 工作台执行待办的响应体。 */
export interface PendingExecutionResult {
  pendingActionId: string
  actionId: string
  status: string
  data: Record<string, unknown>
  emittedEvents: string[]
  pendingActions: string[]
  approvals: string[]
}

/** 统一错误体的形状 —— 后端全局异常处理器产出。 */
export interface ApiError {
  errorCode: string
  message: string
}

/* ------------------------------------------------------------------ *
 * 本体工作台
 *
 * 本体就是仓库里的 YAML 文件 —— 不落库，没有第二份真源。
 * 下面的类型与后端 OntologyController 的响应体逐字段对齐。
 * ------------------------------------------------------------------ */

/** 本体树里的一个分组（按目录归类）。 */
export interface OntologyTreeGroup {
  /** 目录名，如 object-types；根目录是空串。 */
  directory: string
  /** 中文标签。 */
  label: string
  /** 该组是否可编辑 —— 冻结参考区为 false。 */
  editable: boolean
  /** 该组下的文件相对路径。 */
  files: string[]
}

/** 本体要素树。 */
export interface OntologyTree {
  /** 本体根目录的绝对路径。 */
  root: string
  /** 本体目录是否存在。 */
  exists: boolean
  groups: OntologyTreeGroup[]
}

/** 一个本体章节（= 一个 YAML 文件）。 */
export interface OntologySection {
  /** 相对本体根的路径。 */
  path: string
  /** 原始 YAML 文本。 */
  content: string
  /** 是否可编辑。 */
  editable: boolean
}

/** 本体概览 —— 要素计数。 */
export interface OntologyOverview {
  root: string
  exists: boolean
  version?: string
  domain?: string
  objectTypeCount?: number
  actionTypeCount?: number
  linkTypeCount?: number
  functionCount?: number
  roleCount?: number
  /** 本体加载失败时的说明。 */
  message?: string
}

/** 校验错误 —— 带精确到行的位置。 */
export interface OntologyValidationError {
  /** 出错项的 id（对象类型 id / 动作 id 等）。 */
  itemId: string
  /** 出错文件。 */
  file: string
  /** 行号；0 表示无法定位（不伪造行号）。 */
  line: number
  /** 是否带可用行号。 */
  hasLine: boolean
  /** 出了什么问题。 */
  reason: string
  /** 该怎么改。 */
  suggestion: string
}

/** 校验结果。 */
export interface OntologyValidation {
  valid: boolean
  errors: OntologyValidationError[]
  warnings: string[]
}

/**
 * 一处本体文件改动。
 *
 * <p><b>为什么改动是「一批」而不是「一个文件」</b>：新增一个本体要素
 * 至少要同时改三处 —— 新建要素文件、在 {@code ontology.yaml} 里声明、
 * 在 {@code roles.yaml} 里给它执行权。而校验规则要求这三处<b>同时成立</b>。
 * 逐个存会陷入鸡生蛋死锁：每一处单独存都因「另外两处还没改」而失败。
 */
export interface OntologyFileChange {
  /** 相对本体根的路径，如 {@code action-types/xxx.yaml}。 */
  path: string
  /** 操作类型。 */
  operation: 'CREATE' | 'UPDATE' | 'DELETE'
  /** 新内容 —— {@code DELETE} 时忽略。 */
  content?: string
}

/** 生成结果。 */
export interface OntologyGeneration {
  fileCount: number
  files: string[]
  outputRoot: string
  message: string
}

/**
 * 热加载结果。
 *
 * <p>{@code ok} 为 false 表示<b>没有换版</b> —— 旧版本继续生效。
 * 这不是「请求失败」，是「这次改动不能热加载」——
 * 界面要把它当正常结果展示，而不是红色报错。
 */
export interface OntologyReloadResult {
  ok: boolean
  errorCode?: string
  message: string
  versionChanged?: boolean
  changedActions?: string[]
  addedActions?: string[]
  removedActions?: string[]
  changedObjectTypes?: string[]
  actionCount?: number
  hasChanges?: boolean
  warnings?: string[]
  errors?: OntologyValidationError[]
}

/** 运行时当前生效的本体状态。 */
export interface OntologyRuntimeStatus {
  version: string
  loadedAt: number
  declaredActions: string[]
  declaredObjectTypes: string[]
  interpretedActions: string[]
  message: string
  /**
   * 对象类型的属性清单 —— 按 id 索引。
   *
   * <p>新建动作时用它生成 {@code effects.set}：动作的副作用只能写
   * 目标对象真实存在的属性，前端写死字段名必然校验失败。
   */
  objectTypes?: Record<string, OntologyObjectTypeCatalog>
}

/** 一个对象类型的元数据。 */
export interface OntologyObjectTypeCatalog {
  /** 对象类型 id。 */
  id: string
  /** 对象类型名。 */
  name?: string
  /** 身份键 —— 动作的 {@code targetKey} 只能取这些值。 */
  identityKeys: string[]
  /** 属性清单（保持本体声明顺序）。 */
  properties: OntologyPropertyCatalog[]
  /** 是否声明了状态机。 */
  hasLifecycle?: boolean
}

/** 一个属性的元数据。 */
export interface OntologyPropertyCatalog {
  /** 属性名。 */
  name: string
  /** 属性类型。 */
  type: string
  /** 是否必填。 */
  required: boolean
  /** 枚举取值 —— 空数组表示不是枚举字段。 */
  enumValues: string[]
  /** 默认值 —— 没有默认值时为 null。 */
  defaultValue?: string | null
  /** 是否是身份键。 */
  identityKey: boolean
}

