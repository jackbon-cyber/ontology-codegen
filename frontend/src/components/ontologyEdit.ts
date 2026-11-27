/**
 * 本体要素的<b>批量</b>编辑工具。
 *
 * <h2>为什么是「批量」而不是「单文件」</h2>
 *
 * <p>新增一个本体要素从来不是「加一个文件」这么单纯 —— 至少要同时改三处：
 * <ol>
 *   <li>新建要素文件；</li>
 *   <li>在 {@code ontology.yaml} 里声明它；</li>
 *   <li>在 {@code roles.yaml} 里给它对应的执行权。</li>
 * </ol>
 *
 * <p>而本体的校验规则要求这三处<b>同时成立</b> ——
 * 文件在但没声明会被拒，声明了但文件不在会被拒，
 * 动作的 {@code allow} 与角色的 {@code execute:} 不对齐也会被拒。
 *
 * <p>于是逐个文件保存会陷入<b>鸡生蛋死锁</b>：每一处单独保存都因为
 * 「另外两处还没改」而校验失败 —— 结果哪儿都改不动。
 *
 * <p>本模块的职责就是<b>把三处改动一次性凑齐</b>，交给后端整体校验、整体落盘。
 *
 * <h2>编辑策略</h2>
 *
 * <p>沿用 {@code yamlEdit.ts} 的原则：<b>只在文本上做定点替换</b>，
 * 不解析重排。理由一样 —— 重新序列化会抹掉本体文件里的注释，
 * 而那些注释里写的是领域知识，是本体最值钱的部分。
 */
import { splitLines, joinLines } from './yamlEdit'

/** 新建动作类型时的表单输入。 */
export interface NewActionSpec {
  /** 动作 id —— 驼峰，如 {@code suspendVessel}。 */
  id: string
  /** 动作名 —— 中文。 */
  name: string
  /** 目标对象类型 id —— 下划线，如 {@code otp_control_order}。 */
  target: string
  /** 目标对象的主键字段名。 */
  targetKey: string
  /** 风险等级。 */
  riskLevel: 'R1' | 'R2' | 'R3'
  /** 允许执行的角色 id（IAM 四角色之一）。 */
  allowRole: string
  /** 一句话说明。 */
  summary: string
  /**
   * 要写入的属性 —— 属性名 + 常量值。
   *
   * <p><b>为什么必须来自本体元数据</b>：{@code effects.set} 的键必须是目标对象
   * 真实存在的属性（{@code OntologyValidator} 逐键核对）。前端写死一个字段名，
   * 换个目标对象就必然校验失败 —— 而失败发生在「整批原子提交」里，一次错就是全错。
   */
  updates: ActionUpdateSpec[]
}

/** 一处属性写入。 */
export interface ActionUpdateSpec {
  /** 属性名 —— 必须是目标对象已声明的属性。 */
  property: string
  /** 常量值 —— 写成 {@code {const: X}}。 */
  value: string
}

/** 新建对象类型时的表单输入。 */
export interface NewObjectSpec {
  /** 对象类型 id —— 下划线，如 {@code otp_vessel}。 */
  id: string
  /** 对象类型名 —— 中文。 */
  name: string
  /** 领域。 */
  domain: string
  /** 主键字段名。 */
  identityKey: string
  /** 可读该对象的角色 id 列表。 */
  readRoles: string[]
  /** 可直写该对象的角色 id 列表。 */
  writeRoles: string[]
  /** 一句话说明。 */
  description: string
}

/**
 * 生成一个动作类型的 YAML 全文。
 *
 * <p>模板刻意写得<b>完整可用</b> —— 生成的文本直接提交就能通过校验，
 * 不需要使用者先补全一堆字段才知道对不对。
 *
 * <h2>为什么副作用按传入的属性清单生成</h2>
 *
 * <p>{@code effects.update.set} 的每一个键都必须是目标对象<b>真实存在</b>的属性
 * —— 后端 {@code OntologyValidator} 会逐键核对，不存在就整批拒绝。
 * 所以这里不写死任何字段名：调用方按本体元数据选出要写的属性，
 * 本函数只负责把它们排版成合法的 YAML。
 *
 * @param spec 表单输入
 * @returns YAML 文本
 */
