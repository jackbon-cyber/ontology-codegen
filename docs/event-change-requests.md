# EventHub 事件变更申请单

> 本文件由 `EventChangeRequestGenerator` 自动生成，内容来自冻结参考事件目录的
> `pendingAddition`（待新增申请区）与本体的产出事件声明。
>
> 申请区的事件类型**尚未获批** —— 它们能通过一致性校验，但须经 EventHub 变更评审
> 方可进入冻结目录（`frozen` 区）。

- 本体：otp-border-inspection（1.0.0）
- 本域产品：BORDER
- 申请事件数：4

## 申请事件清单

### 1. otp.task.created

- 事件类型（eventType）：otp.task.created
- 拟定生产方（proposedProducer）：BORDER
- 拟定消费者（proposedConsumers）：RISK处置反馈、BORDER轻量统计
- 申请理由（reason）：

  源文档 §8.5 流程与 §13.3 时序均出现 otp.task.created，但 §23.3.7 冻结表只有合并型 otp.task.changed；本闭环需要区分任务的创建事件以支撑工作台待办触发。

### 2. otp.task.assigned

- 事件类型（eventType）：otp.task.assigned
- 拟定生产方（proposedProducer）：BORDER
- 拟定消费者（proposedConsumers）：BORDER轻量统计
- 申请理由（reason）：

  源文档 §8.5 指派环节需要独立事件以记录警力分配；合并型 otp.task.changed 无法区分「指派」与「状态变更」。

### 3. otp.task.completed

- 事件类型（eventType）：otp.task.completed
- 拟定生产方（proposedProducer）：BORDER
- 拟定消费者（proposedConsumers）：RISK处置反馈、BORDER轻量统计
- 申请理由（reason）：

  源文档 §13.3 第 ⑥ 段明确「RISK：消费 otp.task.completed → 更新 DisposalTask → 结案研判结论」；RISK 的消费契约锁定在此细分类型上，不能依赖合并型 otp.task.changed 推断语义。

### 4. disposal.task.created

- 事件类型（eventType）：disposal.task.created
- 拟定生产方（proposedProducer）：BORDER
- 拟定消费者（proposedConsumers）：BORDER轻量统计
- 申请理由（reason）：

  本闭环的处置任务属 MDM 扩展类 otp_disposal_task（见 docs/mdm-extension-request.md），其创建事件在既有事件目录中无对应类型。

## 需回写位置

事件目录源文档《平台架构设计方案.md》§23.3.7
「事件目录全表」—— 评审通过后把上述事件类型从待新增区移入冻结区，
并更新 `ontology/_reference/event-catalog.yaml` 的 `frozen` 区。
