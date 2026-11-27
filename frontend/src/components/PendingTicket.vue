<script setup lang="ts">
/**
 * 待办工单。
 *
 * <p>一条待办在界面上是一个「等着人处理的工单」：左缘竖条表状态，
 * 中间是这条待办要做什么（动作 + 目标 + 登记参数），右边是执行按钮。
 *
 * <p>参数直接摊开显示 —— 值班员决定是否执行前，<b>必须能看清要执行什么</b>。
 * 藏进折叠面板等于让人盲点执行，那正是 R3 闸门要防的事。
 */
import { computed, ref } from 'vue'
import StatusBadge from './StatusBadge.vue'
import type { PendingAction } from '../api/types'

const props = defineProps<{
  action: PendingAction
  /** 执行中 —— 禁用按钮，防止双击。 */
  busy?: boolean
}>()

const emit = defineEmits<{
  (event: 'execute', action: PendingAction): void
}>()

/** 参数是否可编辑 —— 待执行动作缺参数时允许补齐。 */
const showEditor = ref(false)

/** 补录的参数。 */
const draft = ref<Record<string, string>>({})

/** 参数条目 —— 拍平成 key/value 便于遍历显示。 */
const paramEntries = computed(() => Object.entries(props.action.params))

/** 该待办是否可执行（只有 PENDING 可执行）。 */
const executable = computed(() => props.action.status === 'PENDING')

/** 打开编辑器时预填已有参数。 */
function openEditor(): void {
  draft.value = Object.fromEntries(
    paramEntries.value.map(([key, value]) => [key, String(value ?? '')]),
  )
  showEditor.value = true
}

/** 提交执行 —— 带上补录的参数。 */
function submit(): void {
  const params: Record<string, unknown> = { ...props.action.params }
  for (const [key, value] of Object.entries(draft.value)) {
    if (value !== '') {
      params[key] = value
    }
  }
  emit('execute', { ...props.action, params })
}
</script>

<template>
  <article class="ticket" :class="{ 'is-done': !executable }">
    <div class="ticket-rail" aria-hidden="true"></div>

    <div class="ticket-main">
      <div class="ticket-head">
        <span class="ticket-action">{{ action.actionId }}</span>
        <StatusBadge :value="action.status" />
        <span class="mono" style="color: var(--ink-faint)">{{ action.id }}</span>
      </div>

      <div class="ticket-meta">
        <span><b>来源</b>{{ action.sourceAction }}</span>
        <span><b>目标</b>{{ action.targetObjectType }} / {{ action.targetKey }}</span>
      </div>

      <div v-if="paramEntries.length" class="ticket-params">
        <span v-for="[key, value] in paramEntries" :key="key" :style="{ marginRight: '18px' }">
          {{ key }}=<b style="color: var(--ink)">{{ value }}</b>
        </span>
      </div>

      <div v-if="showEditor" style="margin-top: 10px">
        <div
          v-for="[key] in paramEntries"
          :key="`edit-${key}`"
          style="display: flex; align-items: center; gap: 10px; margin-bottom: 6px"
        >
          <label class="mono" style="color: var(--ink-faint); min-width: 120px">{{ key }}</label>
          <input
            v-model="draft[key]"
            class="mono"
            style="
              flex: 1;
              background: var(--night);
              border: 1px solid var(--edge);
              border-radius: var(--radius);
              color: var(--ink);
              padding: 5px 9px;
              font-size: 12px;
            "
          />
        </div>
      </div>
    </div>

    <div class="ticket-side">
      <button
        v-if="executable && !showEditor"
        class="btn btn-sm"
        type="button"
        :disabled="busy"
        @click="openEditor"
      >
        补录参数
      </button>
      <button
        v-if="executable"
        class="btn btn-primary btn-sm"
        type="button"
        :disabled="busy"
        @click="submit"
      >
        {{ busy ? '执行中…' : '执行' }}
      </button>
      <span v-if="!executable" class="mono" style="color: var(--ink-faint)">已处理</span>
    </div>
  </article>
</template>