export function buildActionTypeYaml(spec: NewActionSpec): string {
  const approval = spec.riskLevel === 'R3'
  // 有属性要写时才生成 update 块 —— 空的 update 会让加载器以为
  // 「声明了副作用但没写 object」，那是结构错误。
  const updateBlock =
    spec.updates.length > 0
      ? `  update:\n    object: ${spec.target}\n    set:\n` +
        spec.updates.map((update) => `      ${update.property}: {const: ${update.value}}`).join('\n') +
        '\n'
      : ''
  return `# ${spec.name}
#
# 动作类型 —— 描述「谁能做什么、做完会发生什么」。
# 改这个文件不需要重新生成代码：点「重载到运行时」即刻生效。
id: ${spec.id}
name: ${spec.name}
target: ${spec.target}
targetKey: ${spec.targetKey}
riskLevel: ${spec.riskLevel}
summary: >
  ${spec.summary}
request:
  properties:
    - {name: ${spec.targetKey}, type: string, required: true, description: 目标主键}
authorization:
  allow: [${spec.allowRole}]
  deny: []
  requireApproval: ${approval}
effects:
${updateBlock}  create: []
  links: []
outcome:
  field: request.${spec.targetKey}
  outcomes:
    - when: {exists: true}
      then:
        pendingActions: []
        requiredApproval: []
        events:
          - {type: otp.workflow.changed,
             payload: {${spec.targetKey}: {from: request.${spec.targetKey}}}}
audit:
  logFields: [${spec.targetKey}]
`
}

/**
 * 生成一个对象类型的 YAML 全文。
 *
 * @param spec 表单输入
 * @returns YAML 文本
 */
export function buildObjectTypeYaml(spec: NewObjectSpec): string {
  const read = spec.readRoles.length > 0 ? spec.readRoles.join(', ') : 'admin'
  const write = spec.writeRoles.length > 0 ? spec.writeRoles.join(', ') : 'admin'
  return `# ${spec.name}
#
# 对象类型 —— 描述「这个领域里有什么东西、长什么样」。
# 改这个文件不需要重新生成代码：点「重载到运行时」即刻生效。
id: ${spec.id}
name: ${spec.name}
domain: ${spec.domain}
identityKeys: [${spec.identityKey}]
description: >
  ${spec.description}
permissions:
  read: [${read}]
  write: [${write}]
properties:
  - {name: ${spec.identityKey}, type: string, required: true, description: 主键}
`
}

/**
 * 在 {@code ontology.yaml} 的某个列表键下追加一条声明。
 *
 * <p>只动那一行 —— 其它行（包括注释）一个字节都不碰。
 *
 * @param descriptorText {@code ontology.yaml} 原文
 * @param sectionKey 列表键，如 {@code actionTypes} / {@code objectTypes}
 * @param fileName 文件名，如 {@code suspend-vessel.yaml}
 * @returns 追加后的文本；找不到列表时原样返回
 */
export function declareInDescriptor(
  descriptorText: string,
  sectionKey: string,
  fileName: string,
): string {
  const lines = splitLines(descriptorText)
  const keyIndex = lines.findIndex((line) => line.startsWith(sectionKey + ':'))
  if (keyIndex < 0) return descriptorText

  // 找列表的最后一项 —— 新声明要接在它后面。
  let lastItem = -1
  for (let i = keyIndex + 1; i < lines.length; i++) {
    const line = lines[i] ?? ''
    if (line.trim() === '') continue
    if (!/^\s/.test(line)) break
    if (/^\s*-\s/.test(line)) lastItem = i
  }
  if (lastItem < 0) return descriptorText

  const indent = (lines[lastItem] ?? '').match(/^\s*/)?.[0] ?? '  '
  lines.splice(lastItem + 1, 0, `${indent}- ${fileName}`)
  return joinLines(lines, descriptorText)
}

