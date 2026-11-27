<script setup lang="ts">
/**
 * 审批单与提案页。
 *
 * <p>这一页刻意<b>没有「批准」按钮</b>。
 *
 * <p>原因：R3 动作的审批走的是 Action 自身的审批通道
 * （提案 → 审批 → 执行），那是后端契约的一部分。
 * 在这个页面上另起一个「批准」按钮，等于给治理体系开后门 ——
 * 而且那个后门不会经过审批人审计、不会记录谁批的。
 *
 * <p>所以这一页只做<b>查看</b>：让值班员知道「有哪些事在等人批」，
 * 以及「这些事为什么不能在工作台直接执行」。
 */
import { ref, onMounted } from 'vue'
import StatusBadge from './StatusBadge.vue'
import { governance } from '../api/client'
import type { ActionProposal, ApprovalRequest } from '../api/types'

const approvals = ref<ApprovalRequest[]>([])
const proposals = ref<ActionProposal[]>([])
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try {
    const [approvalResult, proposalResult] = await Promise.all([
      governance.approvalRequests(),
      governance.proposals(),
    ])
    approvals.value = approvalResult.content
    proposals.value = proposalResult.content
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
})

/** 参数条目。 */
function params(obj: { params: Record<string, unknown> }): [string, unknown][] {
  return Object.entries(obj.params)
}
</script>

<template>
  <div class="section-head">
    <h2 class="section-title">待审批与提案</h2>
    <p class="section-note">审批权在动作自身的通道里 —— 这一页只看不批</p>
  </div>

  <div v-if="loading">
    <div class="scan" aria-hidden="true"></div>
    <div class="state">正在读取…</div>
  </div>

  <div v-else-if="error" class="state is-error">
    <div class="state-title">读取失败</div>
    <div>{{ error }}</div>
  </div>

  <div v-else style="display: flex; flex-direction: column; gap: 24px">
    <section>
      <h3 style="font-size: 13px; font-weight: 600; margin: 0 0 10px; color: var(--ink-muted)">
        审批单 · {{ approvals.length }}
      </h3>
      <div v-if="approvals.length === 0" class="state">当前没有待审批的动作</div>
      <div v-else class="queue">
        <article v-for="item in approvals" :key="item.id" class="ticket">
          <div class="ticket-rail" :style="{ background: item.status === 'PENDING' ? 'var(--signal)' : 'var(--beacon-dim)' }"></div>
          <div class="ticket-main">
            <div class="ticket-head">
              <span class="ticket-action">{{ item.actionId }}</span>
              <StatusBadge :value="item.status" />
            </div>
            <div class="ticket-meta">
              <span><b>发起</b>{{ item.requestedBy ?? '—' }}</span>
              <span><b>批准</b>{{ item.approvedBy ?? '尚未批准' }}</span>
              <span><b>发起于</b>{{ item.requestedAt }}</span>
            </div>
            <div v-if="params(item).length" class="ticket-params">
              <span v-for="[key, value] in params(item)" :key="key" :style="{ marginRight: '18px' }">
                {{ key }}=<b style="color: var(--ink)">{{ value }}</b>
              </span>
            </div>
          </div>
        </article>
      </div>
    </section>

    <section>
      <h3 style="font-size: 13px; font-weight: 600; margin: 0 0 10px; color: var(--ink-muted)">
        动作提案 · {{ proposals.length }}
      </h3>
      <div v-if="proposals.length === 0" class="state">当前没有提案</div>
      <div v-else class="queue">
        <article v-for="item in proposals" :key="item.id" class="ticket">
          <div class="ticket-rail" :style="{ background: item.status === 'PENDING' ? 'var(--signal)' : 'var(--beacon-dim)' }"></div>
          <div class="ticket-main">
            <div class="ticket-head">
              <span class="ticket-action">{{ item.actionId }}</span>
              <StatusBadge :value="item.status" />
            </div>
            <div class="ticket-meta">
              <span><b>发起</b>{{ item.requestedBy ?? '—' }}</span>
              <span><b>批准</b>{{ item.approvedBy ?? '尚未批准' }}</span>
            </div>
          </div>
        </article>
      </div>
    </section>
  </div>
</template>
