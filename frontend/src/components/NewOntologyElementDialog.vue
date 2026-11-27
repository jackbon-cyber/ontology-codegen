<script setup lang="ts">
/**
 * 新建本体要素的对话框。
 *
 * <h2>它解决的死锁</h2>
 *
 * <p>新增一个本体要素要同时改三处：新文件、{@code ontology.yaml} 的声明、
 * {@code roles.yaml} 的执行权。而校验规则要求三处<b>同时成立</b> ——
 * 逐个保存会陷入鸡生蛋死锁（每一处单独存都因「另外两处还没改」而失败）。
 *
 * <p>所以这个对话框<b>只做一件事</b>：把三处改动一次性凑齐，
 * 交给后端整体校验、整体落盘。
 *
 * <h2>为什么不给「目标对象」自由输入</h2>
 *
 * <p>目标对象必须引用一个已存在的对象类型。自由输入会让使用者写出一个
 * 不存在的目标，然后在校验里撞墙。这里给出<b>已有对象类型的下拉</b> ——
 * 让不可能的引用在输入阶段就不可表达。
 */
import { computed, ref, watch } from 'vue'
import type { OntologyFileChange, OntologyObjectTypeCatalog } from '../api/types'
import {
  addRolePermission,
  buildActionTypeYaml,
  buildObjectTypeYaml,
  declareInDescriptor,
  defaultUpdateValue,
  idToFileName,
  writablePropertyNames,
} from './ontologyEdit'

const props = defineProps<{
  /** 已有对象类型的元数据 —— 目标对象与属性都只能从里面选。 */
  objectTypes: Record<string, OntologyObjectTypeCatalog>
  /** {@code ontology.yaml} 原文。 */
  descriptorText: string
  /** {@code roles.yaml} 原文。 */
  rolesText: string
  /** 提交中。 */
  submitting: boolean
  /** 提交失败时的错误信息。 */
  error: string
}>()

/**
 * 提交事件 —— 带完整的改动清单。
 *
 * <p>父组件负责调用接口并展示结果；本组件只负责<b>凑齐改动</b>。
 */
const emit = defineEmits<{
  (event: 'submit', changes: OntologyFileChange[]): void
  (event: 'cancel'): void
}>()

/** 要素类型 —— 目前支持动作类型与对象类型。 */
const kind = ref<'action' | 'object'>('action')

/** 动作表单字段。 */
const actionId = ref('')
const actionName = ref('')
const actionTarget = ref('')
const actionTargetKey = ref('order_code')
const actionRisk = ref<'R1' | 'R2' | 'R3'>('R1')
const actionRole = ref('duty_officer')
const actionSummary = ref('')

/**
 * 要写入的属性 —— 属性名 + 常量值。
 *
 * <p><b>为什么必须是「选」而不是「填」</b>：{@code effects.set} 的键
 * 必须是目标对象真实存在的属性，后端逐键核对。自由输入会让使用者
 * 写出一个不存在的属性，然后在校验里撞墙 —— 而批量提交是<b>原子</b>的，
 * 一次错就是全错。所以这里给出<b>真实属性的下拉</b>。
 */
const actionUpdates = ref<Array<{ property: string; value: string }>>([])

/** 对象表单字段。 */
const objectId = ref('')
const objectName = ref('')
const objectDomain = ref('港口边检')
const objectIdentityKey = ref('')
const objectReadRoles = ref<string[]>(['duty_officer', 'inspector', 'commander', 'admin'])
const objectWriteRoles = ref<string[]>(['admin'])
const objectDescription = ref('')

/** 可选角色 —— 与本体里 roles.yaml 的 IAM 四角色对齐。 */
const roleOptions = ['duty_officer', 'inspector', 'commander', 'admin']

/** 可选的目标对象类型 —— 只能选本体里已声明的。 */
const targetObjectTypes = computed(() => Object.values(props.objectTypes))

/** 当前目标对象的元数据 —— 可能为空（元数据未加载时）。 */
const selectedTarget = computed(() => props.objectTypes[actionTarget.value])

/** 当前目标对象可被动作写入的属性名。 */
const writableProperties = computed(() => writablePropertyNames(selectedTarget.value?.properties ?? []))

