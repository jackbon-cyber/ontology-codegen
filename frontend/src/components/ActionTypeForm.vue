<script setup lang="ts">
/**
 * 动作类型表单。
 *
 * <h2>动作是本体里最重的部分</h2>
 *
 * <p>一个动作声明了：目标对象、风险等级、入参、校验规则、授权、
 * 副作用（改什么、创建什么、连什么）、以及<b>条件化分支</b>
 * （按某个字段的值走不同的后续：生成待办、请求审批、发事件）。
 *
 * <p>其中<b>分支</b>是最容易出错也最需要看清的部分 —— 它决定了一次业务操作
 * 会引发什么。因此分支用列表呈现，每个分支展开成「触发条件 + 后续动作」。
 *
 * <h2>编辑方式与对象类型一致</h2>
 *
 * <p>局部文本改写，注释原样保留。分支的「当/则」结构用文本块表示 ——
 * 因为 YAML 的嵌套结构在这里本来就比表单灵活，
 * 与其把表达能力砍掉一半，不如把原文摆出来让人直接改。
 */
import { computed, ref, watch } from 'vue'
import {
  findIndentedBlockEnd,
  getFlowValue,
  parseFlowMapping,
  replaceTopLevelScalar,
  setFlowValue,
  splitLines,
} from './yamlEdit'

/**
 * 取第 n 行；越界返回空串。
 *
 * <p>{@code noUncheckedIndexedAccess} 让 {@code lines[i]} 的类型是 {@code string | undefined}。
 * 这里集中收口，避免在每处都写非空断言（那会掩盖真正的越界）。
 */
function at(lines: string[], index: number): string {
  return lines[index] ?? ''
}

const props = defineProps<{
  /** 章节的 YAML 原文。 */
  content: string
  /** 只读时禁用全部编辑。 */
  readOnly: boolean
}>()

/**
 * 改动事件 —— <b>必须带上改后的文本</b>。
 *
 * <p>表单在自己的 {@code draft} 上编辑，但<b>保存的是父组件持有的那份文本</b>。
 * 如果事件不带文本，父组件就永远拿不到改动 —— 表单改了、保存的却是旧内容。
 */
const emit = defineEmits<{ (event: 'change', content: string): void }>()

const draft = ref(props.content)

watch(
  () => props.content,
  (next) => {
    draft.value = next
  },
)

/** 提交一次文本改动 —— 同时更新本地草稿与父组件的文本。 */
function commit(next: string): void {
  draft.value = next
  emit('change', next)
}

/** 读顶层标量。 */
function readScalar(key: string): string {
  const lines = splitLines(draft.value)
  for (const line of lines) {
    if (line.startsWith(key + ':')) return line.slice(key.length + 1).trim()
  }
  return ''
}

/** 动作 id。 */
const actionId = computed(() => readScalar('id'))

/** 动作名。 */
const name = computed(() => readScalar('name'))

/** 目标对象类型。 */
const target = computed(() => readScalar('target'))

/** 风险等级。 */
const riskLevel = computed(() => readScalar('riskLevel'))

/** 允许的角色 —— 从 authorization 块里读。 */
const allowRoles = computed(() => readAuthorizationList('allow'))

/** 入参 —— request.properties 列表。 */
const requestProperties = computed(() => {
  const lines = splitLines(draft.value)
  const requestIndex = lines.findIndex((line) => line.startsWith('request:'))
  if (requestIndex < 0) return []
  // request: 之下找 properties:（缩进的那一行）。
  let propertiesIndex = -1
  for (let i = requestIndex + 1; i < lines.length; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break // 出了 request 块。
    if (line.trim().startsWith('properties:')) {
      propertiesIndex = i
      break
    }
  }
  if (propertiesIndex < 0) return []

  const collected: { start: number; end: number }[] = []
  let currentStart = -1
  // 列表的边界 —— 最后一项到「缩进块结束」为止，不是到文件末尾。
  const listEnd = findIndentedBlockEnd(lines, propertiesIndex)
  for (let i = propertiesIndex + 1; i <= listEnd; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break
    if (/^\s*-\s/.test(line)) {
      if (currentStart >= 0) collected.push({ start: currentStart, end: i - 1 })
      currentStart = i
    }
  }
  if (currentStart >= 0) collected.push({ start: currentStart, end: listEnd })

  return collected.map((item) => {
    const text = lines.slice(item.start, item.end + 1).join('\n')
    const mapping = parseFlowMapping(text)
    if (mapping) {
      return {
        name: getFlowValue(text, 'name') ?? '',
        type: getFlowValue(text, 'type') ?? '',
        required: getFlowValue(text, 'required') ?? 'false',
        enumValues: getFlowValue(text, 'enum') ?? '',
      }
    }
    return { name: text.trim(), type: '', required: 'false', enumValues: '' }
  })
})

