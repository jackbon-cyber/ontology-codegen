/**
 * YAML 局部编辑的<b>回归测试</b>。
 *
 * <p>这些函数是纯文本操作 —— 容易在改动后悄悄坏掉
 * （丢掉列表标记、把折行压平、把枚举列表变成字符串）。
 * 所以每条规则都钉一个用例。
 */
import { describe, expect, it } from 'vitest'
import {
  appendBlockListItem,
  findIndentedBlockEnd,
  getFlowValue,
  parseFlowMapping,
  removeFlowValue,
  removeBlockListItem,
  replaceBlockListItem,
  replaceTopLevelList,
  setFlowValue,
  splitLines,
} from './yamlEdit'

/** 解除布控动作 —— 真实的形状：入参列表之后还跟着另外三个顶层块。 */
const CLOSE_ORDER = `id: closeControlOrder
name: 解除布控
target: otp_control_order
targetKey: order_code
riskLevel: R3
summary: >
  不可逆动作 —— 解除布控须人工审批后执行（R3 闸门：直调一律拒绝）。
request:
  properties:
    - {name: order_code, type: string, required: true, description: 布控指令编号}
    - {name: reason, type: string, required: true, description: 解除原因}
authorization:
  allow: [commander]
  deny: []
  requireApproval: true
effects:
  update:
    object: otp_control_order
    set:
      status: {const: RELEASED}
audit:
  logFields: [order_code, reason]
`

/** 船舶对象类型的属性表 —— 真实的形状。 */
const VESSEL = `id: otp_vessel
name: 船舶
domain: 港口边检
identityKeys: [vessel_id]
description: >
  边检对象船舶。承载布控命中判定所需的时间序列与静态属性。
# 主数据：船舶信息来自 MDM，本域只读。直写仅留给 admin（系统配置操作）。
permissions:
  read: [duty_officer, inspector, commander, admin]
  write: [admin]
properties:
  - {name: vessel_id, type: string, required: true, description: 船舶 MMSI/呼号}
  - {name: vessel_name, type: string, required: false, description: 船名}
  - {name: vessel_type, type: string, required: false,
     enum: [CONTAINER, BULK, TANKER, RO_RO, PASSENGER, OTHER], description: 船型}
  - {name: flag, type: string, required: false, description: 船旗}
`

describe('parseFlowMapping', () => {
  it('认得带列表标记前缀的项', () => {
    const entries = parseFlowMapping('  - {name: vessel_id, type: string}')
    expect(entries).not.toBeNull()
    expect(entries?.map((e) => e.key)).toEqual(['name', 'type'])
    expect(getFlowValue('  - {name: vessel_id, type: string}', 'name')).toBe('vessel_id')
  })

  it('不把嵌套列表里的逗号当分隔符', () => {
    const text = '  - {name: vessel_type, type: string, enum: [A, B, C]}'
    const entries = parseFlowMapping(text)
    expect(entries?.find((e) => e.key === 'enum')?.value).toBe('[A, B, C]')
  })

  it('认得折行的 flow mapping', () => {
    const text =
      '  - {name: vessel_type, type: string, required: false,\n     enum: [A, B], description: 船型}'
    expect(getFlowValue(text, 'enum')).toBe('[A, B]')
    expect(getFlowValue(text, 'description')).toBe('船型')
  })
})

describe('setFlowValue', () => {
  it('只改被编辑的那个值', () => {
    const text = '  - {name: vessel_id, type: string, required: true}'
    const result = setFlowValue(text, 'name', 'vessel_code')
    expect(result).toBe('  - {name: vessel_code, type: string, required: true}')
  })

  it('保留列表标记', () => {
    const text = '  - {name: vessel_id, type: string}'
    expect(setFlowValue(text, 'type', 'integer')).toContain('- {')
  })

  it('不压平折行的其它键', () => {
    const text =
      '  - {name: vessel_type, type: string, required: false,\n     enum: [A, B], description: 船型}'
    const result = setFlowValue(text, 'name', 'ship_type')
    expect(result).toContain('\n     enum: [A, B]')
    expect(result).toContain('name: ship_type')
  })

  it('改值不会破坏枚举列表的类型', () => {
    const text = '  - {name: x, enum: [A, B]}'
    const result = setFlowValue(text, 'enum', '[A, B, C]')
    expect(result).toContain('enum: [A, B, C]')
    expect(result).not.toContain('"')
  })
})

describe('removeFlowValue', () => {
  it('删掉目标键与它的分隔逗号', () => {
    const text = '  - {name: vessel_id, type: string, required: true}'
    const result = removeFlowValue(text, 'type')
    expect(result).not.toContain('type')
    expect(result).toContain('name: vessel_id')
    expect(result).toContain('required: true')
  })
})

describe('replaceTopLevelList', () => {
  it('整体替换身份键列表', () => {
    const result = replaceTopLevelList(VESSEL, 'identityKeys', ['vessel_id', 'imo_number'])
    expect(result).toContain('identityKeys: [vessel_id, imo_number]')
  })
})

describe('行尾符', () => {
  it('编辑后保持 CRLF —— 否则整个文件会变成一次全文件改动', () => {
    const crlf = VESSEL.replace(/\n/g, '\r\n')
    const lines = splitLines(crlf)
    const updated = setFlowValue(lines.slice(12, 13).join('\n'), 'name', 'vessel_code')
    const result = replaceBlockListItem(crlf, 'properties', 1, updated)
    expect(result).toContain('vessel_code')
    // 一个 CRLF 都不许丢，也不许混进 LF。
    expect(result.replace(/\r\n/g, '')).not.toContain('\n')
  })

  it('原本是 LF 的文件不会被改成 CRLF', () => {
    const result = replaceTopLevelList(VESSEL, 'identityKeys', ['vessel_id'])
    expect(result).not.toContain('\r')
  })
})

