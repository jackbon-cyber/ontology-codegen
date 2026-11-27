/**
 * YAML 文本的<b>局部</b>编辑工具。
 *
 * <h2>为什么不做「解析 → 改模型 → 重新序列化」</h2>
 *
 * <p>因为那会毁掉注释与格式。本体文件里有大量注释，
 * 那些注释不是装饰 —— 里面写着「为什么 inverse 留空」「为什么第 7 条关系补声明」。
 * 整体重新序列化会把它们全部抹掉，而那正是本体文件最值钱的部分。
 *
 * <p>所以这里的策略是：<b>只在文本上做定点替换</b>。
 * 改一个属性名，就只动那一行；其它行 —— 包括注释 —— 一个字节都不碰。
 *
 * <h2>代价</h2>
 *
 * <p>文本操作比结构化操作脆弱。所以：
 * ① 每个编辑函数都尽量<b>窄</b>，只处理它明确知道形状的东西；
 * ② 找不到就<b>原样返回</b>，绝不猜；
 * ③ 改完之后由后端的完整校验兜底 —— YAML 写坏了会在保存时被拦下。
 */

/** 一个 YAML 映射项（键 → 值，按出现顺序）。 */
export interface FlowEntry {
  key: string
  /** 原始值文本（已去掉外层引号）。 */
  value: string
}

/** 文本区块的位置。 */
export interface BlockRange {
  /** 起始行下标（0 起始，含）。 */
  start: number
  /** 结束行下标（0 起始，含）。 */
  end: number
}

/** 拆分 YAML 行。 */
export function splitLines(text: string): string[] {
  return text.split(/\r?\n/)
}

/**
 * 判定文本用的行尾符 —— CRLF 还是 LF。
 *
 * <p><b>为什么必须保留</b>：本体文件在 Windows 上是 CRLF。
 * 如果编辑后统一按 LF 写回，整个文件会变成"全文件改动"——
 * 每次保存都产生一个巨大的 diff，把真正的那一行改动淹没在里面。
 *
 * <p>没有行尾（单行文本）时默认 LF。
 */
function detectEol(text: string): string {
  return text.includes('\r\n') ? '\r\n' : '\n'
}

/**
 * 把行拼回文本，<b>保持原有的行尾符</b>。
 *
 * @param lines 行数组
 * @param original 原始文本 —— 用来判断行尾风格
 */
export function joinLines(lines: string[], original: string): string {
  return lines.join(detectEol(original))
}

/**
 * 取第 n 行；越界返回空串。
 *
 * <p>本模块所有按下标访问的地方都用它 —— TypeScript 的
 * {@code noUncheckedIndexedAccess} 让 {@code lines[i]} 的类型是 {@code string | undefined}，
 * 而逐个加非空断言会掩盖真正的越界可能。集中收口更安全。
 */
function at(lines: string[], index: number): string {
  return lines[index] ?? ''
}

/**
 * 找到顶层键所在的行下标。
 *
 * @param lines 全部行
 * @param key 顶层键
 * @returns 行下标；找不到返回 -1
 */
export function findTopLevelKey(lines: string[], key: string): number {
  const prefix = key + ':'
  for (let i = 0; i < lines.length; i++) {
    if (at(lines, i).startsWith(prefix)) return i
  }
  return -1
}

/**
 * 读取顶层标量键的原始值文本。
 *
 * @returns 值文本；键不存在返回 null
 */
export function readTopLevelScalar(lines: string[], key: string): string | null {
  const index = findTopLevelKey(lines, key)
  if (index < 0) return null
  const line = at(lines, index)
  const colon = line.indexOf(':')
  return line.slice(colon + 1).trim()
}

/**
 * 替换顶层标量键的值。
 *
 * <p>只改那一行的值部分 —— 行首缩进、键名、注释都保留。
 *
 * @returns 新的完整文本；键不存在时原样返回
 */
export function replaceTopLevelScalar(text: string, key: string, value: string): string {
  const lines = splitLines(text)
  const index = findTopLevelKey(lines, key)
  if (index < 0) return text
  const line = at(lines, index)
  const colon = line.indexOf(':')
  const trailing = line.slice(colon + 1)
  // 行尾注释：保留它。
  const commentIndex = findCommentIndex(trailing)
  const comment = commentIndex >= 0 ? trailing.slice(commentIndex) : ''
  const rendered = value === '' ? '' : ` ${value}`
  lines[index] = line.slice(0, colon + 1) + rendered + comment
  return joinLines(lines, text)
}