/** 当前目标对象的身份键 —— 动作的 {@code targetKey} 只能取这些值。 */
const identityKeys = computed(() => selectedTarget.value?.identityKeys ?? [])

/**
 * 目标对象一换，属性写入清单就要重算。
 *
 * <p>旧清单里的属性名可能在新目标上不存在 —— 留着就会生成一份校验不过的 YAML。
 */
watch(
  () => actionTarget.value,
  () => {
    const firstIdentityKey = identityKeys.value[0] ?? ''
    if (!identityKeys.value.includes(actionTargetKey.value)) {
      actionTargetKey.value = firstIdentityKey
    }
    actionUpdates.value = writableProperties.value.slice(0, 1).map((property) => {
      const meta = selectedTarget.value?.properties.find((item) => item.name === property)
      return { property, value: meta ? defaultUpdateValue(meta) : '' }
    })
  },
)

/** 动作名不能为空、id 不能为空 —— 这是最基本的完整性要求。 */
const canSubmit = computed(() => {
  if (kind.value === 'action') {
    return (
      actionId.value.trim() !== '' &&
      actionName.value.trim() !== '' &&
      actionTarget.value !== '' &&
      actionTargetKey.value.trim() !== '' &&
      // 每条属性写入都得有值 —— 空值会生成 {const: } 这种坏 YAML。
      actionUpdates.value.every((update) => update.property !== '' && update.value.trim() !== '')
    )
  }
  return (
    objectId.value.trim() !== '' &&
    objectName.value.trim() !== '' &&
    objectIdentityKey.value.trim() !== ''
  )
})

/** 动作 id 必须是驼峰 —— 与本体里既有 id 风格一致。 */
const actionIdValid = computed(() => /^[a-z][a-zA-Z0-9]*$/.test(actionId.value.trim()))

/** 对象 id 必须是下划线风格。 */
const objectIdValid = computed(() => /^otp_[a-z][a-z0-9_]*$/.test(objectId.value.trim()))

/** 提交前的最后一道自查 —— 把「哪里填错了」说清楚，而不是让后端报错。 */
const localError = computed(() => {
  if (kind.value === 'action' && !actionIdValid.value) {
    return '动作 id 需为驼峰格式（如 suspendVessel），且以小写字母开头。'
  }
  if (kind.value === 'object' && !objectIdValid.value) {
    return '对象类型 id 需为 otp_ 前缀的下划线格式（如 otp_vessel）。'
  }
  return ''
})

/** 构造要提交的改动清单 —— 三处改动一次凑齐。 */
function buildChanges(): OntologyFileChange[] {
  if (kind.value === 'action') {
    const id = actionId.value.trim()
    const fileName = `${idToFileName(id)}.yaml`
    const yaml = buildActionTypeYaml({
      id,
      name: actionName.value.trim(),
      target: actionTarget.value,
      targetKey: actionTargetKey.value.trim(),
      riskLevel: actionRisk.value,
      allowRole: actionRole.value,
      summary: actionSummary.value.trim() || '待补充说明。',
      updates: actionUpdates.value.map((update) => ({
        property: update.property,
        value: update.value.trim(),
      })),
    })
    const declared = declareInDescriptor(props.descriptorText, 'actionTypes', fileName)
    const roles = addRolePermission(props.rolesText, actionRole.value, `execute:${id}`)
    // R3 动作的审批通道必须可达 —— 校验器要求至少一个角色持有 approve:<动作id>，
    // 否则这个动作永远卡在提案阶段。补在同一个角色上：审批人与执行人同角色，
    // 但审计里仍然分列两字段（执行者 / 批准者），互不覆盖。
    const rolesWithApproval =
      actionRisk.value === 'R3'
        ? addRolePermission(roles, actionRole.value, `approve:${id}`)
        : roles
    return [
      { path: `action-types/${fileName}`, operation: 'CREATE', content: yaml },
      { path: 'ontology.yaml', operation: 'UPDATE', content: declared },
      { path: 'roles.yaml', operation: 'UPDATE', content: rolesWithApproval },
    ]
  }

  const id = objectId.value.trim()
  const fileName = `${idToFileName(id.replace(/^otp_/, ''))}.yaml`
  const yaml = buildObjectTypeYaml({
    id,
    name: objectName.value.trim(),
    domain: objectDomain.value.trim(),
    identityKey: objectIdentityKey.value.trim(),
    readRoles: objectReadRoles.value,
    writeRoles: objectWriteRoles.value,
    description: objectDescription.value.trim() || '待补充说明。',
  })
  const declared = declareInDescriptor(props.descriptorText, 'objectTypes', fileName)
  return [
    { path: `object-types/${fileName}`, operation: 'CREATE', content: yaml },
    { path: 'ontology.yaml', operation: 'UPDATE', content: declared },
  ]
}

