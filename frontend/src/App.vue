<script setup lang="ts">
/**
 * 边检值班台。
 *
 * <p>页面的主角是<b>待办队列</b> —— 系统告诉人「有事要做」，
 * 人得能立刻看见是什么事、决定做不做、点了之后事真的办了。
 * 其余页签是背景信息。
 */
import { computed, onMounted, ref } from 'vue'
import PendingTicket from './components/PendingTicket.vue'
import ObjectTable from './components/ObjectTable.vue'
import AuditTrail from './components/AuditTrail.vue'
import Approvals from './components/Approvals.vue'
import OntologyWorkbench from './components/OntologyWorkbench.vue'
import { executePendingAction, explain, getRole, governance, objects, setRole } from './api/client'
import type { PendingAction } from './api/types'

/** 页签。 */
type Tab = 'duty' | 'orders' | 'tasks' | 'vessels' | 'approvals' | 'audit' | 'ontology'

const tab = ref<Tab>('duty')

/** 待办 —— 页面主角，单独取以便执行后即时刷新。 */
const pending = ref<PendingAction[]>([])
const loading = ref(true)
const error = ref('')

/** 正在执行的待办 id —— 逐条禁用，避免双击。 */
const busyId = ref('')

/** 提示条。 */
const toast = ref<{ title: string; detail: string; isError: boolean } | null>(null)

/** 角色列表 —— 与本体 roles.yaml 一致。 */
const ROLES = ['duty_officer', 'inspector', 'commander', 'admin']

const role = ref(getRole())

/** 值班状态条上的计数。 */
const counts = ref({ pending: 0, approvals: 0, activeOrders: 0, openTasks: 0 })

/** 页签的显示名。 */
const TAB_LABEL: Record<Tab, string> = {
  duty: '值班台',
  orders: '布控指令',
  tasks: '查验与处置',
  vessels: '船舶',
  approvals: '审批与提案',
  audit: '审计留痕',
  ontology: '本体建模',
}

/** 读取待办与计数。 */
async function refresh(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const [pendingResult, approvalResult, orderResult, taskResult] = await Promise.all([
      governance.pendingActions(),
      governance.approvalRequests(),
      objects.controlOrders(),
      objects.inspectionTasks(),
    ])
    pending.value = pendingResult.content
    counts.value = {
      pending: pendingResult.content.filter((item) => item.status === 'PENDING').length,
      approvals: approvalResult.content.filter((item) => item.status === 'PENDING').length,
      activeOrders: orderResult.content.filter((item) => item.status === 'ACTIVE').length,
      openTasks: taskResult.content.filter((item) => item.status !== 'DONE').length,
    }
  } catch (e) {
    error.value = explain(e)
  } finally {
    loading.value = false
  }
}

onMounted(refresh)

/** 切换角色 —— 换的是「谁在值班」，权限随角色变。 */
function changeRole(next: string): void {
  setRole(next)
  role.value = next
  void refresh()
}

/** 执行一条待办。 */
async function run(action: PendingAction): Promise<void> {
  busyId.value = action.id
  try {
    const result = await executePendingAction(action.id, action.params)
    toast.value = {
      title: '执行完成',
      detail: `${result.actionId} 已执行，产出事件：${result.emittedEvents.join('、') || '（无）'}`,
      isError: false,
    }
    await refresh()
  } catch (e) {
    toast.value = {
      title: '执行未通过',
      detail: explain(e),
      isError: true,
    }
    // 失败后仍要刷新 —— 待办状态可能已变（比如被闸门拦下时状态不变，
    // 但被别的操作处理过时会变）。
    await refresh()
  } finally {
    busyId.value = ''
  }
}

/** 关闭提示条。 */
function dismissToast(): void {
  toast.value = null
}

/** 待办队列里待执行的数量。 */
const openCount = computed(() => counts.value.pending)
</script>