/**
 * 从 {@code ontology.yaml} 里移除一条声明。
 *
 * @param descriptorText {@code ontology.yaml} 原文
 * @param sectionKey 列表键
 * @param fileName 文件名
 * @returns 移除后的文本
 */
export function undeclareFromDescriptor(
  descriptorText: string,
  sectionKey: string,
  fileName: string,
): string {
  const lines = splitLines(descriptorText)
  const keyIndex = lines.findIndex((line) => line.startsWith(sectionKey + ':'))
  if (keyIndex < 0) return descriptorText

  for (let i = keyIndex + 1; i < lines.length; i++) {
    const line = lines[i] ?? ''
    if (line.trim() === '') continue
    if (!/^\s/.test(line)) break
    if (line.trim() === `- ${fileName}`) {
      lines.splice(i, 1)
      return joinLines(lines, descriptorText)
    }
  }
  return descriptorText
}

/**
 * 给某个角色加一条权限。
 *
 * <p>{@code roles.yaml} 里角色的权限是一个<b>可以跨行的 flow 列表</b>：
 * <pre>
 * permissions: [read:*, execute:createInspectionTask, execute:assignInspectionTask,
 *                write:otp_inspection_task]
 * </pre>
 *
 * <p>所以不能简单地做字符串替换 —— 必须先定位到<b>那个角色块</b>里的
 * {@code permissions:} 值，再把新权限插到它的闭合方括号之前。
 *
 * @param rolesText {@code roles.yaml} 原文
 * @param roleId 角色 id
 * @param permission 权限串，如 {@code execute:suspendVessel}
 * @returns 加入权限后的文本；找不到角色或已有该权限时原样返回
 */
export function addRolePermission(
  rolesText: string,
  roleId: string,
  permission: string,
): string {
  const located = locatePermissionList(rolesText, roleId)
  if (!located) return rolesText
  if (located.items.includes(permission)) return rolesText

  // <b>外科式插入</b>：在闭合方括号前插入一项，
  // 其余字符（缩进、折行、注释）一个字节都不动。
  const inner = rolesText.slice(located.startOffset, located.endOffset)
  // 列表内容末尾若已有逗号，就接在它后面；否则先补一个逗号。
  const trimmedInner = inner.replace(/\s+$/, '')
  const needsComma = trimmedInner !== '' && !trimmedInner.endsWith(',')
  const insertion = `${needsComma ? ',' : ''} ${permission}`

  return (
    rolesText.slice(0, located.endOffset) +
    insertion +
    rolesText.slice(located.endOffset)
  )
}

/**
 * 从某个角色移除一条权限。
 *
 * <p><b>为什么不能只做字符串替换</b>：权限列表是 flow 列表，
 * 权限项可能是 {@code , execute:x}（后面还有别的）、
 * {@code execute:x, }（在中间）或 {@code execute:x]}（在最后），
 * 三种位置要删的字符不一样。而且删完可能留下一个<b>悬空的逗号</b>
 * （{@code [read:*, ]}）—— 那会让 YAML 解析失败。
 *
 * @param rolesText {@code roles.yaml} 原文
 * @param roleId 角色 id
 * @param permission 权限串
 * @returns 移除后的文本
 */
