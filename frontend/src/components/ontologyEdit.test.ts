/**
 * 本体批量编辑工具的<b>回归测试</b>。
 *
 * <h2>为什么这些函数需要钉死</h2>
 *
 * <p>它们做的是<b>纯文本手术</b> —— 在本体 YAML 上定点改写。
 * 这类操作最容易出的错是「改是改了，但把别的东西也弄坏了」：
 * 注释没了、列表标记掉了、跨行的权限列表被压平、
 * 或者在一个角色里删掉了另一个角色的权限。
 *
 * <p>本体的文件里全是领域知识的注释 —— 悄悄弄坏一处，比拒绝保存更糟。
 */
import { describe, expect, it } from 'vitest'
import {
  addRolePermission,
  buildActionTypeYaml,
  buildObjectTypeYaml,
  declareInDescriptor,
  defaultUpdateValue,
  idToFileName,
  readAllowRoles,
  readElementId,
  removeRolePermission,
  undeclareFromDescriptor,
  writablePropertyNames,
} from './ontologyEdit'

/** 真实的 ontology.yaml 形状。 */
const DESCRIPTOR = `# 本体清单 —— 声明这个领域里有哪些要素。
id: otp-border-inspection
version: 1.0.0
domain: 港口边检

properties:
  - shared.yaml

objectTypes:
  - vessel.yaml
  - person.yaml

actionTypes:
  - close-control-order.yaml
  - mark-order-disposed.yaml

roles: roles.yaml
`

/** 真实的 roles.yaml 形状 —— 权限列表是跨行的 flow 列表。 */
const ROLES = `# 角色定义
roles:
  - id: admin
    name: 管理员
    iamRole: admin
    permissions: ["*"]

  - id: duty_officer
    name: 值班员
    iamRole: duty_officer
    permissions: [read:*, execute:createInspectionTask, execute:assignInspectionTask,
                   write:otp_inspection_task]

  - id: commander
    name: 指挥员
    iamRole: commander
    permissions: [read:*, execute:closeControlOrder, write:otp_disposal_task]
`

describe('declareInDescriptor', () => {
  it('把新声明接在列表最后一项之后', () => {
    const result = declareInDescriptor(DESCRIPTOR, 'actionTypes', 'suspend-vessel.yaml')
    expect(result).toContain('  - mark-order-disposed.yaml\n  - suspend-vessel.yaml')
  })

  it('不影响其它列表 —— 对象类型列表原样保留', () => {
    const result = declareInDescriptor(DESCRIPTOR, 'actionTypes', 'suspend-vessel.yaml')
    expect(result).toContain('  - vessel.yaml\n  - person.yaml')
  })

  it('保留文件里的注释 —— 重新序列化会抹掉它', () => {
    const result = declareInDescriptor(DESCRIPTOR, 'actionTypes', 'suspend-vessel.yaml')
    expect(result).toContain('# 本体清单 —— 声明这个领域里有哪些要素。')
  })

  it('保留原有声明的顺序', () => {
    const result = declareInDescriptor(DESCRIPTOR, 'actionTypes', 'suspend-vessel.yaml')
    const order = result.indexOf('close-control-order.yaml')
    expect(order).toBeGreaterThan(-1)
    expect(order).toBeLessThan(result.indexOf('mark-order-disposed.yaml'))
  })

  it('键不存在时原样返回 —— 不猜', () => {
    expect(declareInDescriptor(DESCRIPTOR, 'linkTypes', 'x.yaml')).toBe(DESCRIPTOR)
  })
})

describe('undeclareFromDescriptor', () => {
  it('撤掉指定的声明', () => {
    const result = undeclareFromDescriptor(DESCRIPTOR, 'actionTypes', 'mark-order-disposed.yaml')
    expect(result).not.toContain('mark-order-disposed.yaml')
    expect(result).toContain('close-control-order.yaml')
  })

  it('撤声明后其余内容原样保留', () => {
    const result = undeclareFromDescriptor(DESCRIPTOR, 'actionTypes', 'mark-order-disposed.yaml')
    expect(result).toContain('# 本体清单 —— 声明这个领域里有哪些要素。')
    expect(result).toContain('  - vessel.yaml')
  })

  it('声明不存在时原样返回', () => {
    expect(undeclareFromDescriptor(DESCRIPTOR, 'actionTypes', 'nope.yaml')).toBe(DESCRIPTOR)
  })
})