/**
 * 替换顶层列表键（如 {@code identityKeys: [a, b]}）。
 *
 * <p>整体替换这一行 —— 列表本来就在一行里，没有可保留的行内结构。
 */
export function replaceTopLevelList(text: string, key: string, items: string[]): string {
  const lines = splitLines(text)
  const index = findTopLevelKey(lines, key)
  if (index < 0) return text
  const rendered = items.length === 0 ? '[]' : `[${items.join(', ')}]`
  lines[index] = `${key}: ${rendered}`
  return joinLines(lines, text)
}

/**
 * 找到顶层块列表的范围。
 *
 * <p>块列表指 {@code key:} 之后跟着一串 {@code - ...} 缩进项的结构。
 *
 * @param lines 全部行
 * @param key 顶层键
 * @returns 列表项所在的行范围；无列表返回 null
 */
export function findBlockList(lines: string[], key: string): BlockRange | null {
  const keyIndex = findTopLevelKey(lines, key)
  if (keyIndex < 0) return null
  let start = -1
  let end = -1
  for (let i = keyIndex + 1; i < lines.length; i++) {
    const line = at(lines, i)
    if (line.trim() === '') continue
    // 非缩进行 → 列表结束（下一个顶层键）。
    if (!/^\s/.test(line)) break
    if (/^\s*-\s/.test(line)) {
      if (start < 0) start = i
      end = i
    } else if (start >= 0) {
      // 列表项的续行（更深缩进）—— 归入当前项。
      end = i
    }
  }
  if (start < 0) return null
  return { start, end }
}

/**
 * 找一个<b>缩进块</b>的范围。
 *
 * <p>缩进块指：某一行之下，所有<b>缩进更深</b>的行。
 * 块在遇到第一个缩进不够深的行时结束。
 *
 * <h2>为什么需要它</h2>
 *
 * <p>「列表里的最后一项到哪里结束」这个问题，答案<b>不是</b>文件末尾。
 * 动作类型文件里 {@code request.properties} 的最后一项之后，
 * 紧跟着的是 {@code authorization:}、{@code effects:}……
 * 如果把最后一项的范围算到文件末尾，表单就会把后面整个文件
 * 当成这一项的内容显示出来 —— 用户看到的是一堆莫名其妙的 YAML。
 *
 * @param lines 全部行
 * @param blockStart 块起始行下标（含）
 * @returns 块的结束行下标（含）；块为空时返回 blockStart
 */
export function findIndentedBlockEnd(lines: string[], blockStart: number): number {
  const startLine = at(lines, blockStart)
  const baseIndent = startLine.match(/^\s*/)?.[0].length ?? 0
  let end = blockStart
  for (let i = blockStart + 1; i < lines.length; i++) {
    const line = at(lines, i)
    if (line.trim() === '') continue
    const indent = line.match(/^\s*/)?.[0].length ?? 0
    if (indent <= baseIndent) break
    end = i
  }
  return end
}

/**
 * 列出块列表里每一项的起止行。
 */
export function blockListItems(lines: string[], key: string): BlockRange[] {
  const range = findBlockList(lines, key)
  if (!range) return []
  const items: BlockRange[] = []
  let currentStart = -1
  for (let i = range.start; i <= range.end; i++) {
    const line = at(lines, i)
    if (line.trim() === '') continue
    if (/^\s*-\s/.test(line)) {
      if (currentStart >= 0) items.push({ start: currentStart, end: i - 1 })
      currentStart = i
    }
  }
  if (currentStart >= 0) items.push({ start: currentStart, end: range.end })
  return items
}

/**
 * 替换块列表里某一项的文本。
 *
 * @param index 项的下标（0 起始）
 * @param newText 新文本（多行用 \n 分隔）
 */
export function replaceBlockListItem(
  text: string,
  key: string,
  index: number,
  newText: string,
): string {
  const lines = splitLines(text)
  const items = blockListItems(lines, key)
  const item = items[index]
  if (!item) return text
  const replacement = newText.split(/\r?\n/)
  lines.splice(item.start, item.end - item.start + 1, ...replacement)
  return joinLines(lines, text)
}

/**
 * 删除块列表里某一项。
 */
export function removeBlockListItem(text: string, key: string, index: number): string {
  const lines = splitLines(text)
  const items = blockListItems(lines, key)
  const item = items[index]
  if (!item) return text
  lines.splice(item.start, item.end - item.start + 1)
  return joinLines(lines, text)
}

