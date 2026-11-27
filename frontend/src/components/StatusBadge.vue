<script setup lang="ts">
/**
 * 状态徽标。
 *
 * <p>用「左侧竖条 + 文字」而非圆角药丸 —— 药丸是通用 SaaS 的默认做法，
 * 与港口值班室的金属质感不合。竖条的颜色承担状态语义。
 */
import { computed } from 'vue'

const props = defineProps<{
  /** 状态值，如 PENDING / DONE / HIT。 */
  value: string
}>()

/** 状态 → 语义色。未知状态落到 muted，不猜。 */
const tone = computed(() => {
  switch (props.value) {
    case 'PENDING':
    case 'IN_PROGRESS':
    case 'REVIEW_PENDING':
    case 'PENDING_APPROVAL':
      return 'is-signal'
    case 'DONE':
    case 'APPROVED':
    case 'RELEASED':
    case 'HIT':
      return 'is-beacon'
    case 'SUSPENDED':
    case 'REJECTED':
    case 'OVERDUE':
      return 'is-alert'
    default:
      return 'is-muted'
  }
})
</script>

<template>
  <span class="status" :class="tone">{{ value }}</span>
</template>