/** 分支 —— outcome.outcomes 列表。 */
const branches = computed(() => {
  const lines = splitLines(draft.value)
  const outcomeIndex = lines.findIndex((line) => line.startsWith('outcome:'))
  if (outcomeIndex < 0) return []
  const outcomesIndex = lines.findIndex(
    (line, index) => index > outcomeIndex && line.trim().startsWith('outcomes:'),
  )
  if (outcomesIndex < 0) return []
  // 从 outcomes: 之后开始找列表项。
  const collected: { start: number; end: number; when: string }[] = []
  let currentStart = -1
  // 列表的边界 —— 最后一项到「缩进块结束」为止，不是到文件末尾。
  const listEnd = findIndentedBlockEnd(lines, outcomesIndex)
  // <b>列表项的缩进层级</b> —— 只有与它同层的 {@code - } 才是分支。
  // 分支内部还有 {@code events:} 这类嵌套列表，它的 {@code - } 缩进更深 ——
  // 不按层级区分的话，嵌套列表项会被当成独立的分支。
  const itemIndent = at(lines, outcomesIndex + 1).match(/^\s*/)?.[0].length ?? 0
  for (let i = outcomesIndex + 1; i <= listEnd; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break
    const indent = line.match(/^\s*/)?.[0].length ?? 0
    if (indent !== itemIndent) continue // 更深的缩进 —— 属于某个分支的内部。
    if (/^-\s/.test(line.trim())) {
      if (currentStart >= 0) {
        collected.push({
          start: currentStart,
          end: i - 1,
          when: extractWhen(lines.slice(currentStart, i).join('\n')),
        })
      }
      currentStart = i
    }
  }
  if (currentStart >= 0) {
    collected.push({
      start: currentStart,
      end: listEnd,
      when: extractWhen(lines.slice(currentStart, listEnd + 1).join('\n')),
    })
  }
  return collected
})

/** 从一段文本里取出分支的触发条件。 */
function extractWhen(text: string): string {
  const lines = text.split('\n')
  for (const line of lines) {
    // 去掉列表标记 —— 分支项的��一行是 {@code - when: {...}}，
    // 不去掉前缀就永远匹配不上 {@code when:}，分支会显示成「未命名」。
    const trimmed = line.trim().replace(/^-\s+/, '')
    if (!trimmed.startsWith('when:')) continue
    const raw = trimmed.slice('when:'.length).trim()
    const mapping = parseFlowMapping(raw)
    if (mapping) {
      const equals = mapping.find((entry) => entry.key === 'equals')
      if (equals) return equals.value
      // 其余形态（{@code {exists: true}}、{@code {gt: 3}}）——
      // 整体展示条件本身，比只留一个字段名有用。
      return raw
    }
    return raw
  }
  return ''
}
/** 分支的原文 —— 让使用者看清「这个分支到底做了什么」。 */
function branchText(index: number): string {
  const lines = splitLines(draft.value)
  const branch = branches.value[index]
  if (!branch) return ''
  return lines.slice(branch.start, branch.end + 1).join('\n')
}
/** 从 authorization 块里读一个列表。 */
function readAuthorizationList(key: string): string[] {
  const lines = splitLines(draft.value)
  const authIndex = lines.findIndex((line) => line.startsWith('authorization:'))
  if (authIndex < 0) return []
  for (let i = authIndex + 1; i < lines.length; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break
    const trimmed = line.trim()
    if (!trimmed.startsWith(key + ':')) continue
    const raw = trimmed.slice(key.length + 1).trim()
    if (!raw.startsWith('[')) return []
    return raw
      .slice(1, raw.lastIndexOf(']'))
      .split(',')
      .map((item) => item.trim())
      .filter((item) => item !== '')
  }
  return []
}