describe('addRolePermission', () => {
  it('给角色加权限 —— 插在闭合方括号之前', () => {
    const result = addRolePermission(ROLES, 'duty_officer', 'execute:suspendVessel')
    expect(result).toContain('execute:suspendVessel')
  })

  it('跨行的权限列表被压成一行不会丢权限', () => {
    const result = addRolePermission(ROLES, 'duty_officer', 'execute:suspendVessel')
    // 原有权限一个都不能少。
    expect(result).toContain('execute:createInspectionTask')
    expect(result).toContain('execute:assignInspectionTask')
    expect(result).toContain('write:otp_inspection_task')
  })

  it('只改目标角色 —— 别的角色的权限不受影响', () => {
    const result = addRolePermission(ROLES, 'duty_officer', 'execute:suspendVessel')
    // commander 那一段应当原样。
    const commanderBlock = result.slice(result.indexOf('- id: commander'))
    expect(commanderBlock).not.toContain('execute:suspendVessel')
    expect(commanderBlock).toContain('execute:closeControlOrder')
  })

  it('权限已存在时原样返回 —— 不重复添加', () => {
    const result = addRolePermission(ROLES, 'duty_officer', 'execute:createInspectionTask')
    expect(result).toBe(ROLES)
  })

  it('角色不存在时原样返回 —— 不猜', () => {
    expect(addRolePermission(ROLES, 'nobody', 'execute:x')).toBe(ROLES)
  })

  it('admin 的通配权限不受影响', () => {
    const result = addRolePermission(ROLES, 'duty_officer', 'execute:suspendVessel')
    expect(result).toContain('permissions: ["*"]')
  })

  it('冒号后必须有空格 —— 写成 permissions:[...] 会让 YAML 解析失败', () => {
    const result = addRolePermission(ROLES, 'duty_officer', 'execute:suspendVessel')
    expect(result).toContain('permissions: [')
    expect(result).not.toContain('permissions:[')
  })

  it('加权限后列表仍然闭合 —— 方括号成对', () => {
    const result = addRolePermission(ROLES, 'duty_officer', 'execute:suspendVessel')
    const block = result.slice(result.indexOf('- id: duty_officer'), result.indexOf('- id: inspector'))
    const opens = (block.match(/\[/g) ?? []).length
    const closes = (block.match(/\]/g) ?? []).length
    expect(opens).toBe(closes)
  })
})

