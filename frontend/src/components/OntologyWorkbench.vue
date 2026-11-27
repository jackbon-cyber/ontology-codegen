<script setup lang="ts">
/**
 * 本体建模工作台。
 *
 * <h2>它是什么</h2>
 *
 * <p>本体是「业务语义的唯一真源」—— 它定义了这个应用里有哪些实体、
 * 有哪些动作、谁能做什么、哪些动作不可逆。
 * 此前它只能用文本编辑器改，改完要跑构建才知道对不对。
 *
 * <p>本界面把本体<b>暴露出来</b>：左边是要素树，中间是编辑器，右边是校验结果。
 *
 * <h2>设计上的三个取舍</h2>
 *
 * <ol>
 *   <li><b>表单与原文同源。</b>结构化表单与 YAML 文本编辑改的是<b>同一份文本</b>。
 *       表单不重新序列化整个文件 —— 只做局部改写，因此文件里的注释与格式原样保留。
 *       重新序列化会毁掉注释，而那些注释里是有领域知识的。
 *   <li><b>保存前必过校验。</b>后端在临时副本上跑完整校验，通过才落盘。
 *       所以这里可以放心地让使用者随便改 —— 改坏了不会污染本体。
 *   <li><b>生成不自动生效。</b>界面能生成代码，但 Java 代码要编译才生效。
 *       这一点必须说清楚，不能让人以为点一下就完事了。
 * </ol>
 */
import { computed, onMounted, ref } from 'vue'
import { ontology } from '../api/client'
import ObjectTypeForm from './ObjectTypeForm.vue'
import ActionTypeForm from './ActionTypeForm.vue'
import NewOntologyElementDialog from './NewOntologyElementDialog.vue'
import { splitLines } from './yamlEdit'
import { readAllowRoles, readElementId, removeRolePermission, undeclareFromDescriptor }
  from './ontologyEdit'
import type {
  OntologyFileChange,
  OntologySection,
  OntologyTree,
  OntologyValidation,
  OntologyValidationError,
  OntologyRuntimeStatus,
} from '../api/types'

/** 左侧树的分组。 */
const tree = ref<OntologyTree | null>(null)
const treeLoading = ref(true)
const treeError = ref('')

/** 当前选中的章节（相对路径）。 */
const selected = ref('')

/** 当前章节的内容与元信息。 */
const section = ref<OntologySection | null>(null)
const content = ref('')
const dirty = ref(false)
const loading = ref(false)

/** 校验结果。 */
const validation = ref<OntologyValidation | null>(null)
const validating = ref(false)

/** 提示条。 */
const toast = ref<{ title: string; detail: string; isError: boolean } | null>(null)

/** 保存与生成的忙碌态。 */
const saving = ref(false)
const generating = ref(false)
const reloading = ref(false)

/** 文本视图 / 表单视图的切换。 */
const viewMode = ref<'form' | 'text'>('form')

/** 加载本体树。 */
async function loadTree(): Promise<void> {
  treeLoading.value = true
  treeError.value = ''
  try {
    tree.value = await ontology.tree()
  } catch (e) {
    treeError.value = e instanceof Error ? e.message : String(e)
  } finally {
    treeLoading.value = false
  }
}

/** 打开一个章节。 */
async function openSection(path: string): Promise<void> {
  if (dirty.value && !window.confirm('当前章节有未保存的改动，切换会丢失。继续？')) {
    return
  }
  selected.value = path
  loading.value = true
  try {
    const result = await ontology.section(path)
    section.value = result
    content.value = result.content
    dirty.value = false
    // 打开即校验 —— 让使用者立刻看到这份本体有没有问题。
    await runValidate()
  } catch (e) {
    toast.value = { title: '打开失败', detail: describe(e), isError: true }
  } finally {
    loading.value = false
  }
}

/** 校验当前本体。 */
async function runValidate(): Promise<void> {
  validating.value = true
  try {
    validation.value = await ontology.validate()
  } catch (e) {
    toast.value = { title: '校验失败', detail: describe(e), isError: true }
  } finally {
    validating.value = false
  }
}