/**
 * 在块列表末尾追加一项。
 *
 * <p>新项的缩进与已有项对齐。
 */
export function appendBlockListItem(text: string, key: string, newText: string): string {
  const lines = splitLines(text)
  const items = blockListItems(lines, key)
  if (items.length === 0) {
    // 没有列表 —— 在键下面加。
    const keyIndex = findTopLevelKey(lines, key)
    if (keyIndex < 0) return text
    lines.splice(keyIndex + 1, 0, ...newText.split(/\r?\n/))
    return joinLines(lines, text)
  }
  const last = items[items.length - 1]
  if (!last) return text
  const indent = at(lines, last.start).match(/^\s*/)?.[0] ?? '  '
  const body = newText
    .split(/\r?\n/)
    .map((line, index) => (index === 0 ? line : indent + '  ' + line.trim()))
    .join('\n')
  lines.splice(last.end + 1, 0, ...body.split('\n'))
  return joinLines(lines, text)
}

/**
 * 解析 flow mapping —— {@code {name: x, type: y}}。
 *
 * <p><b>三种输入形态都要认</b>：
 * <ol>
 *   <li>{@code {name: x, type: y}} —— 纯 flow mapping；
 *   <li>{@code - {name: x, type: y}} —— 块列表项前缀（本体的属性表全是这种）；
 *   <li>多行折行的 flow mapping —— 属性表里换行写 description 是常见写法。
 * </ol>
 *
 * <p><b>为什么不能简单按逗号切</b>：值里可能有嵌套列表
 * （{@code enum: [CONTAINER, BULK]}）—— 按逗号切会把它切碎。
 * 所以切分时必须跟踪<b>括号深度</b>与引号状态。
 *
 * @returns 键值对；不是合法的 flow mapping 时返回 null
 */
