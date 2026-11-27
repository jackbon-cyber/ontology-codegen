<script setup lang="ts" generic="T extends object">
/**
 * 业务对象列表页 —— 船、布控指令、查验任务、处置任务共用。
 *
 * <p>列的取舍：只显示值班员真正要看的字段。
 * 租户、来源系统、对象版本这类治理字段不在业务列表里 ——
 * 它们在审计留痕页有完整的展示位。
 *
 * <p>用泛型而非 `Record<string, unknown>`：各对象的 DTO 是精确类型，
 * 泛型能保住这个精度，同时让列定义只声明要显示哪几个字段。
 */
import { ref, onMounted } from 'vue'
import StatusBadge from './StatusBadge.vue'

const props = defineProps<{
  /** 数据源 —— 由父级按当前页签选择。 */
  load: () => Promise<{ content: T[] }>
  /** 本页的列定义。 */
  columns: { key: keyof T & string; label: string }[]
  /** 空态文案。 */
  emptyHint: string
}>()

const rows = ref<T[]>([])
const loading = ref(true)
const error = ref('')

onMounted(async () => {
  try {
    const result = await props.load()
    rows.value = result.content
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
})

/** 取单元格的值。 */
function cell(row: object, key: string): string {
  const value = (row as Record<string, unknown>)[key]
  if (value === null || value === undefined) return '—'
  if (Array.isArray(value)) return value.length ? value.join(', ') : '—'
  if (typeof value === 'boolean') return value ? '是' : '否'
  return String(value)
}

/** 该列的值是否该渲染成状态徽标。 */
function isStatusColumn(key: string): boolean {
  return key === 'status' || key === 'verificationResult'
}
</script>

<template>
  <div v-if="loading">
    <div class="scan" aria-hidden="true"></div>
    <div class="state">正在读取…</div>
  </div>

  <div v-else-if="error" class="state is-error">
    <div class="state-title">读取失败</div>
    <div>{{ error }}</div>
  </div>

  <div v-else-if="rows.length === 0" class="state">
    <div class="state-title">暂无记录</div>
    <div>{{ emptyHint }}</div>
  </div>

  <div v-else class="table-wrap">
    <table>
      <thead>
        <tr>
          <th v-for="column in columns" :key="column.key">{{ column.label }}</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="(row, index) in rows" :key="index">
          <td v-for="column in columns" :key="column.key">
            <StatusBadge
              v-if="isStatusColumn(column.key) && (row as Record<string, unknown>)[column.key]"
              :value="String((row as Record<string, unknown>)[column.key])"
            />
            <span v-else class="mono">{{ cell(row, column.key) }}</span>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>