export function removeRolePermission(
  rolesText: string,
  roleId: string,
  permission: string,
): string {
  const located = locatePermissionList(rolesText, roleId)
  if (!located) return rolesText
  if (!located.items.includes(permission)) return rolesText

  // <b>外科式删除</b>：只切掉权限项本身与它旁边的一个分隔逗号，
  // 其余字符（缩进、折行、注释）一个字节都不动。
  // <b>为什么不能重新排版</b>：重新分行会把权限项挪到别的行上 ——
  // 内容虽然等价，但 Git diff 会显示整个列表都变了，
  // 而本体文件的排版本身带信息（哪些权限属于同一组）。
  const removal = locateItemSpan(rolesText, located, permission)
  if (!removal) return rolesText

  const before = rolesText.slice(0, removal.start)
  const after = rolesText.slice(removal.end)
  return before + after
}

/**
 * 一个 flow 列表项在原文里的字符区间。
 */
interface ItemSpan {
  /** 起始下标（含）。 */
  start: number
  /** 结束下标（不含）。 */
  end: number
}

/**
 * 定位某个权限项在原文里的字符区间，并把它旁边的一个分隔逗号一并纳入。
 *
 * @param rolesText 原文
 * @param location 列表位置
 * @param permission 权限项
 * @returns 区间；找不到返回 null
 */
function locateItemSpan(
  rolesText: string,
  location: PermissionListLocation,
  permission: string,
): ItemSpan | null {
  const listStart = location.startOffset
  const listEnd = location.endOffset

  // 在列表内部按顶层逗号切分，并记录每一项的区间。
  let itemStart = listStart
  let depth = 0
  let quote: string | null = null
  for (let i = listStart; i < listEnd; i++) {
    const char = rolesText[i] ?? ''
    if (quote) {
      if (char === quote && rolesText[i - 1] !== '\\') quote = null
      continue
    }
    if (char === '"' || char === "'") {
      quote = char
      continue
    }
    if (char === '[' || char === '{') {
      depth++
      continue
    }
    if (char === ']' || char === '}') {
      depth--
      continue
    }
    if (char === ',' && depth === 0) {
      const item = rolesText.slice(itemStart, i)
      if (item.trim() === permission) {
        return spanWithSeparator(rolesText, itemStart, i)
      }
      itemStart = i + 1
    }
  }
  // 最后一项（没有尾随逗号）。
  const last = rolesText.slice(itemStart, listEnd)
  if (last.trim() === permission) {
    return spanWithSeparator(rolesText, itemStart, listEnd)
  }
  return null
}

/**
 * 把权限项的区间扩展为「连同一个分隔逗号」。
 *
 * <p>优先吃掉<b>它后面</b>的逗号 —— 留着前面的逗号会让
 * {@code [a, b, c]} 删掉 b 之后变成 {@code [a, c]}（正确），
 * 而删掉 c 之后变成 {@code [a, b]}（正确）；
 * 但如果吃的是前面的逗号，删掉 b 会得到 {@code [a c]}（错误）。
 *
 * @param text 原文
 * @param start 项起始
 * @param end 项结束
 * @returns 扩展后的区间
 */
function spanWithSeparator(text: string, start: number, end: number): ItemSpan {
  // 先去掉项前面的空白 —— 那些空白要跟着逗号一起走。
  let trimmedStart = start
  while (trimmedStart < end && /\s/.test(text[trimmedStart] ?? '')) trimmedStart++

  // 后面有逗号 —— 连它后面的空白一起吃掉。
  let trimmedEnd = end
  while (trimmedEnd < text.length && /\s/.test(text[trimmedEnd] ?? '')) trimmedEnd++
  if (text[trimmedEnd] === ',') {
    trimmedEnd++
    while (trimmedEnd < text.length && /[ \t]/.test(text[trimmedEnd] ?? '')) trimmedEnd++
    return { start: trimmedStart, end: trimmedEnd }
  }

  // 后面没有逗号 —— 吃前面的逗号。
  let back = trimmedStart - 1
  while (back >= 0 && /[ \t]/.test(text[back] ?? '')) back--
  if (text[back] === ',') {
    return { start: back, end: trimmedEnd }
  }
  return { start: trimmedStart, end: trimmedEnd }
}