<template>
  <div class="shell">
    <!-- 侧栏：业务对象导航 -->
    <nav class="sidebar" aria-label="业务对象导航">
      <div class="brand">
        <p class="brand-name">边检值班台</p>
        <p class="brand-sub">本体投影 · 治理闭环</p>
      </div>

      <button
        v-for="(label, key) in TAB_LABEL"
        :key="key"
        class="nav-item"
        :class="{ 'is-active': tab === key }"
        type="button"
        @click="tab = key"
      >
        <span>{{ label }}</span>
        <span
          v-if="key === 'duty' && openCount > 0"
          class="nav-count is-alert"
        >{{ openCount }}</span>
        <span v-else-if="key === 'approvals' && counts.approvals > 0" class="nav-count is-alert">
          {{ counts.approvals }}
        </span>
      </button>
    </nav>

    <div class="main">
      <!-- 值班状态条：现在有多少事等着人 -->
      <div class="duty-strip">
        <div class="duty-cell">
          <p class="duty-value" :class="{ 'is-signal': counts.pending > 0 }">{{ counts.pending }}</p>
          <p class="duty-label">待处理待办</p>
        </div>
        <div class="duty-cell">
          <p class="duty-value" :class="{ 'is-signal': counts.approvals > 0 }">{{ counts.approvals }}</p>
          <p class="duty-label">待审批动作</p>
        </div>
        <div class="duty-cell">
          <p class="duty-value">{{ counts.activeOrders }}</p>
          <p class="duty-label">生效布控</p>
        </div>
        <div class="duty-cell">
          <p class="duty-value is-beacon">{{ counts.openTasks }}</p>
          <p class="duty-label">在办查验</p>
        </div>

        <div class="duty-role">
          <label for="role-select">值班角色</label>
          <select id="role-select" class="role-select" :value="role" @change="changeRole(($event.target as HTMLSelectElement).value)">
            <option v-for="item in ROLES" :key="item" :value="item">{{ item }}</option>
          </select>
        </div>
      </div>

      <main class="content">
        <!-- 值班台：待办队列 -->
        <template v-if="tab === 'duty'">
          <div class="section-head">
            <h2 class="section-title">待办队列</h2>
            <p class="section-note">
              执行按待执行动作自身的契约走 —— 参数、目标、规则、权限、R3 闸门逐条照查
            </p>
          </div>

          <div v-if="loading">
            <div class="scan" aria-hidden="true"></div>
            <div class="state">正在读取…</div>
          </div>

          <div v-else-if="error" class="state is-error">
            <div class="state-title">读取失败</div>
            <div>{{ error }}</div>
          </div>

          <div v-else-if="pending.length === 0" class="state">
            <div class="state-title">没有待办</div>
            <div>查验结论命中后，会在这里出现需要人工执行的处置任务</div>
          </div>

          <div v-else class="queue">
            <PendingTicket
              v-for="item in pending"
              :key="item.id"
              :action="item"
              :busy="busyId === item.id"
              @execute="run"
            />
          </div>
        </template>

        <!-- 业务对象列表 -->
        <template v-else-if="tab === 'orders'">
          <div class="section-head">
            <h2 class="section-title">布控指令</h2>
            <p class="section-note">布控指令不经直写端点变更 —— 只能走动作</p>
          </div>
          <ObjectTable
            :load="objects.controlOrders"
            :columns="[
              { key: 'orderCode', label: '指令号' },
              { key: 'vesselId', label: '船舶' },
              { key: 'controlType', label: '类型' },
              { key: 'status', label: '状态' },
              { key: 'effectiveFrom', label: '生效时间' },
              { key: 'ruleRef', label: '规则' },
            ]"
            empty-hint="没有生效的布控指令"
          />
        </template>

        <template v-else-if="tab === 'tasks'">
          <div class="section-head">
            <h2 class="section-title">查验与处置</h2>
            <p class="section-note">查验三态（待办 / 办理中 / 已结）与处置三态各自流转</p>
          </div>
          <ObjectTable
            :load="objects.inspectionTasks"
            :columns="[
              { key: 'taskCode', label: '查验编号' },
              { key: 'status', label: '状态' },
              { key: 'sourceOrderCode', label: '来源指令' },
              { key: 'assigneeId', label: '核查员' },
              { key: 'verificationResult', label: '结论' },
              { key: 'conclusion', label: '说明' },
            ]"
            empty-hint="还没有查验任务"
          />

          <div class="section-head" style="margin-top: 28px">
            <h2 class="section-title">处置任务</h2>
          </div>
          <ObjectTable
            :load="objects.disposalTasks"
            :columns="[
              { key: 'taskCode', label: '处置编号' },
              { key: 'status', label: '状态' },
              { key: 'sourceOrderCode', label: '来源指令' },
              { key: 'assigneeId', label: '处置人' },
              { key: 'feedback', label: '处置反馈' },
            ]"
            empty-hint="没有处置任务"
          />
        </template>

        <template v-else-if="tab === 'vessels'">
          <div class="section-head">
            <h2 class="section-title">船舶</h2>
            <p class="section-note">布控指令按船舶身份键关联</p>
          </div>
          <ObjectTable
            :load="objects.vessels"
            :columns="[
              { key: 'vesselId', label: '船舶编号' },
              { key: 'vesselName', label: '船名' },
              { key: 'vesselType', label: '类型' },
              { key: 'flag', label: '船旗' },
              { key: 'grossTonnage', label: '总吨' },
              { key: 'isDangerous', label: '危险品' },
            ]"
            empty-hint="没有船舶记录"
          />
        </template>

        <template v-else-if="tab === 'approvals'">
          <Approvals />
        </template>

        <template v-else-if="tab === 'audit'">
          <AuditTrail />
        </template>

        <!-- 本体建模：本体是唯一真源 —— 这个页签是它的入口 -->
        <template v-else-if="tab === 'ontology'">
          <OntologyWorkbench />
        </template>
      </main>
    </div>

    <!-- 提示条 -->
    <div
      v-if="toast"
      class="toast"
      :class="{ 'is-error': toast.isError }"
      role="status"
      @click="dismissToast"
    >
      <div class="toast-title">{{ toast.title }}</div>
      <div class="toast-detail">{{ toast.detail }}</div>
    </div>
  </div>
</template>