/** 保存当前章节。 */
async function save(): Promise<void> {
  if (!selected.value) return
  saving.value = true
  try {
    const result = await ontology.saveSection(selected.value, content.value)
    dirty.value = false
    toast.value = {
      title: '已保存',
      detail: result.message,
      isError: false,
    }
    await runValidate()
  } catch (e) {
    // 校验失败时后端返回 422 并带上逐条错误 —— 展示它们。
    const payload = e as { status?: number; errors?: OntologyValidationError[]; message?: string }
    if (payload.errors && payload.errors.length > 0) {
      validation.value = {
        valid: false,
        errors: payload.errors,
        warnings: [],
      }
      toast.value = {
        title: '校验未通过',
        detail: `发现 ${payload.errors.length} 处问题，原文件未改动。右侧列出了具体位置。`,
        isError: true,
      }
    } else {
      toast.value = { title: '保存失败', detail: describe(e), isError: true }
    }
  } finally {
    saving.value = false
  }
}

/** 从本体生成代码。 */
async function generate(): Promise<void> {
  generating.value = true
  try {
    const result = await ontology.generate()
    toast.value = {
      title: '生成完成',
      detail: result.message,
      isError: false,
    }
  } catch (e) {
    toast.value = { title: '生成失败', detail: describe(e), isError: true }
  } finally {
    generating.value = false
  }
}

/**
 * 把本体重新加载到运行时 —— <b>改动生效的那一步</b>。
 *
 * <p><b>为什么要有这个按钮</b>：本体的动作规则是由运行时解释器执行的，
 * 所以「改了 YAML 之后重新读一遍」就足以让改动生效 ——
 * 不需要编译、不需要重启服务。
 *
 * <p><b>为什么失败不是错误</b>：重载失败意味着「这次改动不能热加载」
 * （比如新增了对象类型的属性，那要改表结构）。此时<b>旧版本继续生效</b>，
 * 服务完全正常。所以这里展示成提示而不是红色报错 ——
 * 红色会让人以为服务坏了。
 */
async function reloadRuntime(): Promise<void> {
  reloading.value = true
  try {
    const result = await ontology.reload()
    if (result.ok) {
      const changed = [
        ...(result.changedActions ?? []).map((id) => `改: ${id}`),
        ...(result.addedActions ?? []).map((id) => `增: ${id}`),
        ...(result.removedActions ?? []).map((id) => `删: ${id}`),
      ]
      toast.value = {
        title: '已重载到运行时',
        detail:
          changed.length > 0
            ? `${result.message} 变更：${changed.join('、')}`
            : result.message,
        isError: false,
      }
    } else {
      toast.value = {
        title: '未重载 —— 旧版本继续生效',
        detail: result.message,
        isError: false,
      }
    }
    await loadRuntimeStatus()
  } catch (e) {
    toast.value = { title: '重载失败', detail: describe(e), isError: true }
  } finally {
    reloading.value = false
  }
}

/** 运行时当前生效的本体状态。 */
const runtimeStatus = ref<OntologyRuntimeStatus | null>(null)

/** 拉取运行时状态。 */
async function loadRuntimeStatus(): Promise<void> {
  try {
    runtimeStatus.value = await ontology.runtimeStatus()
  } catch {
    // 状态拿不到不影响主流程 —— 它只是界面上的一个说明。
    runtimeStatus.value = null
  }
}

/** 内容是否改过。 */
/**
 * 收到表单改动 —— <b>必须把新文本落到 {@code content} 上</b>。
 *
 * <p>表单在自己的草稿上编辑，父组件持有的是<b>保存时真正会写盘的那份文本</b>。
 * 只标记 dirty 而不更新 content 的话，保存下去的仍是旧内容 —— 改动凭空消失。
 */
function markDirty(next: string): void {
  content.value = next
  dirty.value = true
}

/** 错误翻译。 */
function describe(e: unknown): string {
  if (e && typeof e === 'object' && 'message' in e) {
    return String((e as { message: unknown }).message)
  }
  return String(e)
}

/** 当前章节是否只读。 */
const isReadOnly = computed(() => section.value?.editable === false)

/** 当前章节的文件名。 */
const fileName = computed(() => selected.value.split('/').pop() ?? '')