/** 改名字。 */
function setName(value: string): void {
  commit(replaceTopLevelScalar(draft.value, 'name', value))
}

/** 改风险等级。 */
function setRiskLevel(value: string): void {
  commit(replaceTopLevelScalar(draft.value, 'riskLevel', value))
}

/** 改允许的角色。 */
function setAllow(roles: string[]): void {
  const lines = splitLines(draft.value)
  const authIndex = lines.findIndex((line) => line.startsWith('authorization:'))
  if (authIndex < 0) return
  for (let i = authIndex + 1; i < lines.length; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break
    const trimmed = line.trim()
    if (!trimmed.startsWith('allow:')) continue
    const indent = line.match(/^\s*/)?.[0] ?? '  '
    lines[i] = `${indent}allow: [${roles.join(', ')}]`
    commit(lines.join('\n'))
    return
  }
}

/**
 * 找到 request 块里 properties 列表的项范围。
 *
 * <p>入参列表是<b>嵌套</b>在 {@code request:} 之下的 —— 与对象类型的顶层
 * {@code properties:} 不是同一个。共用一个查找函数会让两处指向不同的列表，
 * 那是这类「看起来一样其实不同」的结构的典型陷阱。
 */
function requestPropertyItems(lines: string[]): { start: number; end: number }[] {
  const requestIndex = lines.findIndex((line) => line.startsWith('request:'))
  if (requestIndex < 0) return []
  let propertiesIndex = -1
  for (let i = requestIndex + 1; i < lines.length; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break
    if (line.trim().startsWith('properties:')) {
      propertiesIndex = i
      break
    }
  }
  if (propertiesIndex < 0) return []

  const collected: { start: number; end: number }[] = []
  let currentStart = -1
  // 列表的边界 —— 最后一项到「缩进块结束」为止，不是到文件末尾。
  const listEnd = findIndentedBlockEnd(lines, propertiesIndex)
  for (let i = propertiesIndex + 1; i <= listEnd; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break
    if (/^\s*-\s/.test(line)) {
      if (currentStart >= 0) collected.push({ start: currentStart, end: i - 1 })
      currentStart = i
    }
  }
  if (currentStart >= 0) collected.push({ start: currentStart, end: listEnd })
  return collected
}

/** 改一个入参的字段。 */
function setRequestProperty(index: number, key: string, value: string): void {
  const lines = splitLines(draft.value)
  const items = requestPropertyItems(lines)
  const item = items[index]
  if (!item) return
  const text = lines.slice(item.start, item.end + 1).join('\n')
  if (!parseFlowMapping(text)) return
  const updated = setFlowValue(text, key, value)
  const replacement = updated.split('\n')
  lines.splice(item.start, item.end - item.start + 1, ...replacement)
  commit(lines.join('\n'))
}

/** 删一个入参。 */
function deleteRequestProperty(index: number): void {
  const lines = splitLines(draft.value)
  const items = requestPropertyItems(lines)
  const item = items[index]
  if (!item) return
  lines.splice(item.start, item.end - item.start + 1)
  commit(lines.join('\n'))
}

/** 新增一个入参。 */
function addRequestProperty(): void {
  const lines = splitLines(draft.value)
  const items = requestPropertyItems(lines)
  const newItem = '    - {name: new_param, type: string, required: false}'
  if (items.length === 0) {
    // 没有入参列表 —— 在 request: 下面建一个。
    const requestIndex = lines.findIndex((line) => line.startsWith('request:'))
    if (requestIndex < 0) return
    lines.splice(requestIndex + 1, 0, '  properties:', newItem)
    commit(lines.join('\n'))
    return
  }
  const last = items[items.length - 1]
  if (!last) return
  lines.splice(last.end + 1, 0, newItem)
  commit(lines.join('\n'))
}

/** 全部角色。 */
const ALL_ROLES = ['duty_officer', 'inspector', 'commander', 'admin', 'system']
</script>