/** 提交。 */
function submit(): void {
  if (!canSubmit.value || localError.value !== '') return
  emit('submit', buildChanges())
}

/** 把已选的文本框内容写进某个变量 —— 模板里少写一堆 v-model 转发。 */
function setText(field: 'actionId' | 'actionName' | 'actionTarget' | 'actionTargetKey' | 'actionSummary', event: Event): void {
  const value = (event.target as HTMLInputElement | HTMLTextAreaElement).value
  if (field === 'actionId') actionId.value = value
  else if (field === 'actionName') actionName.value = value
  else if (field === 'actionTarget') actionTarget.value = value
  else if (field === 'actionTargetKey') actionTargetKey.value = value
  else actionSummary.value = value
}
</script>

<template>
  <div class="overlay" role="dialog" aria-modal="true" aria-label="新建本体要素" @click.self="emit('cancel')">
    <div class="dialog">
      <header class="dialog-head">
        <h3>新建本体要素</h3>
        <button class="icon-btn" type="button" aria-label="关闭" @click="emit('cancel')">×</button>
      </header>

      <div class="dialog-body">
        <!-- 要素类型 -->
        <div class="field">
          <label>要素类型</label>
          <div class="kind-switch" role="group" aria-label="要素类型">
            <button
              type="button"
              :class="{ 'is-active': kind === 'action' }"
              @click="kind = 'action'"
            >
              动作类型
            </button>
            <button
              type="button"
              :class="{ 'is-active': kind === 'object' }"
              @click="kind = 'object'"
            >
              对象类型
            </button>
          </div>
        </div>

        <!-- 动作类型表单 -->
        <template v-if="kind === 'action'">
          <div class="field-row">
            <div class="field">
              <label>动作 id</label>
              <input
                class="mono"
                type="text"
                placeholder="suspendVessel"
                :value="actionId"
                @input="setText('actionId', $event)"
              />
            </div>
            <div class="field">
              <label>动作名</label>
              <input
                type="text"
                placeholder="暂停船舶查验"
                :value="actionName"
                @input="setText('actionName', $event)"
              />
            </div>
          </div>

          <div class="field-row">
            <div class="field">
              <label>目标对象类型</label>
              <select :value="actionTarget" @change="actionTarget = ($event.target as HTMLSelectElement).value">
                <option value="">请选择…</option>
                <option v-for="type in targetObjectTypes" :key="type.id" :value="type.id">
                  {{ type.id }}<template v-if="type.name"> · {{ type.name }}</template>
                </option>
              </select>
            </div>
            <div class="field">
              <label>目标主键</label>
              <select
                class="mono"
                :value="actionTargetKey"
                :disabled="identityKeys.length === 0"
                @change="actionTargetKey = ($event.target as HTMLSelectElement).value"
              >
                <option v-if="identityKeys.length === 0" value="">（先选目标对象）</option>
                <option v-for="key in identityKeys" :key="key" :value="key">{{ key }}</option>
              </select>
            </div>
          </div>

          <!-- 属性写入 —— 只列目标对象真实存在、且适合被动作改的属性 -->
          <div class="field">
            <label>写入的属性（副作用）</label>
            <div v-if="writableProperties.length === 0" class="hint">
              该对象没有可由动作改写的领域字段（身份键与共享属性由框架维护）——
              动作将不产生字段写入，只发布事件。
            </div>
            <div v-for="(update, index) in actionUpdates" :key="index" class="field-row update-row">
              <select
                class="mono"
                :value="update.property"
                @change="
                  (e: Event) => {
                    const name = (e.target as HTMLSelectElement).value
                    const meta = selectedTarget?.properties.find((item) => item.name === name)
                    actionUpdates[index] = {
                      property: name,
                      value: meta ? defaultUpdateValue(meta) : '',
                    }
                  }
                "
              >
                <option v-for="name in writableProperties" :key="name" :value="name">{{ name }}</option>
              </select>
              <input
                class="mono"
                type="text"
                placeholder="写入值"
                :value="update.value"
                @input="
                  (e: Event) => {
                    actionUpdates[index] = {
                      property: update.property,
                      value: (e.target as HTMLInputElement).value,
                    }
                  }
                "
              />
              <button
                class="icon-btn"
                type="button"
                aria-label="删除该属性写入"
                @click="actionUpdates.splice(index, 1)"
              >
                ×
              </button>
            </div>
            <button
              v-if="writableProperties.length > 0"
              class="btn btn-sm"
              type="button"
              @click="
                () => {
                  const name = writableProperties.find(
                    (item) => !actionUpdates.some((update) => update.property === item),
                  )
                  if (!name) return
                  const meta = selectedTarget?.properties.find((item) => item.name === name)
                  actionUpdates.push({
                    property: name,
                    value: meta ? defaultUpdateValue(meta) : '',
                  })
                }
              "
            >
              + 新增属性写入
            </button>
          </div>

          <div class="field-row">
            <div class="field">
              <label>风险等级</label>
              <select :value="actionRisk" @change="actionRisk = ($event.target as HTMLSelectElement).value as 'R1' | 'R2' | 'R3'">
                <option value="R1">R1 · 低（可逆）</option>
                <option value="R2">R2 · 中</option>
                <option value="R3">R3 · 高（需审批）</option>
              </select>
            </div>
            <div class="field">
              <label>允许执行的角色</label>
              <select :value="actionRole" @change="actionRole = ($event.target as HTMLSelectElement).value">
                <option v-for="role in roleOptions" :key="role" :value="role">{{ role }}</option>
              </select>
            </div>
          </div>

          <div class="field">
            <label>说明</label>
            <textarea
              rows="2"
              placeholder="这个动作做什么、什么时候用。"
              :value="actionSummary"
              @input="setText('actionSummary', $event)"
            ></textarea>
          </div>
        </template>

        <!-- 对象类型表单 -->
        <template v-else>
          <div class="field-row">
            <div class="field">
              <label>对象 id</label>
              <input
                class="mono"
                type="text"
                placeholder="otp_vessel"
                :value="objectId"
                @input="objectId = ($event.target as HTMLInputElement).value"
              />
            </div>
            <div class="field">
              <label>对象名</label>
              <input
                type="text"
                placeholder="船舶"
                :value="objectName"
                @input="objectName = ($event.target as HTMLInputElement).value"
              />
            </div>
          </div>

          <div class="field-row">
            <div class="field">
              <label>领域</label>
              <input
                type="text"
                :value="objectDomain"
                @input="objectDomain = ($event.target as HTMLInputElement).value"
              />
            </div>
            <div class="field">
              <label>主键字段</label>
              <input
                class="mono"
                type="text"
                placeholder="vessel_id"
                :value="objectIdentityKey"
                @input="objectIdentityKey = ($event.target as HTMLInputElement).value"
              />
            </div>
          </div>

          <div class="field-row">
            <div class="field">
              <label>可读角色</label>
              <div class="checks">
                <label v-for="role in roleOptions" :key="role" class="check">
                  <input
                    type="checkbox"
                    :value="role"
                    :checked="objectReadRoles.includes(role)"
                    @change="
                      (e: Event) => {
                        const checked = (e.target as HTMLInputElement).checked
                        objectReadRoles = checked
                          ? [...objectReadRoles, role]
                          : objectReadRoles.filter((r) => r !== role)
                      }
                    "
                  />
                  <span class="mono">{{ role }}</span>
                </label>
              </div>
            </div>
            <div class="field">
              <label>可直写角色</label>
              <div class="checks">
                <label v-for="role in roleOptions" :key="role" class="check">
                  <input
                    type="checkbox"
                    :value="role"
                    :checked="objectWriteRoles.includes(role)"
                    @change="
                      (e: Event) => {
                        const checked = (e.target as HTMLInputElement).checked
                        objectWriteRoles = checked
                          ? [...objectWriteRoles, role]
                          : objectWriteRoles.filter((r) => r !== role)
                      }
                    "
                  />
                  <span class="mono">{{ role }}</span>
                </label>
              </div>
            </div>
          </div>

          <div class="field">
            <label>说明</label>
            <textarea
              rows="2"
              placeholder="这个对象是什么、承载什么信息。"
              :value="objectDescription"
              @input="objectDescription = ($event.target as HTMLTextAreaElement).value"
            ></textarea>
          </div>
        </template>

        <!-- 说明：为什么是三处一起改 -->
        <p class="note">
          提交时会<b>一次性</b>写入三处：新建要素文件、在 <code>ontology.yaml</code> 里声明、
          在 <code>roles.yaml</code> 里给对应角色加执行权。
          三处缺一不可 —— 所以必须一起提交，后端会整体校验后再落盘。
        </p>

        <p v-if="localError || error" class="error">{{ localError || error }}</p>
      </div>

      <footer class="dialog-foot">
        <button class="btn" type="button" @click="emit('cancel')">取消</button>
        <button
          class="btn btn-primary"
          type="button"
          :disabled="!canSubmit || localError !== '' || submitting"
          @click="submit"
        >
          {{ submitting ? '提交中…' : '创建并落盘' }}
        </button>
      </footer>
    </div>
  </div>