/** 当前章节的标题 —— 取 YAML 里的 name 字段，取不到就用文件名。 */
const displayTitle = computed(() => {
  const match = /^name:\s*(.+)$/m.exec(content.value)
  return match ? (match[1] ?? '').trim() : fileName.value
})

/** 错误按文件分组 —— 让人一眼看出是哪个文件的问题。 */
const errorsByFile = computed(() => {
  const grouped = new Map<string, OntologyValidationError[]>()
  for (const error of validation.value?.errors ?? []) {
    const list = grouped.get(error.file) ?? []
    list.push(error)
    grouped.set(error.file, list)
  }
  return grouped
})

/** 当前章节是否是对象类型。 */
const isObjectType = computed(() => selected.value.startsWith('object-types/'))

/** 当前章节是否是动作类型。 */
const isActionType = computed(() => selected.value.startsWith('action-types/'))

/**
 * 运行时状态里的对象类型元数据 —— 新建动作时用它生成合法的副作用声明。
 *
 * <p><b>为什么必须要它</b>：动作的 {@code effects.set} 只能写目标对象真实存在的属性。
 * 没有这份元数据，前端只能写死字段名，换个目标对象就必然校验失败 ——
 * 而批量提交是原子的，一次错就是全错。
 */
const objectTypeCatalog = computed(() => runtimeStatus.value?.objectTypes ?? {})

/** 新建要素对话框是否打开。 */
const creating = ref(false)
/** 新建要素提交中。 */
const creatingSubmitting = ref(false)
/** 新建要素失败信息。 */
const creatingError = ref('')

/** 新建要素需要读 ontology.yaml 与 roles.yaml 原文 —— 打开对话框时取。 */
const descriptorText = ref('')
const rolesText = ref('')

/** 打开新建对话框 —— 先把要改的两处原文取回来。 */
async function openCreateDialog(): Promise<void> {
  creatingError.value = ''
  try {
    const [descriptor, roles] = await Promise.all([
      ontology.section('ontology.yaml'),
      ontology.section('roles.yaml'),
    ])
    descriptorText.value = descriptor.content
    rolesText.value = roles.content
    creating.value = true
  } catch (e) {
    toast.value = { title: '无法打开新建对话框', detail: describe(e), isError: true }
  }
}

/**
 * 提交一批改动。
 *
 * <p><b>为什么必须是「一批」</b>：新增/删除一个本体要素要同时改好几处
 * （要素文件 + 声明 + 权限），而校验规则要求它们<b>同时成立</b>。
 * 逐个保存会陷入鸡生蛋死锁 —— 每一处单独存都因「另外两处还没改」而失败。
 */
async function submitChanges(changes: OntologyFileChange[]): Promise<void> {
  creatingSubmitting.value = true
  creatingError.value = ''
  try {
    const result = await ontology.commitChanges(changes)
    creating.value = false
    toast.value = { title: '已落盘', detail: result.message, isError: false }
    await loadTree()
    await runValidate()
    await loadRuntimeStatus()
  } catch (e) {
    const payload = e as { status?: number; errors?: OntologyValidationError[]; message?: string }
    if (payload.errors && payload.errors.length > 0) {
      validation.value = { valid: false, errors: payload.errors, warnings: [] }
      creatingError.value = `发现 ${payload.errors.length} 处问题，所有文件均未改动。`
    } else {
      creatingError.value = describe(e)
    }
  } finally {
    creatingSubmitting.value = false
  }
}

/**
 * 删除当前要素。
 *
 * <p>删除同样要<b>一次改多处</b>：删文件 + 从 {@code ontology.yaml} 撤声明
 * + 从 {@code roles.yaml} 撤执行权。少改一处，校验就会失败 ——
 * 而且失败会让人误以为「本体不允许删」。
 *
 * <p>被生命周期转换引用的要素不能删 —— 那种情况由后端校验拦下并说明原因。
 */
const deleting = ref(false)

