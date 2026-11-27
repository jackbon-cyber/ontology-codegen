# MDM 对象类型表扩展变更单

| 项 | 内容 |
|---|---|
| **变更类型** | 新增对象类型 |
| **申请对象** | 《平台架构设计方案.md》§9.2 MDM｜统一主数据与实体中心 → 对象类型（边检首批，已回写为 14 类） |
| **申请人** | 本体驱动代码生成平台项目组 |
| **申请日期** | 2026-11-04 |
| **关联变更** | OpenSpec change `add-ontology-driven-codegen` |

## 1. 扩展内容

新增第 14 个对象类型：

| object_type_id | 中文名 | 域 | 身份键 |
|---|---|---|---|
| `otp_disposal_task` | 处置任务 | 港口边检 | `task_code` |

### 关系白名单

| link | target | 说明 |
|---|---|---|
| `DERIVED_FROM_ORDER` | `otp_control_order` | 处置任务源自布控指令 |
| `ASSIGNED_TO` | `otp_person` | 处置任务指派给责任人 |

## 2. 扩展理由

处置任务与查验任务**语义不同、生命周期不同**，不能合并建模：

| 维度 | `otp_inspection_task`（查验任务） | `otp_disposal_task`（处置任务） |
|---|---|---|
| 业务语义 | 核查货物/证件是否符合申报 | 处置已命中的布控对象 |
| 生命周期 | 受理 → 核查 → 归档（3 态） | 待处置 → 处置中 → 待复核 → 已关闭（4 态） |
| 触发时机 | 研判模型命中布控后生成 | 核查结论 = HIT 后生成 |
| 终态产出 | `otp.task.completed` | 布控指令状态推进 |

`otp_event`（派生型）无法承载有独立生命周期的处置任务——它没有自己的状态机，也没有独立的责任人指派。

## 3. 身份键选择

**`task_code`**，与 `otp_inspection_task` 保持一致。

理由：任务类统一命名规范，便于按 `task_code` 检索。两者靠 `task_type` 区分——本扩展类的 `task_type` 固定为 `DISPOSAL`。

## 4. 与既有类型的区别与替代方案

源文档 §21.3.2 的 `otp.task.created` 任务类型枚举本就含 `DISPOSAL` 值，§13.3 第 ⑥ 段的表述也是「更新 DisposalTask」。这构成一个**替代方案**：不新增对象类型，改为在 `otp_inspection_task` 上用 `task_type=DISPOSAL` 区分，复用同一张表。

| 方案 | 优点 | 缺点 |
|---|---|---|
| **A. 独立类 `otp_disposal_task`（本申请）** | 状态机独立（4 态 vs 3 态）、权限可独立授权、字段可独立扩展 | 需扩展 MDM 表；两表结构有重叠 |
| B. 复用 `otp_inspection_task` + `task_type` | 不改 MDM 表 | 状态机混杂（查验 3 态 + 处置 4 态 塞进一个 `status` 枚举）；权限粒度无法区分；`evidence_refs` 等字段对处置任务无意义 |

**选定方案 A。** 方案 B 的状态机混杂会在后续扩展时持续付出代价，而 A 的改造成本可控（若日后倾向合并，删除 1 个对象类型 + 3 个 Action 即可）。

## 5. 需回写位置

| 位置 | 改动 |
|---|---|
| §9.2 对象类型表 | 由 13 类增至 **14 类**，新增 `otp_disposal_task` 行 |
| §9.2 关系白名单 | `otp_disposal_task` 行补 `DERIVED_FROM_ORDER`→`otp_control_order`、`ASSIGNED_TO`→`otp_person` |

## 6. 影响面

| 受影响项 | 说明 |
|---|---|
| MDM 实体匹配规则 | 新类型需配置 `identity_match_rule`（identity_keys = `task_code`） |
| Schema Registry | 需注册 `otp_disposal_task` 的 schema |
| EventHub 事件目录 | 新增 `disposal.task.created`（见 `docs/event-change-requests.md`） |
| 唯一键约束 | 沿用 §9.2 约束：唯一键含 `tenant_id` + `source_system` + `source_record_id` + 有效期 |
| BORDER 边检业务属性包 | §10.3 的档案类型定义需为处置任务补页面视图配置（阶段 1 暂不实现前端，记入待办） |

## 7. 验收

- [x] 源文档 §9.2 对象类型表已更新为 14 类
- [x] `otp_disposal_task` 的关系白名单列已补齐
- [x] `ontology/_reference/mdm-object-types.yaml` 的记录数与源文档表格行数一致（14 条）
- [x] 本体中 `otp_disposal_task` 标 `extension: true` 且 `extensionRef` 指向本文件
- [x] 本体校验零错误（`mvn clean test` 全绿：core 189 / generator 129 / app 45）
