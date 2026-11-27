import type {
  ActionAudit,
  ActionResult,
  ActionProposal,
  ApiError,
  ApprovalRequest,
  ControlOrder,
  DisposalTask,
  InspectionTask,
  OntologyGeneration,
  OntologyOverview,
  OntologyFileChange,
  OntologyReloadResult,
  OntologyRuntimeStatus,
  OntologySection,
  OntologyTree,
  OntologyValidation,
  PagedResponse,
  PendingAction,
  PendingExecutionResult,
  Vessel,
} from './types'

/**
 * 请求层。
 *
 * <p>三件事在这里收口，避免散落在组件里：
 * ① <b>错误码 → 人话</b>：后端返回的是契约错误码（RISK_REQUIRES_APPROVAL 等），
 *    界面要显示「这条要审批才能执行」，不能把错误码原样扔给用户。
 * ② <b>身份头</b>：角色走 {@code X-Role}，动作执行还要带 {@code Idempotency-Key}。
 * ③ <b>分页参数</b>：治理端点的 page 从 0 起。
 */

/** 当前操作者角色 —— 值班台用它决定能不能执行、执行被谁拦下。 */
let currentRole = 'commander'

export function setRole(role: string): void {
  currentRole = role
}

export function getRole(): string {
  return currentRole
}

/**
 * 请求失败时抛出的错误。
 *
 * <p>带上 HTTP 状态与后端的契约错误码 —— 前端据此区分
 * 「权限不够」「要审批」「参数不对」，而不是笼统地显示「操作失败」。
 */
export class RequestFailure extends Error {
  readonly status: number
  readonly errorCode: string

  constructor(status: number, errorCode: string, message: string) {
    super(message)
    this.name = 'RequestFailure'
    this.status = status
    this.errorCode = errorCode
  }
}

/** 错误码 → 界面可读的说明。 */
const ERROR_TEXT: Record<string, string> = {
  RISK_REQUIRES_APPROVAL: '这条是不可逆动作，必须先走审批 —— 工作台不能代替审批人。',
  PERMISSION_DENIED: '当前角色没有这个权限，换个角色再试。',
  PRECONDITION_FAILED: '这条待办已经处理过了，状态不是待执行。',
  NOT_FOUND: '记录不存在，可能已被其他人处理。',
  INVALID_ARGUMENT: '参数不合法。',
  IDEMPOTENCY_MISMATCH: '同一幂等键带了不同参数，请换一次操作。',
  BRANCH_UNMATCHED: '动作执行后的结果没有命中任何分支，事务已回滚。',
}

/** 把后端错误翻译成界面文案。 */
export function explain(error: unknown): string {
  if (error instanceof RequestFailure) {
    return ERROR_TEXT[error.errorCode] ?? error.message
  }
  if (error instanceof Error) {
    return error.message
  }
  return '未知错误'
}

async function request<T>(path: string, init: RequestInit = {}): Promise<T> {
  return requestWith<T>(path, init, false)
}

/**
 * 请求，但允许某些状态码<b>作为正常结果返回</b>。
 *
 * <p><b>为什么需要</b>：「热加载被拒」不是请求失败 —— 请求成功了，
 * 服务端<b>照常返回了</b>「这次改动不能热加载、旧版本继续生效」。
 * 那是业务结果，不是错误。
 *
 * <p>若把它当异常抛出去，界面只能显示一句「操作失败」——
 * 而使用者真正需要知道的是「为什么没生效、哪些改动没生效」。
 */
async function requestWith<T>(
  path: string,
  init: RequestInit,
  allowRejection: boolean,
): Promise<T> {
  const headers = new Headers(init.headers)
  headers.set('Accept', 'application/json')
  if (init.body) {
    headers.set('Content-Type', 'application/json')
  }
  // 角色头在治理查询端点也要带 —— 服务端按它做数据范围过滤。
  headers.set('X-Role', currentRole)

  const response = await fetch(path, { ...init, headers })
  const text = await response.text()
  const payload: unknown = text ? JSON.parse(text) : null

  if (!response.ok) {
    if (allowRejection && response.status === 422) {
      // 422 = 本体没通过校验 —— 旧版本继续生效，这是正常结果。
      return payload as T
    }
    const error = payload as ApiError | null
    throw new RequestFailure(
      response.status,
      error?.errorCode ?? 'UNKNOWN',
      error?.message ?? `请求失败（HTTP ${response.status}）`,
    )
  }
  return payload as T
}

/** 查询治理四表。 */
export const governance = {
  pendingActions(params: { status?: string; actionId?: string } = {}) {
    const query = new URLSearchParams()
    if (params.status) query.set('status', params.status)
    if (params.actionId) query.set('actionId', params.actionId)
    const suffix = query.toString() ? `?${query}` : ''
    return request<PagedResponse<PendingAction>>(`/api/v1/pending-actions${suffix}`)
  },

  approvalRequests(params: { status?: string; actionId?: string } = {}) {
    const query = new URLSearchParams()
    if (params.status) query.set('status', params.status)
    if (params.actionId) query.set('actionId', params.actionId)
    const suffix = query.toString() ? `?${query}` : ''
    return request<PagedResponse<ApprovalRequest>>(`/api/v1/approval-requests${suffix}`)
  },

  proposals(params: { status?: string; actionId?: string } = {}) {
    const query = new URLSearchParams()
    if (params.status) query.set('status', params.status)
    if (params.actionId) query.set('actionId', params.actionId)
    const suffix = query.toString() ? `?${query}` : ''
    return request<PagedResponse<ActionProposal>>(`/api/v1/action-proposals${suffix}`)
  },

  audits(params: { actionId?: string; targetKey?: string } = {}) {
    const query = new URLSearchParams()
    if (params.actionId) query.set('actionId', params.actionId)
    if (params.targetKey) query.set('targetKey', params.targetKey)
    const suffix = query.toString() ? `?${query}` : ''
    return request<PagedResponse<ActionAudit>>(`/api/v1/action-audits${suffix}`)
  },
}