async function deleteCurrentElement(): Promise<void> {
  if (!selected.value || !section.value) return
  const fileName = selected.value.split('/').pop() ?? ''
  const isAction = isActionType.value
  const sectionKey = isAction ? 'actionTypes' : 'objectTypes'
  const elementId = readElementId(content.value)

  if (!window.confirm(`确定删除「${displayTitle.value}」吗？\n\n将同时删除文件、撤掉声明与执行权。`)) {
    return
  }
  deleting.value = true
  try {
    const [descriptor, roles] = await Promise.all([
      ontology.section('ontology.yaml'),
      ontology.section('roles.yaml'),
    ])
    const changes: OntologyFileChange[] = [
      { path: selected.value, operation: 'DELETE' },
      {
        path: 'ontology.yaml',
        operation: 'UPDATE',
        content: undeclareFromDescriptor(descriptor.content, sectionKey, fileName),
      },
    ]
    // 动作才有执行权 —— 对象类型没有。
    if (isAction && elementId) {
      const allowRoles = readAllowRoles(content.value)
      let rolesContent = roles.content
      for (const role of allowRoles) {
        rolesContent = removeRolePermission(rolesContent, role, `execute:${elementId}`)
      }
      changes.push({ path: 'roles.yaml', operation: 'UPDATE', content: rolesContent })
    }
    await submitChanges(changes)
    selected.value = ''
    section.value = null
    content.value = ''
    dirty.value = false
  } catch (e) {
    toast.value = { title: '删除失败', detail: describe(e), isError: true }
  } finally {
    deleting.value = false
  }
}

/**
 * 当前章节是<b>单个</b>元素还是<b>元素集合</b>。
 *
 * <p>本体目录里两种形状都存在：
 * {@code vessel.yaml} 是一个对象类型；
 * {@code actions.yaml} 是一个动作类型的<b>列表</b>（顶层键是 {@code actions:}）。
 *
 * <p>表单只能编辑单个元素 —— 集合文件用表单渲染会得到一片空白，
 * 因为它没有 {@code id:} 这样的顶层字段。所以这里按<b>实际形状</b>判断，
 * 而不是按路径猜：路径只能说明「它在哪个目录」，说明不了「它长什么样」。
 */
const isSingleElement = computed(() => {
  const firstKey = splitLines(content.value)
    .map((line) => line.trim())
    .find((line) => line !== '' && !line.startsWith('#'))
  return firstKey !== undefined && !firstKey.endsWith(':')
})

onMounted(() => {
  void loadTree()
  void loadRuntimeStatus()
})
</script>