<template>
  <div class="form">
    <section class="block">
      <h4 class="block-title">基本信息</h4>
      <div class="field">
        <label class="label" for="at-id">标识 id</label>
        <input id="at-id" class="input mono" :value="actionId" readonly />
        <p class="hint">动作 id 同时是接口路径与幂等键的组成部分 —— 改动会让已有调用失效。</p>
      </div>
      <div class="field">
        <label class="label" for="at-name">名称</label>
        <input
          id="at-name"
          class="input"
          :value="name"
          :disabled="readOnly"
          @change="setName(($event.target as HTMLInputElement).value)"
        />
      </div>
      <div class="field">
        <label class="label">目标对象</label>
        <input class="input mono" :value="target" readonly />
      </div>
    </section>

    <section class="block">
      <h4 class="block-title">风险等级</h4>
      <p class="hint hint-top">
        <b>R3 是硬闸门</b> —— 服务端强制拒绝自动执行，必须走提案-审批通道。
      </p>
      <div class="risk-row">
        <label v-for="level in ['R1', 'R2', 'R3']" :key="level" class="risk-chip" :class="`is-${level}`">
          <input
            type="radio"
            name="risk-level"
            :value="level"
            :checked="riskLevel === level"
            :disabled="readOnly"
            @change="setRiskLevel(level)"
          />
          <span class="mono">{{ level }}</span>
          <span class="risk-desc">
            {{ level === 'R1' ? '可逆，低风险' : level === 'R2' ? '有业务影响' : '不可逆，必须审批' }}
          </span>
        </label>
      </div>
    </section>

    <section class="block">
      <h4 class="block-title">授权</h4>
      <p class="hint hint-top">允许执行这个动作的角色。空列表意味着谁都执行不了。</p>
      <div class="chip-row">
        <label v-for="role in ALL_ROLES" :key="role" class="chip">
          <input
            type="checkbox"
            :checked="allowRoles.includes(role)"
            :disabled="readOnly"
            @change="
              setAllow(
                ($event.target as HTMLInputElement).checked
                  ? [...allowRoles, role]
                  : allowRoles.filter((r) => r !== role),
              )
            "
          />
          <span class="mono">{{ role }}</span>
        </label>
      </div>
    </section>

    <section class="block">
      <h4 class="block-title">入参</h4>
      <table class="prop-table">
        <thead>
          <tr>
            <th>名字</th>
            <th>类型</th>
            <th>必填</th>
            <th>枚举</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(property, index) in requestProperties" :key="index">
            <td>
              <input
                class="input input-sm mono"
                :value="property.name"
                :disabled="readOnly"
                @change="setRequestProperty(index, 'name', ($event.target as HTMLInputElement).value)"
              />
            </td>
            <td>
              <select
                class="input input-sm"
                :value="property.type"
                :disabled="readOnly"
                @change="setRequestProperty(index, 'type', ($event.target as HTMLSelectElement).value)"
              >
                <option value="">—</option>
                <option v-for="type in ['string', 'integer', 'boolean', 'datetime', 'decimal']" :key="type" :value="type">
                  {{ type }}
                </option>
              </select>
            </td>
            <td>
              <input
                type="checkbox"
                :checked="property.required === 'true'"
                :disabled="readOnly"
                @change="
                  setRequestProperty(
                    index,
                    'required',
                    ($event.target as HTMLInputElement).checked ? 'true' : 'false',
                  )
                "
              />
            </td>
            <td>
              <input
                class="input input-sm mono"
                :value="property.enumValues"
                placeholder="A, B, C"
                :disabled="readOnly"
                @change="
                  setRequestProperty(
                    index,
                    'enum',
                    ($event.target as HTMLInputElement).value
                      .split(',')
                      .map((v) => v.trim())
                      .filter((v) => v !== '')
                      .join(', '),
                  )
                "
              />
            </td>
            <td>
              <button
                class="btn btn-sm btn-danger"
                type="button"
                :disabled="readOnly"
                @click="deleteRequestProperty(index)"
              >
                删
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <button class="btn btn-sm" type="button" :disabled="readOnly" @click="addRequestProperty">
        + 新增入参
      </button>
    </section>

    <section class="block">
      <h4 class="block-title">条件化分支</h4>
      <p class="hint hint-top">
        按字段取值走不同的后续 —— 每个分支可以生成待办、请求审批、发事件。
        <br />
        分支的结构比较复杂，展开看原文；改完切到「YAML」视图可以直接编辑。
      </p>
      <div v-if="branches.length === 0" class="state">
        <div class="state-title">没有分支</div>
        <div>这个动作执行后走单一路径 —— 没有按字段值分岔的逻辑。</div>
      </div>
      <details v-for="(branch, index) in branches" :key="index" class="branch">
        <summary>
          <span class="branch-when mono">{{ branch.when || '（未命名分支）' }}</span>
        </summary>
        <pre class="branch-body mono">{{ branchText(index) }}</pre>
      </details>
    </section>
  </div>
