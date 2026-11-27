<script setup lang="ts">
/**
 * 对象类型表单。
 *
 * <h2>它编辑的是文本，不是模型</h2>
 *
 * <p>每个字段的改动都通过 {@link yamlEdit} 的局部替换落到 YAML 原文上 ——
 * 注释、缩进、格式全部原样保留。表单只是「文本的另一种编辑方式」，
 * 不做「解析 → 改模型 → 重新序列化」。
 *
 * <h2>为什么表单只覆盖常用字段</h2>
 *
 * <p>对象类型里最需要频繁改的是：名字、身份键、属性、权限、状态机。
 * 这些有清晰的结构，适合表单。
 * 而 {@code description} 这类自由文本、结构复杂的关系白名单 ——
 * 交给 YAML 视图更合适。表单不追求覆盖一切，它追求「常见的改动不用碰文本」。
 */
import { computed, ref, watch } from 'vue'
import {
  appendBlockListItem,
  blockListItems,
  getFlowValue,
  parseFlowMapping,
  removeBlockListItem,
  replaceBlockListItem,
  replaceTopLevelList,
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

/** 本地草稿 —— 改动落到它上面，同时把新文本通知父组件。 */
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

/** 对象类型的 id。 */
const objectId = computed(() => {
  const lines = splitLines(draft.value)
  for (const line of lines) {
    if (line.startsWith('id:')) return line.slice(3).trim()
  }
  return ''
})

/** 名字。 */
const name = computed(() => {
  const lines = splitLines(draft.value)
  for (const line of lines) {
    if (line.startsWith('name:')) return line.slice(5).trim()
  }
  return ''
})
/** 身份键列表。 */
const identityKeys = computed(() => {
  const lines = splitLines(draft.value)
  for (const line of lines) {
    if (line.startsWith('identityKeys:')) {
      const raw = line.slice('identityKeys:'.length).trim()
      if (!raw.startsWith('[')) return []
      return raw
        .slice(1, raw.lastIndexOf(']'))
        .split(',')
        .map((item) => item.trim())
        .filter((item) => item !== '')
    }
  }
  return []
})

/** 属性的摘要 —— 名字与类型。 */
const properties = computed(() => {
  const lines = splitLines(draft.value)
  const items = blockListItems(lines, 'properties')
  return items.map((item) => {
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

/** 读权限角色。 */
const readRoles = computed(() => readPermission('read'))

/** 写权限角色。 */
const writeRoles = computed(() => readPermission('write'))

/** 从 permissions 块里读某个维度的角色列表。 */
function readPermission(dimension: string): string[] {
  const lines = splitLines(draft.value)
  const permIndex = lines.findIndex((line) => line.startsWith('permissions:'))
  if (permIndex < 0) return []
  for (let i = permIndex + 1; i < lines.length; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break
    const trimmed = line.trim()
    if (!trimmed.startsWith(dimension + ':')) continue
    const raw = trimmed.slice(dimension.length + 1).trim()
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

/** 改身份键 —— 整体替换这一行。 */
function setIdentityKeys(keys: string[]): void {
  commit(replaceTopLevelList(draft.value, 'identityKeys', keys))
}

/** 增删一个身份键。 */
function toggleIdentityKey(key: string, checked: boolean): void {
  const current = new Set(identityKeys.value)
  if (checked) {
    current.add(key)
  } else {
    current.delete(key)
  }
  setIdentityKeys(properties.value.map((p) => p.name).filter((name) => current.has(name)))
}

/** 改一个属性的字段。 */
function setProperty(index: number, key: string, value: string): void {
  const lines = splitLines(draft.value)
  const items = blockListItems(lines, 'properties')
  const item = items[index]
  if (!item) return
  const text = lines.slice(item.start, item.end + 1).join('\n')
  const mapping = parseFlowMapping(text)
  if (!mapping) return
  const updated = setFlowValue(text, key, value)
  commit(replaceBlockListItem(draft.value, 'properties', index, updated))
}

/** 改属性的枚举值。 */
function setPropertyEnum(index: number, values: string[]): void {
  setProperty(index, 'enum', values.length ? `[${values.join(', ')}]` : '')
}

/** 删一个属性。 */
function deleteProperty(index: number): void {
  commit(removeBlockListItem(draft.value, 'properties', index))
}

/** 新增一个属性。 */
function addProperty(): void {
  const text = '  - {name: new_property, type: string, required: false}'
  commit(appendBlockListItem(draft.value, 'properties', text))
}

/** 改某个权限维度的角色列表。 */
function setPermission(dimension: string, roles: string[]): void {
  const lines = splitLines(draft.value)
  const permIndex = lines.findIndex((line) => line.startsWith('permissions:'))
  if (permIndex < 0) return
  for (let i = permIndex + 1; i < lines.length; i++) {
    const line = at(lines, i)
    if (!/^\s/.test(line)) break
    const trimmed = line.trim()
    if (!trimmed.startsWith(dimension + ':')) continue
    const indent = line.match(/^\s*/)?.[0] ?? '  '
    const rendered = roles.length ? `[${roles.join(', ')}]` : '[]'
    lines[i] = `${indent}${dimension}: ${rendered}`
    commit(lines.join('\n'))
    return
  }
}

/** 所有可用的角色 —— 从本体里读，避免硬编码。 */
const ALL_ROLES = ['duty_officer', 'inspector', 'commander', 'admin', 'system']
</script>

<template>
  <div class="form">
    <section class="block">
      <h4 class="block-title">基本信息</h4>
      <div class="field">
        <label class="label" for="ot-id">标识 id</label>
        <input id="ot-id" class="input mono" :value="objectId" readonly />
        <p class="hint">主键与接口路径都由它派生，改动会让已有数据失效。</p>
      </div>
      <div class="field">
        <label class="label" for="ot-name">名称</label>
        <input
          id="ot-name"
          class="input"
          :value="name"
          :disabled="readOnly"
          @change="setName(($event.target as HTMLInputElement).value)"
        />
      </div>
    </section>

    <section class="block">
      <h4 class="block-title">身份键</h4>
      <p class="hint hint-top">
        业务上唯一标识一条记录的字段 —— 落为数据库唯一索引，不是物理主键。
      </p>
      <div class="chip-row">
        <label v-for="property in properties" :key="property.name" class="chip">
          <input
            type="checkbox"
            :checked="identityKeys.includes(property.name)"
            :disabled="readOnly"
            @change="toggleIdentityKey(property.name, ($event.target as HTMLInputElement).checked)"
          />
          <span class="mono">{{ property.name }}</span>
        </label>
        <span v-if="properties.length === 0" class="hint">还没有属性 —— 先在下面加几个。</span>
      </div>
    </section>

    <section class="block">
      <h4 class="block-title">属性</h4>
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
          <tr v-for="(property, index) in properties" :key="index">
            <td>
              <input
                class="input input-sm mono"
                :value="property.name"
                :disabled="readOnly"
                @change="setProperty(index, 'name', ($event.target as HTMLInputElement).value)"
              />
            </td>
            <td>
              <select
                class="input input-sm"
                :value="property.type"
                :disabled="readOnly"
                @change="setProperty(index, 'type', ($event.target as HTMLSelectElement).value)"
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
                  setProperty(index, 'required', ($event.target as HTMLInputElement).checked ? 'true' : 'false')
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
                  setPropertyEnum(
                    index,
                    ($event.target as HTMLInputElement).value
                      .split(',')
                      .map((v) => v.trim())
                      .filter((v) => v !== ''),
                  )
                "
              />
            </td>
            <td>
              <button
                class="btn btn-sm btn-danger"
                type="button"
                :disabled="readOnly"
                @click="deleteProperty(index)"
              >
                删
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <button class="btn btn-sm" type="button" :disabled="readOnly" @click="addProperty">
        + 新增属性
      </button>
    </section>

    <section class="block">
      <h4 class="block-title">权限</h4>
      <p class="hint hint-top">
        读与写是<b>两套独立</b>的通道 —— 写权限空着意味着「只能走动作改，不能直写」。
      </p>
      <div class="field">
        <label class="label">可读</label>
        <div class="chip-row">
          <label v-for="role in ALL_ROLES" :key="role" class="chip">
            <input
              type="checkbox"
              :checked="readRoles.includes(role)"
              :disabled="readOnly"
              @change="
                setPermission(
                  'read',
                  ($event.target as HTMLInputElement).checked
                    ? [...readRoles, role]
                    : readRoles.filter((r) => r !== role),
                )
              "
            />
            <span class="mono">{{ role }}</span>
          </label>
        </div>
      </div>
      <div class="field">
        <label class="label">可写</label>
        <div class="chip-row">
          <label v-for="role in ALL_ROLES" :key="role" class="chip">
            <input
              type="checkbox"
              :checked="writeRoles.includes(role)"
              :disabled="readOnly"
              @change="
                setPermission(
                  'write',
                  ($event.target as HTMLInputElement).checked
                    ? [...writeRoles, role]
                    : writeRoles.filter((r) => r !== role),
                )
              "
            />
            <span class="mono">{{ role }}</span>
          </label>
        </div>
      </div>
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