<template>
  <div class="modeling">
    <!-- 左：要素树 -->
    <aside class="tree-panel" aria-label="本体要素">
      <div class="panel-head">
        <p class="panel-title">本体要素</p>
        <p class="panel-note">{{ tree?.root }}</p>
      </div>

      <div v-if="treeLoading" class="scan" aria-hidden="true"></div>

      <div v-else-if="treeError" class="state is-error">
        <div class="state-title">读取失败</div>
        <div>{{ treeError }}</div>
      </div>

      <div v-else-if="!tree?.exists" class="state">
        <div class="state-title">本体目录不存在</div>
        <div>
          配置项 <code>app.ontology.dir</code> 指向的目录找不到。<br />
          本体是应用运行时的一部分，需要指向仓库里的 <code>ontology/</code>。
        </div>
      </div>

      <div v-else class="tree-scroll">
        <div v-for="group in tree.groups" :key="group.directory" class="tree-group">
          <p class="tree-group-name">
            {{ group.label }}
            <span v-if="!group.editable" class="tree-lock">只读</span>
          </p>
          <button
            v-for="file in group.files"
            :key="file"
            class="tree-item"
            :class="{ 'is-active': selected === file, 'is-locked': !group.editable }"
            type="button"
            @click="openSection(file)"
          >
            {{ file.split('/').pop() }}
          </button>
        </div>
      </div>
    </aside>

    <!-- 中：编辑器 -->
    <section class="editor-panel">
      <div v-if="!selected" class="state">
        <div class="state-title">选一个本体要素开始</div>
        <div>
          左边是本体里的 YAML 文件 —— 一个文件就是一个要素。<br />
          改完之后先校验，通过了保存；再点「重载到运行时」，改动立刻生效 —— 无需重启服务。
        </div>
      </div>

      <template v-else>
        <header class="editor-head">
          <div class="editor-title-box">
            <h3 class="editor-title">{{ displayTitle }}</h3>
            <p class="editor-path mono">{{ selected }}</p>
          </div>

          <div class="editor-actions">
            <div class="mode-switch" role="group" aria-label="编辑视图">
              <button
                type="button"
                class="mode-btn"
                :class="{ 'is-active': viewMode === 'form' }"
                @click="viewMode = 'form'"
              >
                表单
              </button>
              <button
                type="button"
                class="mode-btn"
                :class="{ 'is-active': viewMode === 'text' }"
                @click="viewMode = 'text'"
              >
                YAML
              </button>
            </div>

            <button class="btn btn-sm" type="button" :disabled="validating" @click="runValidate">
              {{ validating ? '校验中…' : '校验' }}
            </button>
            <button class="btn btn-sm btn-new" type="button" @click="openCreateDialog">
              新建要素
            </button>
            <button
              v-if="selected && !isReadOnly"
              class="btn btn-sm btn-danger"
              type="button"
              :disabled="deleting"
              title="删除当前要素 —— 同时撤掉声明与执行权"
              @click="deleteCurrentElement"
            >
              {{ deleting ? '删除中…' : '删除' }}
            </button>
            <button
              class="btn btn-sm"
              type="button"
              :disabled="generating"
              @click="generate"
            >
              {{ generating ? '生成中…' : '生成代码' }}
            </button>
            <button
              class="btn btn-sm btn-reload"
              type="button"
              :disabled="reloading"
              title="把本体重新加载到运行时 —— 改动立刻生效，无需重启服务"
              @click="reloadRuntime"
            >
              {{ reloading ? '重载中…' : '重载到运行时' }}
            </button>
            <button
              class="btn btn-sm btn-primary"
              type="button"
              :disabled="!dirty || saving || isReadOnly"
              @click="save"
            >
              {{ saving ? '保存中…' : dirty ? '保存' : '已保存' }}
            </button>
          </div>
        </header>

        <div v-if="runtimeStatus" class="runtime-note">
          运行时已加载本体版本 {{ runtimeStatus.version }}，
          {{ runtimeStatus.interpretedActions.length }} 个动作由本体 YAML 驱动 ——
          改动后点「重载到运行时」立即生效，无需重启服务。
        </div>

        <div v-if="isReadOnly" class="readonly-note">
          冻结参考是外部契约的快照 —— 只读。改动它需要走评审流程。
        </div>

        <div v-if="loading" class="state">正在读取…</div>

        <template v-else>
          <!-- 表单视图：只呈现结构化字段，复杂语法交给 YAML 视图 -->
          <div v-if="viewMode === 'form'" class="form-scroll">
            <ObjectTypeForm
              v-if="isObjectType && isSingleElement"
              :content="content"
              :read-only="isReadOnly"
              @change="markDirty"
            />
            <ActionTypeForm
              v-else-if="isActionType && isSingleElement"
              :content="content"
              :read-only="isReadOnly"
              @change="markDirty"
            />
            <div v-else-if="!isSingleElement" class="state">
              <div class="state-title">这是一个集合文件</div>
              <div>
                它装的是多个同类元素，不是一个 —— 表单只适用于单个元素。<br />
                切到「YAML」视图直接编辑原文 —— 效果完全一样。
              </div>
            </div>
            <div v-else class="state">
              <div class="state-title">这一类暂不支持表单编辑</div>
              <div>切到「YAML」视图直接编辑原文 —— 效果完全一样。</div>
            </div>
          </div>

          <!-- 文本视图：原文 -->
          <div v-else class="text-scroll">
            <textarea
              v-model="content"
              class="yaml-editor mono"
              spellcheck="false"
              :readonly="isReadOnly"
              @input="markDirty(content)"
            ></textarea>
          </div>
        </template>
      </template>
    </section>

    <!-- 右：校验结果 -->
    <aside class="check-panel" aria-label="校验结果">
      <div class="panel-head">
        <p class="panel-title">校验结果</p>
        <p v-if="validation" class="panel-note">
          <span v-if="validation.valid" class="check-ok">✓ 全部通过</span>
          <span v-else class="check-bad">
            {{ validation.errors.length }} 个错误<span v-if="validation.warnings.length">
              · {{ validation.warnings.length }} 个提示</span
            >
          </span>
        </p>
      </div>

      <div v-if="!validation" class="state">选一个要素后自动校验</div>

      <div v-else-if="validation.valid && validation.warnings.length === 0" class="state">
        <div class="state-title">没有问题</div>
        <div>本体结构完整、引用一致、权限齐备。</div>
      </div>

      <div v-else class="check-scroll">
        <div v-for="[file, errors] in errorsByFile" :key="file" class="error-group">
          <p class="error-file mono">{{ file }}</p>
          <div v-for="(error, index) in errors" :key="index" class="error-item">
            <p class="error-line mono">
              <span v-if="error.hasLine">第 {{ error.line }} 行</span>
              <span v-else>位置未定位</span>
              <span v-if="error.itemId && error.itemId !== '（校验器内部）'" class="error-item-id">
                {{ error.itemId }}
              </span>
            </p>
            <p class="error-reason">{{ error.reason }}</p>
            <p v-if="error.suggestion" class="error-suggestion">建议：{{ error.suggestion }}</p>
          </div>
        </div>

        <div v-if="validation.warnings.length" class="error-group">
          <p class="error-file mono">提示</p>
          <div v-for="(warning, index) in validation.warnings" :key="index" class="error-item">
            <p class="error-reason">{{ warning }}</p>
          </div>
        </div>
      </div>
    </aside>

    <!-- 新建要素对话框 -->
    <NewOntologyElementDialog
      v-if="creating"
      :object-types="objectTypeCatalog"
      :descriptor-text="descriptorText"
      :roles-text="rolesText"
      :submitting="creatingSubmitting"
      :error="creatingError"
      @submit="submitChanges"
      @cancel="creating = false"
    />
  </div>