</template>

<style scoped>
.form {
  padding: 16px 18px 40px;
  max-width: 900px;
}

.block {
  margin-bottom: 26px;
  padding-bottom: 20px;
  border-bottom: 1px solid var(--edge-soft);
}

.block:last-child {
  border-bottom: none;
}

.block-title {
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--ink-muted);
  margin: 0 0 10px;
}

.field {
  margin-bottom: 12px;
}

.label {
  display: block;
  font-size: 11px;
  color: var(--ink-faint);
  margin-bottom: 4px;
}

.input {
  width: 100%;
  max-width: 340px;
  background: var(--panel);
  color: var(--ink);
  border: 1px solid var(--edge);
  border-radius: var(--radius);
  padding: 6px 9px;
  font-family: inherit;
  font-size: 12.5px;
}

.input:disabled {
  opacity: 0.55;
}

.input-sm {
  padding: 4px 7px;
  font-size: 11.5px;
}

.hint {
  font-size: 11px;
  color: var(--ink-faint);
  margin: 4px 0 0;
  line-height: 1.5;
}

.hint-top {
  margin: -4px 0 10px;
}

/* ---- 风险等级 ---- */
.risk-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.risk-chip {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  border: 1px solid var(--edge);
  border-radius: var(--radius);
  padding: 6px 11px;
  font-size: 11.5px;
  color: var(--ink-muted);
  cursor: pointer;
}

.risk-chip:has(input:checked) {
  background: var(--panel-raised);
  color: var(--ink);
}

.risk-chip.is-R3:has(input:checked) {
  border-color: var(--alert-dim);
  color: var(--alert);
}

.risk-chip.is-R2:has(input:checked) {
  border-color: var(--signal-dim);
  color: var(--signal);
}

.risk-desc {
  color: var(--ink-faint);
  font-size: 10.5px;
}

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  border: 1px solid var(--edge);
  border-radius: var(--radius);
  padding: 3px 8px;
  font-size: 11.5px;
  color: var(--ink-muted);
  cursor: pointer;
}

.chip:has(input:checked) {
  border-color: var(--beacon-dim);
  color: var(--ink);
  background: rgba(79, 209, 197, 0.07);
}

.prop-table {
  width: 100%;
  border-collapse: collapse;
  margin-bottom: 10px;
}

.prop-table th {
  text-align: left;
  font-size: 10.5px;
  color: var(--ink-faint);
  font-weight: 500;
  padding: 6px 8px;
  border-bottom: 1px solid var(--edge);
}

.prop-table td {
  padding: 5px 8px;
  border-bottom: 1px solid var(--edge-soft);
  vertical-align: middle;
}

.prop-table td:nth-child(2) {
  width: 110px;
}

.prop-table td:nth-child(3) {
  width: 52px;
  text-align: center;
}

.prop-table td:nth-child(4) {
  width: 190px;
}

.prop-table td:nth-child(5) {
  width: 52px;
}

/* ---- 分支 ---- */
.branch {
  border: 1px solid var(--edge-soft);
  border-radius: var(--radius);
  margin-bottom: 8px;
  background: var(--panel);
}

.branch summary {
  cursor: pointer;
  padding: 8px 12px;
  font-size: 12px;
}

.branch-when {
  color: var(--signal);
}

.branch-body {
  margin: 0;
  padding: 10px 14px;
  background: var(--night);
  border-top: 1px solid var(--edge-soft);
  font-size: 11.5px;
  line-height: 1.65;
  color: var(--ink-muted);
  overflow-x: auto;
  white-space: pre;
}

.btn-danger {
  border-color: var(--alert-dim);
  color: var(--alert);
  background: none;
}

.btn-danger:hover:not(:disabled) {
  border-color: var(--alert);
  background: rgba(224, 86, 74, 0.1);
}
</style>