describe('removeRolePermission', () => {
  it('移除角色的某条权限', () => {
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    expect(result).not.toContain('execute:assignInspectionTask')
    expect(result).toContain('execute:createInspectionTask')
  })

  it('只动目标角色 —— commander 的同名权限不受影响', () => {
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    const commanderBlock = result.slice(result.indexOf('- id: commander'))
    expect(commanderBlock).toContain('execute:closeControlOrder')
  })

  it('权限不存在时原样返回', () => {
    expect(removeRolePermission(ROLES, 'duty_officer', 'execute:nothing')).toBe(ROLES)
  })

  it('删掉最后一条权限后不留悬空逗号 —— 否则 YAML 解析会失败', () => {
    // 把 write:otp_inspection_task 换成待删的权限，删完它就是最后一条。
    const withLast = ROLES.replace('write:otp_inspection_task]', 'execute:probeX]')
    const result = removeRolePermission(withLast, 'duty_officer', 'execute:probeX')
    expect(result).not.toContain(', ]')
    // 前面的权限不能丢。
    expect(result).toContain('execute:createInspectionTask')
    expect(result).toContain('execute:assignInspectionTask')
  })

  it('删掉中间一条权限后列表仍然合法', () => {
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    expect(result).not.toContain(', ]')
    expect(result).toContain('execute:createInspectionTask')
    expect(result).toContain('write:otp_inspection_task')
  })

  it('删完后剩下的权限一个都不丢', () => {
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    expect(result).toContain('read:*')
    expect(result).toContain('execute:createInspectionTask')
    expect(result).toContain('write:otp_inspection_task')
  })

  it('冒号后必须有空格 —— 写成 permissions:[...] 会让 YAML 解析失败', () => {
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    expect(result).toContain('permissions: [')
    expect(result).not.toContain('permissions:[')
  })

  it('删完后列表仍然闭合 —— 方括号成对', () => {
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    const block = result.slice(result.indexOf('- id: duty_officer'), result.indexOf('- id: inspector'))
    const opens = (block.match(/\[/g) ?? []).length
    const closes = (block.match(/\]/g) ?? []).length
    expect(opens).toBe(closes)
  })

  it('折行结构被保留 —— 缩进不塌掉', () => {
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    const block = result.slice(result.indexOf('- id: duty_officer'), result.indexOf('- id: inspector'))
    // 续行仍应有自己的缩进，而不是顶格。
    expect(block).toMatch(/\n\s+write:otp_inspection_task/)
  })

  it('加再删 → 逐字节回到原样 —— 往返必须无损', () => {
    const added = addRolePermission(ROLES, 'duty_officer', 'execute:probeX')
    const removed = removeRolePermission(added, 'duty_officer', 'execute:probeX')
    expect(removed).toBe(ROLES)
  })

  it('删再加 → 权限集合相同 —— 顺序可能变，内容不能少', () => {
    const removed = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    const added = addRolePermission(removed, 'duty_officer', 'execute:assignInspectionTask')
    // 权限集合一致。
    for (const expected of ['read:*', 'execute:createInspectionTask', 'execute:assignInspectionTask', 'write:otp_inspection_task']) {
      expect(added).toContain(expected)
    }
    // <b>而且没有重复项</b> —— 加回去不能变成两遍。
    const occurrences = added.split('execute:assignInspectionTask').length - 1
    expect(occurrences).toBe(1)
  })

  it('含冒号的权限项不被切碎 —— write:otp_inspection_task 不是一个整体?', () => {
    // <b>这是本模块最初的 bug</b>：按冒号切分会把
    // 「write:otp_inspection_task」切成两半，写回后变成
    // 「write:execute:createInspectionTask, otp_inspection_task」。
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    expect(result).toContain('write:otp_inspection_task')
    expect(result).not.toContain('write:execute')
  })

  it('逗号分隔的权限项一个都不少', () => {
    const result = removeRolePermission(ROLES, 'duty_officer', 'execute:assignInspectionTask')
    for (const expected of ['read:*', 'execute:createInspectionTask', 'write:otp_inspection_task']) {
      expect(result).toContain(expected)
    }
  })
})

describe('buildActionTypeYaml', () => {
  const yaml = buildActionTypeYaml({
    id: 'suspendVessel',
    name: '暂停船舶查验',
    target: 'otp_vessel',
    targetKey: 'vessel_id',
    riskLevel: 'R3',
    allowRole: 'commander',
    summary: '暂停某船舶的查验流程。',
    updates: [{ property: 'status', value: 'SUSPENDED' }],
  })

  it('生成的 YAML 含关键字段', () => {
    expect(yaml).toContain('id: suspendVessel')
    expect(yaml).toContain('name: 暂停船舶查验')
    expect(yaml).toContain('target: otp_vessel')
    expect(yaml).toContain('riskLevel: R3')
  })

  it('R3 动作自动要求审批 —— 风险闸门不能靠人记得填', () => {
    expect(yaml).toContain('requireApproval: true')
  })

  it('R1 动作不要求审批', () => {
    const r1 = buildActionTypeYaml({
      id: 'touchVessel',
      name: '触碰',
      target: 'otp_vessel',
      targetKey: 'vessel_id',
      riskLevel: 'R1',
      allowRole: 'duty_officer',
      summary: 'x',
      updates: [],
    })
    expect(r1).toContain('requireApproval: false')
  })

  it('allow 列表与选中的角色一致', () => {
    expect(yaml).toContain('allow: [commander]')
  })

  it('副作用写的是传入的属性 —— 不写死字段名', () => {
    // <b>这是本模块最初的 bug</b>：模板写死 `status: {const: ACTIVE}`，
    // 换个目标对象（如 otp_vessel 根本没有 status）就必然校验失败，
    // 而批量提交是原子的 —— 一次错就是全错。
    expect(yaml).toContain('set:')
    expect(yaml).toContain('status: {const: SUSPENDED}')
    expect(yaml).not.toContain('ACTIVE')
  })

  it('update 块声明了目标对象 —— 加载器要求 update 必须有 object', () => {
    expect(yaml).toContain('  update:')
    expect(yaml).toContain('    object: otp_vessel')
  })

  it('没有属性要写时不生成空的 update 块', () => {
    // 空的 `update: {}` 会被加载器当成「声明了副作用却没写 object」—— 结构错误。
    const none = buildActionTypeYaml({
      id: 'touchVessel',
      name: '触碰',
      target: 'otp_vessel',
      targetKey: 'vessel_id',
      riskLevel: 'R1',
      allowRole: 'duty_officer',
      summary: 'x',
      updates: [],
    })
    expect(none).not.toContain('update:')
    expect(none).toContain('  create: []')
  })

  it('多处属性写入都在 set 里 —— 一个都不能少', () => {
    const multi = buildActionTypeYaml({
      id: 'closeControlOrder',
      name: '解除布控',
      target: 'otp_control_order',
      targetKey: 'order_code',
      riskLevel: 'R3',
      allowRole: 'commander',
      summary: 'x',
      updates: [
        { property: 'status', value: 'CLOSED' },
        { property: 'release_reason', value: 'MANUAL' },
      ],
    })
    expect(multi).toContain('status: {const: CLOSED}')
    expect(multi).toContain('release_reason: {const: MANUAL}')
  })
})