</template>

<style scoped>
.modeling {
  display: grid;
  grid-template-columns: 240px minmax(0, 1fr) 300px;
  height: calc(100vh - 108px);
  min-height: 520px;
}

/* ---- 左：树 ---- */
.tree-panel {
  background: var(--panel);
  border-right: 1px solid var(--edge-soft);
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.panel-head {
  padding: 12px 14px;
  border-bottom: 1px solid var(--edge-soft);
}

.panel-title {
  font-size: 12px;
  font-weight: 600;
  margin: 0;
  letter-spacing: 0.03em;
}

.panel-note {
  font-size: 10.5px;
  color: var(--ink-faint);
  margin: 3px 0 0;
  word-break: break-all;
}

.tree-scroll {
  overflow-y: auto;
  flex: 1;
  padding: 6px 0 14px;
}

.tree-group {
  margin-bottom: 4px;
}

.tree-group-name {
  font-size: 10.5px;
  color: var(--ink-faint);
  letter-spacing: 0.08em;
  padding: 8px 14px 4px;
  margin: 0;
  display: flex;
  align-items: center;
  gap: 6px;
}

.tree-lock {
  font-size: 9.5px;
  border: 1px solid var(--edge);
  border-radius: 2px;
  padding: 0 4px;
  color: var(--ink-faint);
}

.tree-item {
  display: block;
  width: 100%;
  text-align: left;
  border: none;
  border-left: 2px solid transparent;
  background: none;
  color: var(--ink-muted);
  font-family: var(--font-mono);
  font-size: 11.5px;
  padding: 5px 14px;
  cursor: pointer;
  transition: background 0.1s ease, color 0.1s ease;
}

.tree-item:hover {
  background: var(--panel-raised);
  color: var(--ink);
}

.tree-item.is-active {
  background: var(--panel-raised);
  color: var(--ink);
  border-left-color: var(--signal);
}

.tree-item.is-locked {
  color: var(--ink-faint);
}

/* ---- 中：编辑器 ---- */
.editor-panel {
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
  background: var(--night);
}

.editor-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 18px;
  border-bottom: 1px solid var(--edge-soft);
  background: var(--panel);
}

.editor-title {
  font-size: 14px;
  font-weight: 600;
  margin: 0;
}

.editor-path {
  font-size: 10.5px;
  color: var(--ink-faint);
  margin: 2px 0 0;
}

.editor-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.mode-switch {
  display: flex;
  border: 1px solid var(--edge);
  border-radius: var(--radius);
  overflow: hidden;
}