/**
 * 一个角色在 {@code roles.yaml} 里的权限列表位置。
 */
interface PermissionListLocation {
  /** {@code permissions:} 所在行下标。 */
  startLine: number
  /** 列表占用的行数。 */
  lineCount: number
  /** 列表里的权限项（已去空白，已去引号）。 */
  items: string[]
  /** 列表内容（不含方括号）在原文里的起始绝对下标。 */
  startOffset: number
  /** 闭合方括号在原文里的绝对下标。 */
  endOffset: number
}

/**
 * 定位某个角色的权限列表。
 *
 * <h2>为什么必须解析而不是做正则</h2>
 *
 * <p>权限项本身含冒号（{@code write:otp_inspection_task}），
 * 列表又可以折行。于是「按行切开再按冒号切」会把
 * {@code write:otp_inspection_task} 切成 {@code write} 与 {@code otp_inspection_task}
 * —— 而这正是本函数最初版本的 bug。
 *
 * <p>所以这里只按<b>方括号</b>配对来切，列表内部的内容原样保留。
 *
 * <h2>为什么全程用原文的绝对下标</h2>
 *
 * <p>因为本体的 YAML 在 Windows 上是 CRLF、在 Linux 上是 LF。
 * 如果先把行拼成字符串再算长度，{@code \r\n} 与 {@code \n} 长度不同，
 * 算出来的下标会<b>每经过一个折行就偏一</b> ——
 * 插进去的内容就会切在词中间（实测切出过 {@code w, execute:xrite:otp_...}）。
 * 直接在原文里找闭合方括号，就不会有这个偏移。
 *
 * @param rolesText {@code roles.yaml} 原文
 * @param roleId 角色 id
 * @returns 位置信息；找不到返回 null
 */
function locatePermissionList(rolesText: string, roleId: string): PermissionListLocation | null {
  const lines = splitLines(rolesText)
  const roleIndex = lines.findIndex((line) => line.trim() === `- id: ${roleId}`)
  if (roleIndex < 0) return null

  // 定位该角色块内的 permissions 行 —— 到下一个同级角色为止。
  let permissionsIndex = -1
  for (let i = roleIndex + 1; i < lines.length; i++) {
    const line = lines[i] ?? ''
    if (/^\s*-\s+id:/.test(line)) break
    if (/^\s*permissions:/.test(line)) {
      permissionsIndex = i
      break
    }
  }
  if (permissionsIndex < 0) return null

  // 列表内容的起始绝对下标 —— permissions: 那一行的 '[' 之后。
  let listStart = 0
  for (let i = 0; i < permissionsIndex; i++) {
    listStart += (lines[i] ?? '').length + eolLength(rolesText, i)
  }
  const bracketInLine = (lines[permissionsIndex] ?? '').indexOf('[')
  if (bracketInLine < 0) return null
  listStart += bracketInLine + 1

  // 在原文里找配对的 ']' —— 不折行、不重排，长度天然正确。
  const listEnd = rolesText.indexOf(']', listStart)
  if (listEnd < 0) return null

  const inner = rolesText.slice(listStart, listEnd)
  const items = inner
    .split(',')
    .map((item) => item.trim())
    .filter((item) => item !== '')

  // 列表占用的行数 —— 用于折行结构。
  const lineCount = countLinesBetween(rolesText, listStart, listEnd)

  return {
    startLine: permissionsIndex,
    lineCount,
    items,
    startOffset: listStart,
    endOffset: listEnd,
  }
}

/**
 * 第 n 行结束后的行尾符长度 —— CRLF 是 2，LF 是 1。
 *
 * <p><b>为什么不能一律用 1</b>：Windows 上本体文件是 CRLF，
 * 按 1 算会让后面每一行的绝对下标都偏小。
 */
function eolLength(text: string, lineIndex: number): number {
  const lines = splitLines(text)
  if (lineIndex >= lines.length - 1) return 0
  return text.includes('\r\n') ? 2 : 1
}