describe('writablePropertyNames', () => {
  it('身份键不可写 —— 改了它就换了对象身份', () => {
    const names = writablePropertyNames([
      { name: 'vessel_id', required: true, identityKey: true, enumValues: [] },
      { name: 'status', required: true, identityKey: false, enumValues: ['ACTIVE'] },
    ])
    expect(names).toEqual(['status'])
  })

  it('共享属性不可写 —— 它们由框架维护', () => {
    const names = writablePropertyNames([
      { name: 'created_at', required: true, identityKey: false, enumValues: [] },
      { name: 'updated_at', required: true, identityKey: false, enumValues: [] },
      { name: 'object_version', required: true, identityKey: false, enumValues: [] },
    ])
    expect(names).toEqual([])
  })

  it('普通领域属性可写 —— 保持声明顺序', () => {
    const names = writablePropertyNames([
      { name: 'status', required: true, identityKey: false, enumValues: ['ACTIVE'] },
      { name: 'conclusion', required: false, identityKey: false, enumValues: [] },
    ])
    expect(names).toEqual(['status', 'conclusion'])
  })
})

describe('defaultUpdateValue', () => {
  it('优先取本体声明的默认值', () => {
    expect(defaultUpdateValue({ enumValues: ['A', 'B'], defaultValue: 'B' })).toBe('B')
  })

  it('没有默认值时取枚举的第一个取值', () => {
    expect(defaultUpdateValue({ enumValues: ['A', 'B'], defaultValue: null })).toBe('A')
  })

  it('既无默认值也无枚举时留空 —— 让使用者自己填', () => {
    expect(defaultUpdateValue({ enumValues: [], defaultValue: null })).toBe('')
  })
})

describe('buildObjectTypeYaml', () => {
  const yaml = buildObjectTypeYaml({
    id: 'otp_vessel',
    name: '船舶',
    domain: '港口边检',
    identityKey: 'vessel_id',
    readRoles: ['duty_officer', 'admin'],
    writeRoles: ['admin'],
    description: '边检对象船舶。',
  })

  it('生成的 YAML 含关键字段', () => {
    expect(yaml).toContain('id: otp_vessel')
    expect(yaml).toContain('identityKeys: [vessel_id]')
    expect(yaml).toContain('read: [duty_officer, admin]')
    expect(yaml).toContain('write: [admin]')
  })
})

describe('readElementId / readAllowRoles / idToFileName', () => {
  it('能读出元素 id', () => {
    expect(readElementId('id: closeControlOrder\nname: 解除布控\n')).toBe('closeControlOrder')
  })

  it('没有 id 时返回空串', () => {
    expect(readElementId('name: 无\n')).toBe('')
  })

  it('能读出 allow 角色列表', () => {
    expect(readAllowRoles('authorization:\n  allow: [commander, admin]\n')).toEqual([
      'commander',
      'admin',
    ])
  })

  it('没有 allow 时返回空数组', () => {
    expect(readAllowRoles('authorization:\n  deny: []\n')).toEqual([])
  })

  it('驼峰 id 转短横线文件名', () => {
    expect(idToFileName('suspendVessel')).toBe('suspend-vessel')
  })

  it('下划线 id 也转成短横线', () => {
    expect(idToFileName('otp_vessel')).toBe('otp-vessel')
  })
})