</template>

<style scoped>
.overlay {
  position: fixed;
  inset: 0;
  background: rgba(8, 10, 14, 0.72);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 60;
  padding: 24px;
}

.dialog {
  background: var(--panel);
  border: 1px solid var(--edge);
  border-radius: var(--radius);
  width: min(760px, 100%);
  max-height: 88vh;
  display: flex;
  flex-direction: column;
}

.dialog-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  border-bottom: 1px solid var(--edge-soft);
}

.dialog-head h3 {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
}

.icon-btn {
  background: none;
  border: none;
  color: var(--ink-faint);
  font-size: 20px;
  line-height: 1;
  cursor: pointer;
  padding: 0 4px;
}

.dialog-body {
  padding: 14px 16px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  flex: 1;
  min-width: 0;
}

.field-row {
  display: flex;
  gap: 12px;
}

.field label {
  font-size: 11px;
  color: var(--ink-faint);
}

/* 属性写入行 —— 属性名下拉 + 值输入 + 删除按钮 */
.update-row {
  align-items: center;
  margin-top: 6px;
}

.update-row select {
  flex: 1 1 45%;
}

.update-row input {
  flex: 1 1 40%;
}

/* 提示 —— 说明「为什么这里没有选项」，而不是留一片空白 */
.hint {
  font-size: 11.5px;
  color: var(--ink-muted);
  line-height: 1.6;
  padding: 6px 0;
}