export function parseFlowMapping(text: string): FlowEntry[] | null {
  const trimmed = text.trim()
  // 去掉块列表项前缀（- ）与它后面的空白。
  const withoutPrefix = trimmed.replace(/^-\s+/, '').trim()
  if (!withoutPrefix.startsWith('{') || !withoutPrefix.endsWith('}')) return null
  const inner = withoutPrefix.slice(1, -1)

  const entries: FlowEntry[] = []
  let current = ''
  let quote: string | null = null
  let depth = 0
  const parts: string[] = []

  for (let i = 0; i < inner.length; i++) {
    const char = inner[i]
    if (quote) {
      current += char
      if (char === quote && inner[i - 1] !== '\\') quote = null
      continue
    }
    if (char === '"' || char === "'") {
      quote = char
      current += char
      continue
    }
    if (char === '[' || char === '{') {
      depth++
      current += char
      continue
    }
    if (char === ']' || char === '}') {
      depth--
      current += char
      continue
    }
    // 只有在<b>顶层</b>的逗号才是分隔符 —— 嵌套里的逗号属于值。
    if (char === ',' && depth === 0) {
      parts.push(current)
      current = ''
      continue
    }
    current += char
  }
  if (current.trim() !== '') parts.push(current)

  for (const part of parts) {
    const trimmedPart = part.trim()
    if (trimmedPart === '') continue
    const colon = findKeyColon(trimmedPart)
    if (colon < 0) return null
    const key = trimmedPart.slice(0, colon).trim().replace(/^["']|["']$/g, '')
    const value = trimmedPart.slice(colon + 1).trim()
    entries.push({ key, value: unquote(value) })
  }
  return entries
}

/**
 * 找出键与值之间的冒号。
 *
 * <p>不能直接用 {@code indexOf(':')} —— 值里可能含冒号
 * （{@code description: 见 https://x}）。
 * 只认<b>顶层</b>的冒号：引号外、括号深度为 0 的那个。
 */
function findKeyColon(text: string): number {
  let quote: string | null = null
  let depth = 0
  for (let i = 0; i < text.length; i++) {
    const char = text[i]
    if (quote) {
      if (char === quote && text[i - 1] !== '\\') quote = null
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
    if (char === ':' && depth === 0) return i
  }
  return -1
}

/**
 * 渲染 flow mapping。
 *
 * <p>保持键的原有顺序 —— 只改动指定键的值，其余原样输出。
 *
 * <p><b>保留列表项前缀</b>：输入是 {@code - {name: x}} 时输出仍然是
 * {@code - {name: x}}。丢掉 {@code - } 会让这项从列表里"掉出去"——
 * 变成一个独立的映射，YAML 结构直接被改坏。
 */
export function renderFlowMapping(entries: FlowEntry[]): string {
  const body = entries
    .map((entry) => `${entry.key}: ${quoteIfNeeded(entry.value)}`)
    .join(', ')
  return `{${body}}`
}

/**
 * 取出 flow mapping 文本里的<b>行首前缀</b>（缩进 + 列表标记）。
 *
 * <p>形如 {@code "  - "} 或 {@code "  "}。没有前缀时返回空串。
 */
function flowPrefix(text: string): string {
  const match = text.match(/^(\s*(?:-\s+)?)/)
  return match?.[1] ?? ''
}

/**
 * 在 flow mapping 里改一个键的值。
 *
 * <p>键不存在时追加到末尾。
 *
 * <p><b>只改被编辑的那个值</b> —— 其它键的原文（含折行、引号、嵌套列表）
 * 一个字节都不动。整体重新渲染会把 {@code vessel_type} 那种
 * 换行写的 flow mapping 压成一行，等于顺手改掉了用户的排版。
 *
 * <p><b>保留行首前缀</b>（缩进与 {@code - } 列表标记）——
 * 见 {@link renderFlowMapping} 的说明。
 */
export function setFlowValue(text: string, key: string, value: string): string {
  const span = findFlowValueSpan(text, key)
  if (span) {
    // 只替换这个键的值 —— 其余内容原样保留。
    return text.slice(0, span.valueStart) + value + text.slice(span.valueEnd)
  }
  const entries = parseFlowMapping(text)
  if (!entries) return text
  entries.push({ key, value })
  return flowPrefix(text) + renderFlowMapping(entries)
}

/**
 * 一个 flow mapping 里的某个键的<b>值区间</b>。
 */
interface FlowValueSpan {
  /** 值起始下标（含）。 */
  valueStart: number
  /** 值结束下标（不含）。 */
  valueEnd: number
}

/**
 * 找出 flow mapping 里某个键的值在原文中的区间。
 *
 * <p>值区间<b>不含</b>键名、冒号与两侧空白，也不含行尾注释。
 *
 * @returns 区间；键不存在返回 null
 */
function findFlowValueSpan(text: string, key: string): FlowValueSpan | null {
  const trimmed = text.trim()
  const prefixMatch = trimmed.match(/^(-\s+)?/)
  const prefixLength = prefixMatch?.[0]?.length ?? 0
  const bodyStart = text.indexOf('{', prefixLength)
  if (bodyStart < 0) return null

  let quote: string | null = null
  let depth = 0
  // 当前正在看的顶层键。
  let currentKey: string | null = null
  let valueStart = -1

  for (let i = bodyStart + 1; i < text.length; i++) {
    const char = text[i] ?? ''

    if (quote) {
      if (char === quote && text[i - 1] !== '\\') quote = null
      continue
    }

    // 值的第一个非空白字符 —— 值从这里开始。
    // <b>必须在括号/引号分支之前判断</b>：值本身可能就是列表
    // （{@code enum: [A, B]}）或带引号的字符串 —— 那些字符就是值的起点。
    if (currentKey === key && valueStart < 0 && !/\s/.test(char) && char !== ':') {
      valueStart = i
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
      if (depth === 0 && currentKey === key && valueStart >= 0) {
        // 映射在值结束前就闭合了 —— 收尾。
        return { valueStart, valueEnd: trimEnd(text, valueStart, i) }
      }
      depth--
      continue
    }

    if (depth === 0 && char === ':' && currentKey === null) {
      // 顶层键的冒号 —— 键名是冒号前的那段。
      currentKey = text
        .slice(bodyStart + 1, i)
        .split(',')
        .pop()!
        .trim()
        .replace(/^["']|["']$/g, '')
      valueStart = -1
      continue
    }

    if (depth === 0 && char === ',') {
      if (currentKey === key && valueStart >= 0) {
        return { valueStart, valueEnd: trimEnd(text, valueStart, i) }
      }
      currentKey = null
      valueStart = -1
      continue
    }
  }
  return null
}

/**
 * 把值区间的尾部空白与注释去掉，返回有效结束下标。
 */
function trimEnd(text: string, start: number, limit: number): number {
  let end = limit
  while (end > start && /\s/.test(text[end - 1] ?? '')) end--
  // 行尾注释：{@code # 备注} —— 不属于值。
  const segment = text.slice(start, end)
  const commentIndex = findCommentIndex(segment)
  if (commentIndex >= 0) {
    let cut = start + commentIndex
    while (cut > start && /\s/.test(text[cut - 1] ?? '')) cut--
    end = cut
  }
  return end
}

/**
 * 从 flow mapping 里取一个键的值。
 */
export function getFlowValue(text: string, key: string): string | null {
  const entries = parseFlowMapping(text)
  if (!entries) return null
  return entries.find((entry) => entry.key === key)?.value ?? null
}

/**
 * 从 flow mapping 里删一个键。
 *
 * <p><b>只删那一个键</b> —— 连带删掉它后面的逗号与空白，
 * 其余键的原文（含折行）原样保留。
 */
export function removeFlowValue(text: string, key: string): string {
  const span = findFlowEntrySpan(text, key)
  if (!span) return text
  return text.slice(0, span.entryStart) + text.slice(span.entryEnd)
}

/**
 * flow mapping 里某个键的<b>整条目区间</b>（键名 + 冒号 + 值）。
 */
interface FlowEntrySpan {
  /** 条目起始下标（含）。 */
  entryStart: number
  /** 条目结束下标（不含）—— 已含其后逗号。 */
  entryEnd: number
}

/**
 * 找出 flow mapping 里某个键的整条目区间。
 *
 * <p>用于删除 —— 连同分隔逗号一起切掉。
 */
function findFlowEntrySpan(text: string, key: string): FlowEntrySpan | null {
  const valueSpan = findFlowValueSpan(text, key)
  if (!valueSpan) return null
  // 回退到键名起点 —— 从 bodyStart + 1 起找该键名。
  const bodyStart = text.indexOf('{')
  if (bodyStart < 0) return null
  const keyStart = text.lastIndexOf(key, valueSpan.valueStart)
  if (keyStart < bodyStart) return null
  // 条目结束 —— 值之后到下一个顶层逗号（或映射闭合）。
  let entryEnd = valueSpan.valueEnd
  for (let i = valueSpan.valueEnd; i < text.length; i++) {
    const char = text[i]
    if (char === ',') {
      entryEnd = i + 1
      // 连带吃掉后面的空白。
      while (entryEnd < text.length && /[ \t]/.test(text[entryEnd] ?? '')) entryEnd++
      break
    }
    if (char === '}') {
      entryEnd = i
      break
    }
  }
  return { entryStart: keyStart, entryEnd }
}

/** 去掉值外层的引号。 */
export function unquote(value: string): string {
  const trimmed = value.trim()
  if (trimmed.length >= 2) {
    const first = trimmed[0]
    const last = trimmed[trimmed.length - 1]
    if ((first === '"' && last === '"') || (first === "'" && last === "'")) {
      return trimmed.slice(1, -1)
    }
  }
  return trimmed
}

/**
 * 值需要引号时加引号。
 *
 * <p>含冒号、空格、逗号、井号、或以特殊字符开头时必须加 ——
 * 否则 YAML 会把它解析成别的东西。
 *
 * <p><b>列表值例外</b>：{@code [A, B]} 加引号后会变成<b>字符串</b>而不是列表 ——
 * 那会让 YAML 结构悄悄变掉。所以列表原样输出。
 */
export function quoteIfNeeded(value: string): string {
  if (value === '') return '""'
  // 列表 / 映射 —— 原样输出，加引号会改变它的类型。
  if (/^\[.*\]$/.test(value) || /^\{.*\}$/.test(value)) return value
  if (/^[\s>|*&!%@`{}[\],#?-]/.test(value) || /: /.test(value) || / #/.test(value)) {
    return `"${value.replace(/"/g, '\\"')}"`
  }
  return value
}

/**
 * 找出值文本里行尾注释的起始位置。
 *
 * <p>引号内的 {@code #} 不算注释。
 */
function findCommentIndex(text: string): number {
  let quote: string | null = null
  for (let i = 0; i < text.length; i++) {
    const char = text[i]
    if (quote) {
      if (char === quote && text[i - 1] !== '\\') quote = null
      continue
    }
    if (char === '"' || char === "'") {
      quote = char
      continue
    }
    if (char === '#' && (i === 0 || /\s/.test(text[i - 1] ?? ' '))) {
      return i
    }
  }
  return -1
}