/** 查询业务对象列表。 */
export const objects = {
  vessels: () => request<PagedResponse<Vessel>>('/api/v1/otp-vessel'),
  controlOrders: () => request<PagedResponse<ControlOrder>>('/api/v1/otp-control-order'),
  inspectionTasks: () => request<PagedResponse<InspectionTask>>('/api/v1/otp-inspection-task'),
  disposalTasks: () => request<PagedResponse<DisposalTask>>('/api/v1/otp-disposal-task'),
}

/**
 * 执行一条待办。
 *
 * <p>幂等键由<b>待办 id</b>派生 —— 服务端也用同一个键。
 * 双击或网络重试都会重放首次结果，不会产生第二份副作用。
 */
export function executePendingAction(
  id: string,
  params: Record<string, unknown> = {},
): Promise<PendingExecutionResult> {
  return request<PendingExecutionResult>(`/api/v1/pending-actions/${encodeURIComponent(id)}/execute`, {
    method: 'POST',
    headers: {
      'X-Role': currentRole,
      'Idempotency-Key': `pending-action:${id}`,
    },
    body: JSON.stringify(params),
  })
}

/**
 * 执行一个动作。
 *
 * <p>幂等键带上调用方的意图标识 —— 同一次意图重复提交只生效一次。
 */
export function executeAction(
  actionId: string,
  params: Record<string, unknown>,
  idempotencyKey: string,
): Promise<ActionResult> {
  return request<ActionResult>(`/api/v1/actions/${encodeURIComponent(actionId)}`, {
    method: 'POST',
    headers: {
      'X-Role': currentRole,
      'Idempotency-Key': idempotencyKey,
    },
    body: JSON.stringify(params),
  })
}

/**
 * 本体工作台。
 *
 * <p>本体就是仓库里的 YAML 文件 —— 界面直接编辑它们，
 * Git 直接看到改动，构建直接消费它们。没有第二份真源。
 */
export const ontology = {
  /** 本体要素树。 */
  tree: () => request<OntologyTree>('/api/v1/ontology/tree'),

  /** 本体概览 —— 要素计数。 */
  overview: () => request<OntologyOverview>('/api/v1/ontology/overview'),

  /** 读一个章节的原始 YAML。 */
  section: (path: string) =>
    request<OntologySection>(`/api/v1/ontology/sections/${encodePath(path)}`),

  /**
   * 保存一个章节。
   *
   * <p>后端会<b>先校验再落盘</b> —— 校验不过则原文件不动，
   * 并返回带行号的错误。所以这里失败时不抛普通错误，
   * 而是带上校验明细供界面逐条展示。
   */
  saveSection: (path: string, content: string, expectedHash?: string) =>
    request<{ path: string; hash: string; warnings: string[]; message: string }>(
      `/api/v1/ontology/sections/${encodePath(path)}`,
      {
        method: 'PUT',
        body: JSON.stringify({ content, expectedHash }),
      },
    ),

  /**
   * <b>批量提交本体改动</b> —— 新增、修改、删除本体要素的正确入口。
   *
   * <p><b>为什么不用 saveSection 逐个存</b>：新增一个要素至少要同时改三处
   * （新建文件 + {@code ontology.yaml} 声明 + {@code roles.yaml} 权限），
   * 而校验规则要求三处<b>同时成立</b>。逐个存会陷入鸡生蛋死锁 ——
   * 每一处单独存都因「另外两处还没改」而失败，于是哪儿都改不动。
   *
   * <p>后端把整批改动放进同一份临时副本里整体校验，
   * <b>要么一起通过并落盘，要么一起不通过</b>。
   */
  commitChanges: (changes: OntologyFileChange[]) =>
    request<{
      message: string
      changedFiles: string[]
      deletedFiles: string[]
      warnings: string[]
    }>('/api/v1/ontology/changes', {
      method: 'POST',
      headers: { 'X-Role': 'admin' },
      body: JSON.stringify({ changes }),
    }),

  /** 校验本体。 */
  validate: () => request<OntologyValidation>('/api/v1/ontology/validate', { method: 'POST' }),

  /**
   * 把本体重新加载到运行时。
   *
   * <p>这是「改本体不用重启」的那一步。成功后，运行中的动作立刻按新本体执行。
   *
   * <p>失败时<b>不抛</b>普通错误 —— 失败也是正常业务结果（旧版本继续生效），
   * 但要把「哪些改动没生效、为什么」带回来展示。
   */
  reload: () =>
    requestWith<OntologyReloadResult>(
      '/api/v1/ontology/reload',
      {
        method: 'POST',
        headers: { 'X-Role': 'admin' },
      },
      true,
    ),

  /** 运行时当前生效的本体状态。 */
  runtimeStatus: () => request<OntologyRuntimeStatus>('/api/v1/ontology/runtime-status'),

  /** 从本体生成代码。 */
  generate: () => request<OntologyGeneration>('/api/v1/ontology/generate', { method: 'POST' }),

  /** 冻结参考区（只读）。 */
  references: () =>
    request<{ files: { path: string; content: string }[]; note: string }>(
      '/api/v1/ontology/references',
    ),
}

/** 路径里的斜杠不能被编码掉 —— 否则后端收到的是一段扁平的字符串。 */
function encodePath(path: string): string {
  return path.split('/').map(encodeURIComponent).join('/')
}