.field input,
.field select,
.field textarea {
  background: var(--night);
  border: 1px solid var(--edge);
  border-radius: var(--radius);
  color: var(--ink);
  padding: 6px 9px;
  font-size: 12.5px;
  font-family: inherit;
  outline: none;
}

.field input:focus,
.field select:focus,
.field textarea:focus {
  border-color: var(--signal);
}

.kind-switch {
  display: flex;
  border: 1px solid var(--edge);
  border-radius: var(--radius);
  overflow: hidden;
  width: fit-content;
}

.kind-switch button {
  font-family: inherit;
  font-size: 12px;
  padding: 5px 16px;
  border: none;
  background: var(--panel-raised);
  color: var(--ink-faint);
  cursor: pointer;
}

.kind-switch button.is-active {
  background: var(--edge-soft);
  color: var(--ink);
}

.checks {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 14px;
  padding: 4px 0;
}

.check {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
  color: var(--ink-muted);
  cursor: pointer;
}

.note {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--ink-muted);
  background: color-mix(in srgb, var(--panel) 60%, var(--edge-soft));
  border: 1px solid var(--edge-soft);
  border-radius: var(--radius);
  padding: 8px 10px;
}

.note code {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--beacon);
}

.error {
  margin: 0;
  font-size: 12px;
  color: var(--alert);
}

.dialog-foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding: 11px 16px;
  border-top: 1px solid var(--edge-soft);
}
</style>