/**
 * 从起始下标到结束下标之间跨越了几行。
 */
function countLinesBetween(text: string, start: number, end: number): number {
  const segment = text.slice(start, end)
  return segment.split(/\r?\n/).length
}

/**
 * 从一段 YAML 里读出某个动作/对象类型的 id。
 *
 * @param text YAML 原文
 * @returns id；取不到返回空串
 */
export function readElementId(text: string): string {
  const match = /^id:\s*(.+)$/m.exec(text)
  return match ? (match[1] ?? '').trim() : ''
}

/**
 * 从一段 YAML 里读出某个动作的 {@code authorization.allow} 列表。
 *
 * @param text YAML 原文
 * @returns 角色 id 列表；取不到返回空数组
 */
export function readAllowRoles(text: string): string[] {
  const match = /^\s*allow:\s*\[([^\]]*)\]/m.exec(text)
  if (!match) return []
  return (match[1] ?? '')
    .split(',')
    .map((item) => item.trim())
    .filter((item) => item !== '')
}

/**
 * 把 id 转成文件名 —— 驼峰转短横线。
 *
 * @param id 元素 id
 * @returns 文件名（不含扩展名）
 */
export function idToFileName(id: string): string {
  return id
    .replace(/([a-z0-9])([A-Z])/g, '$1-$2')
    .replace(/_/g, '-')
    .toLowerCase()
}

/**
 * 从对象类型的属性清单里挑出「可以被动作写入」的属性。
 *
 * <h2>为什么要挑，而不是全给</h2>
 *
 * <p>动作的 {@code effects.set} 只能写目标对象真实存在的属性 ——
 * 后端会逐键核对。但并非所有属性都适合当副作用目标：
 *
 * <ul>
 *   <li><b>身份键</b> —— 改了它就换了对象身份，动作失去「改这一条」的语义；
 *       而且目标主键本身就在用它定位，改了会自相矛盾。
 *   <li><b>只读的主数据属性</b> —— 如船舶的船名、船旗：那是 MDM 的权威数据，
 *       本域动作改它等于伪造主数据。
 *   <li><b>共享属性</b>（{@code created_at} / {@code updated_at} / {@code object_version}）
 *       —— 由框架维护，动作不该插手。
 * </ul>
 *
 * <p>剩下的是「本域动作可以改的领域字段」—— 比如查验任务的 {@code status}、
 * 布控指令的 {@code release_reason}。
 *
 * @param properties 对象类型的属性清单
 * @returns 可写入的属性名（保持声明顺序）
 */
export function writablePropertyNames(
  properties: ReadonlyArray<{
    name: string
    required: boolean
    identityKey: boolean
    enumValues: string[]
    defaultValue?: string | null
  }>,
): string[] {
  // 由框架维护的共享属性 —— 动作写了会和框架打架。
  const frameworkManaged = new Set([
    'id',
    'tenant_id',
    'source_system',
    'source_record_id',
    'valid_from',
    'valid_to',
    'object_version',
    'created_at',
    'updated_at',
  ])
  return properties
    .filter((property) => !property.identityKey)
    .filter((property) => !frameworkManaged.has(property.name))
    .map((property) => property.name)
}

/**
 * 给属性选一个默认的写入值。
 *
 * <p>优先取该属性的默认值 —— 它是本体里已经声明的合法值。
 * 没有默认值时，若属性是枚举，取它的第一个枚举值；否则留空让使用者填。
 *
 * @param property 属性元数据
 * @returns 默认值；无从判断时返回空串
 */
export function defaultUpdateValue(property: {
  enumValues: string[]
  defaultValue?: string | null
}): string {
  if (property.defaultValue !== null && property.defaultValue !== undefined && property.defaultValue !== '') {
    return property.defaultValue
  }
  return property.enumValues[0] ?? ''
}