.mode-btn {
  font-family: inherit;
  font-size: 11px;
  padding: 4px 11px;
  border: none;
  background: var(--panel-raised);
  color: var(--ink-faint);
  cursor: pointer;
}

.mode-btn.is-active {
  background: var(--edge-soft);
  color: var(--ink);
}

.readonly-note {
  padding: 8px 18px;
  font-size: 11.5px;
  color: var(--signal);
  background: rgba(240, 168, 60, 0.07);
  border-bottom: 1px solid var(--edge-soft);
}

/*
 * 运行时状态条 —— 说明「现在跑的是哪一版本体」。
 *
 * <p>用中性色而非强调色：它是常态说明，不是提示，也不是警告。
 */
.runtime-note {
  padding: 7px 18px;
  font-size: 11.5px;
  color: var(--ink-muted);
  background: color-mix(in srgb, var(--panel) 60%, var(--edge-soft));
  border-bottom: 1px solid var(--edge-soft);
}

/*
 * 「重载到运行时」按钮。
 *
 * <p>与「保存」区分开：保存是<b>落盘</b>，重载是<b>生效</b>。
 * 两件事必须能一眼分清 —— 以为「保存了就生效了」是这类平台最常见的误操作。
 *
 * <p>用 {@code --beacon}（青）而不是 {@code --signal}（琥珀）：
 * 琥珀在本项目里表示「需要注意」，而重载是一个<b>正常操作</b>。
 */
.btn-reload {
  color: var(--beacon);
  border-color: color-mix(in srgb, var(--beacon) 40%, transparent);
}

.btn-reload:hover:not(:disabled) {
  background: color-mix(in srgb, var(--beacon) 12%, transparent);
}

/*
 * 「新建要素」按钮。
 *
 * <p>用 {@code --beacon}（青）：新增本体要素是<b>正常操作</b>，
 * 不是需要警示的动作 —— 警示色留给「删除」和「重载失败」。
 */
.btn-new {
  color: var(--beacon);
  border-color: color-mix(in srgb, var(--beacon) 40%, transparent);
}

.btn-new:hover:not(:disabled) {
  background: color-mix(in srgb, var(--beacon) 12%, transparent);
}

/* 「删除」按钮 —— 唯一用警示色的操作。 */
.btn-danger {
  color: var(--alert);
  border-color: color-mix(in srgb, var(--alert) 40%, transparent);
}

.btn-danger:hover:not(:disabled) {
  background: color-mix(in srgb, var(--alert) 12%, transparent);
}

.form-scroll,
.text-scroll {
  flex: 1;
  overflow-y: auto;
  min-height: 0;
}

.yaml-editor {
  width: 100%;
  height: 100%;
  min-height: 420px;
  border: none;
  outline: none;
  resize: none;
  background: var(--night);
  color: var(--ink);
  padding: 16px 18px;
  font-size: 12.5px;
  line-height: 1.7;
  tab-size: 2;
}

/* ---- 右：校验 ---- */
.check-panel {
  background: var(--panel);
  border-left: 1px solid var(--edge-soft);
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.check-ok {
  color: var(--beacon);
}

.check-bad {
  color: var(--alert);
}

.check-scroll {
  overflow-y: auto;
  flex: 1;
  padding: 10px 0 16px;
}

.error-group {
  padding: 6px 14px 10px;
  border-bottom: 1px solid var(--edge-soft);
}

.error-file {
  font-size: 10.5px;
  color: var(--ink-faint);
  margin: 0 0 6px;
  word-break: break-all;
}

.error-item {
  border-left: 2px solid var(--alert);
  padding-left: 9px;
  margin-bottom: 10px;
}

.error-line {
  font-size: 10.5px;
  color: var(--signal);
  margin: 0 0 2px;
  display: flex;
  gap: 8px;
  align-items: baseline;
}

.error-item-id {
  color: var(--ink-faint);
}

.error-reason {
  font-size: 12px;
  color: var(--ink);
  margin: 0;
  line-height: 1.5;
}

.error-suggestion {
  font-size: 11px;
  color: var(--ink-muted);
  margin: 3px 0 0;
}

@media (max-width: 1100px) {
  .modeling {
    grid-template-columns: 200px minmax(0, 1fr);
  }
  .check-panel {
    display: none;
  }
}
</style>
