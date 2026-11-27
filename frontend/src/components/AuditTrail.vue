<script setup lang="ts">
/**
 * 审计留痕页。
 *
 * <p>审计是「谁在什么时候对什么做了什么、变了哪些字段」——
 * 所以这里把 before/after 展开成逐字段对照，而不是塞一坨 JSON。
 */
import { ref, onMounted } from 'vue'
import StatusBadge from './StatusBadge.vue'
import { governance } from '../api/client'
import type { ActionAudit } from '../api/types'

const audits = ref<ActionAudit[]>([])
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try {
    const result = await governance.audits()
    audits.value = result.content
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
})

/** 把 logFieldsJson 解析成「字段 → 前后值」的可读对照。 */
function fieldDiff(audit: ActionAudit): { name: string; before: string; after: string }[] {
  try {
    const parsed = JSON.parse(audit.logFieldsJson) as Record<
      string,
      { before: unknown; after: unknown }
    >
    return Object.entries(parsed).map(([name, pair]) => ({
      name,
      before: format(pair.before),
      after: format(pair.after),
    }))
  } catch {
    return []
  }
}

function format(value: unknown): string {
  if (value === null || value === undefined) return '—'
  if (Array.isArray(value)) return value.length ? value.join(', ') : '（空）'
  return String(value)
}
</script>

<template>
  <div class="section-head">
    <h2 class="section-title">审计留痕</h2>
    <p class="section-note">执行者与批准者分列 —— 谁执行的、谁批准的，不会混成一个人</p>
  </div>

  <div v-if="loading">
    <div class="scan" aria-hidden="true"></div>
    <div class="state">正在读取…</div>
  </div>

  <div v-else-if="error" class="state is-error">
    <div class="state-title">读取失败</div>
    <div>{{ error }}</div>
  </div>

  <div v-else-if="audits.length === 0" class="state">
    <div class="state-title">暂无审计记录</div>
    <div>执行一次动作后，这里会留下取证记录</div>
  </div>

  <div v-else style="display: flex; flex-direction: column; gap: 12px">
    <div v-for="audit in audits" :key="audit.id" class="table-wrap" style="padding: 14px 16px">
      <div
        style="
          display: flex;
          align-items: baseline;
          gap: 14px;
          flex-wrap: wrap;
          margin-bottom: 10px;
        "
      >
        <strong>{{ audit.actionId }}</strong>
        <span class="mono" style="color: var(--ink-faint)">
          {{ audit.targetObjectType }} / {{ audit.targetKey }}
        </span>
        <span class="mono" style="color: var(--ink-muted)">
          执行 {{ audit.operator }}<template v-if="audit.approvedBy">
            · 批准 {{ audit.approvedBy }}</template>
        </span>
        <span class="mono" style="color: var(--ink-faint); margin-left: auto">
          {{ audit.executedAt }}
        </span>
      </div>

      <table v-if="fieldDiff(audit).length">
        <thead>
          <tr>
            <th style="width: 26%">字段</th>
            <th style="width: 37%">执行前</th>
            <th>执行后</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in fieldDiff(audit)" :key="row.name">
            <td class="mono" style="color: var(--ink-muted)">{{ row.name }}</td>
            <td class="mono" style="color: var(--ink-faint)">{{ row.before }}</td>
            <td class="mono">
              <StatusBadge
                v-if="row.name === 'result' && row.after !== '—'"
                :value="row.after"
              />
              <span v-else>{{ row.after }}</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>