/** 提交查验结论 —— 有<b>两个</b>分支，每个分支内部还有嵌套列表。 */
const SUBMIT_RESULT = `id: submitInspectionResult
name: 提交查验结论
outcome:
  field: request.result
  outcomes:
    - when: {equals: HIT}
      then:
        pendingActions:
          - action: createDisposalTask
            params: {task_code: {from: target.task_code}}
        requiredApproval:
          - action: closeControlOrder
            params: {order_code: {from: target.source_order_code}}
        events:
          - {type: otp.task.completed,
             payload: {taskId: {from: target.task_code}, result: {const: HIT}}}
    - when: {equals: MISS}
      then:
        pendingActions: []
        requiredApproval: []
        events:
          - {type: otp.task.completed,
             payload: {taskId: {from: target.task_code}, result: {const: MISS}}}
audit:
  logFields: [task_code, result]
`

describe('findIndentedBlockEnd', () => {
  it('块在遇到缩进不够深的行时结束 —— 不是到文件末尾', () => {
    const lines = splitLines(CLOSE_ORDER)
    const propertiesIndex = lines.findIndex((line) => line.trim() === 'properties:')
    const end = findIndentedBlockEnd(lines, propertiesIndex)

    // 块的最后一行是最后一个入参，不是文件末尾。
    expect(lines[end]).toContain('解除原因')
    expect(lines[end]).not.toContain('authorization')
  })

  it('入参列表的最后一项不会吞掉后面的顶层块', () => {
    const lines = splitLines(CLOSE_ORDER)
    const propertiesIndex = lines.findIndex((line) => line.trim() === 'properties:')
    const end = findIndentedBlockEnd(lines, propertiesIndex)
    const lastItem = lines.slice(propertiesIndex + 1, end + 1).join('\n')

    expect(lastItem).toContain('解除原因')
    expect(lastItem).not.toContain('authorization')
    expect(lastItem).not.toContain('logFields')
  })
})

describe('分支识别', () => {
  it('只把同层的列表项算作分支 —— 嵌套的 events/pendingActions 不算', () => {
    const lines = splitLines(SUBMIT_RESULT)
    const outcomesIndex = lines.findIndex((line) => line.trim().startsWith('outcomes:'))
    const listEnd = findIndentedBlockEnd(lines, outcomesIndex)
    const itemIndent = (lines[outcomesIndex + 1] ?? '').match(/^\s*/)?.[0].length ?? 0

    const branches: string[] = []
    let currentStart = -1
    for (let i = outcomesIndex + 1; i <= listEnd; i++) {
      const line = lines[i] ?? ''
      const indent = line.match(/^\s*/)?.[0].length ?? 0
      if (indent !== itemIndent) continue
      if (/^-\s/.test(line.trim())) {
        if (currentStart >= 0) branches.push(lines.slice(currentStart, i).join('\n'))
        currentStart = i
      }
    }
    if (currentStart >= 0) branches.push(lines.slice(currentStart, listEnd + 1).join('\n'))

    // 两个分支 —— 不是把 events/pendingActions 里的项也算进来。
    expect(branches).toHaveLength(2)
    expect(branches[0]).toContain('equals: HIT')
    expect(branches[1]).toContain('equals: MISS')
  })
})

describe('块列表项操作', () => {
  it('替换属性项时保留列表标记与缩进', () => {
    const lines = splitLines(VESSEL)
    // vessel_name 是第 2 项（0 起始）—— 第 12 行。
    const updated = setFlowValue(
      lines.slice(12, 13).join('\n'),
      'name',
      'vessel_code',
    )
    const result = replaceBlockListItem(VESSEL, 'properties', 1, updated)
    expect(result).toContain('  - {name: vessel_code,')
    expect(result).toContain('  - {name: vessel_id,')
  })

  it('删除属性项只动那一项', () => {
    const result = removeBlockListItem(VESSEL, 'properties', 1)
    expect(result).not.toContain('vessel_name')
    expect(result).toContain('vessel_id')
    expect(result).toContain('vessel_type')
  })

  it('追加属性项时与已有项对齐', () => {
    const result = appendBlockListItem(VESSEL, 'properties', '  - {name: extra, type: string}')
    expect(result).toContain('  - {name: extra, type: string}')
  })

  it('整轮编辑后注释与折行都还在', () => {
    // 改属性名 → 删一项 —— 走完一轮，注释与折行必须原样。
    const lines = splitLines(VESSEL)
    // vessel_type 是第 3 项（0 起始），占两行 —— 第 13、14 行。
    const item = lines.slice(13, 15).join('\n')
    const renamed = setFlowValue(item, 'name', 'ship_type')
    let text = replaceBlockListItem(VESSEL, 'properties', 2, renamed)
    // 删掉第 4 项（flag）—— 列表项的边界不能被前一项的折行带偏。
    text = removeBlockListItem(text, 'properties', 3)

    expect(text).toContain('# 主数据：船舶信息来自 MDM，本域只读。')
    expect(text).toContain('  - {name: ship_type, type: string, required: false,')
    expect(text).toContain('     enum: [CONTAINER, BULK, TANKER, RO_RO, PASSENGER, OTHER], description: 船型}')
    // 未被编辑的属性原样保留。
    expect(text).toContain('  - {name: vessel_id,')
    expect(text).toContain('  - {name: vessel_name,')
    // 被删的那一项确实没了。
    expect(text).not.toContain('船旗')
  })
})
