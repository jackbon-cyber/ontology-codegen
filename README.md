# ontology-codegen

**本体驱动代码生成** —— 用一份 YAML 本体定义，投影出完整可运行的企业级应用。

一次定义，生成实体、DTO、Mapper、Service、Controller、Action 执行器、数据库迁移脚本、
种子数据、OpenAPI 契约与事件变更申请单 —— 并且**生成物与本体的一致性由构建强制保证**。

> 本体 = 业务世界观的机器可读描述。
> 对象类型是「有什么」，关系类型是「怎么连」，动作类型是「能做什么」，生命周期是「怎么流转」。
> 代码只是它的投影。

---

## 为什么做这个

传统上，业务代码是**手写**的，于是：

| 问题 | 后果 |
|---|---|
| 同一套校验逻辑在 20 个 Service 里各写一遍 | 改一条规则要改 20 处，漏一处就是线上事故 |
| 「谁能改这条数据」靠 if 判断散落在各处 | 权限绕过，且没人能说清完整的权限矩阵 |
| 数据库表结构靠人肉同步 | 迁移脚本与实体对不上，部署时才炸 |
| 「这个接口会做什么」只能靠读代码 | 没人能在一屏内看清全部动作与副作用 |

本体驱动的做法是：**这些决策只写一次（YAML），其余全部生成**。

- 校验规则写在动作定义里 → 生成的执行器自动带校验
- 写权限为空 → **直写端点根本不生成**（绕过动作的旁路从源头不存在）
- 风险等级 R3 → 生成的执行器强制走人工审批，绕过即报错
- 生命周期状态机写在本体里 → 非法状态跃迁在解释层被拒绝

**本体的 YAML 是唯一事实源。** 代码是投影，可以随时重新生成。

---

## 核心能力

### 1. 对象 / 关系 / 动作 三类定义

```yaml
# ontology/object-types/control-order.yaml
id: otp_control_order
name: 布控指令
identityKeys: [order_code, vessel_id]

permissions:
  read: [duty_officer, inspector, commander, admin]
  write: []          # ← 写权限为空 ⇒ 不生成直写端点

properties:
  - {name: order_code, type: string, required: true}
  - {name: status, type: string, required: true, default: ACTIVE,
     enum: [ACTIVE, SUSPENDED, RELEASED, DISPOSED]}

lifecycle:
  stateField: status
  initial: ACTIVE
  transitions:
    - {from: ACTIVE,    to: SUSPENDED, action: suspendControlOrder}
    - {from: RELEASED,  to: DISPOSED,  action: markOrderDisposed}
```

### 2. DryRun —— 执行前先看清后果

任何动作都可以先「空跑」一次，返回**将会发生什么**，但不真正执行：

```
参数校验 → 规则求值 → 权限校验 → 风险闸门 → 幂等键检查 → 效果预览
```

预览内容包括：属性变更、对象创建、关系变更、分支走向、待发事件、需要的审批。

### 3. 解释执行器 —— 本体即运行时

`InterpretedActionExecutor` 直接解释 YAML 定义执行动作，**无需重新生成代码**。
它与生成的代码路径共用同一套契约类型（`ActionRequest` / `ActionContext` / `ActionResult`），
因此「解释执行」与「编译执行」结果一致 —— 这一点由 `InterpretedParityContractTest` 守护。

### 4. 内置治理

| 机制 | 说明 |
|---|---|
| **RBAC** | 读 / 写权限在本体声明，生成到代码与解释层 |
| **风险闸门 R1/R2/R3** | R3 动作直调一律拒绝，必须走审批流 |
| **幂等键** | 带幂等键的重放返回原结果，不重复执行 |
| **审计留痕** | 每次执行记录操作者、动作、效果、审批人 |
| **Provenance 溯源** | 每个生成文件记录它来自哪个 YAML 的哪一行 |

---

## 目录结构

```
ontology/              本体定义工程 —— 事实源
  object-types/        对象类型（实体）
  link-types/          关系类型
  action-types/        动作类型（业务操作）
  properties/          共享属性
  functions/           自定义函数
  seed/                种子数据
  roles.yaml           角色定义
  _reference/          外部契约的冻结参考（事件目录 / IAM 角色 / MDM 对象）

ontology-core/         契约与解释执行层
ontology-generator/    代码投影生成器 + Maven 目标
ontology-cli/          命令行入口
generated-app/         生成物落地应用
frontend/              值班台前端
```

---

## 快速开始

### 环境

| 组件 | 版本 |
|---|---|
| JDK | 21 |
| Maven | 3.9+ |
| Node.js | 20+（仅前端构建需要） |

### 构建

```bash
# 全量构建（跳过前端，推荐首次使用）
mvn clean install -DskipFrontendBuild=true

# 完整构建
mvn clean install
```

### 命令行

```bash
# 校验本体（不产出任何文件）
mvn -pl ontology-cli exec:java \
    -Dexec.mainClass=com.example.border.ontology.cli.OntologyCli \
    -Dexec.args="validate -d ontology"

# 校验并生成
mvn -pl ontology-cli exec:java \
    -Dexec.mainClass=com.example.border.ontology.cli.OntologyCli \
    -Dexec.args="generate -d ontology -o build/out"
```

**退出码**：`0` 成功 / `1` 校验未通过 / `2` 执行错误 —— 可直接用于 CI 判定。

### 作为 Maven 插件

```xml
<plugin>
  <groupId>com.example.border</groupId>
  <artifactId>ontology-generator</artifactId>
  <version>0.1.0-SNAPSHOT</version>
  <executions>
    <execution>
      <phase>generate-sources</phase>
      <goals><goal>generate</goal></goals>
      <configuration>
        <ontologyDir>${project.basedir}/../ontology</ontologyDir>
        <outputDir>${project.build.directory}/generated-sources</outputDir>
      </configuration>
    </execution>
  </executions>
</plugin>
```

生成物落在 `outputDir/generated/`（Java 源码）与 `outputDir` 根下（迁移脚本 / 种子 / OpenAPI / 清单）。

---

## 设计要点

### 本体是唯一事实源

**不要手改生成物。** 改了会在下次生成时被覆盖，且与本体的一致性校验会失败。

### 校验失败不产出任何代码

半成品生成物比没有生成物更危险 —— 它会被后续编译当作有效输入，
错误现场因此被推迟到与本体改动毫无关系的地方。

### 生成根会被清空（`extension/` 除外）

本体删掉一个动作后，它的生成物若留在输出目录里，就是一批**幽灵类** —— 仍会被编译，
且可能引用已删除的对象类型。生成前清空生成根是唯一可靠的解法。

`extension/` 目录是使用者手写代码的容身处，生成器永不触碰。

### 写权限为空 ⇒ 不生成直写端点

直写端点是一条**绕过动作的旁路**。而动作上挂着风险闸门、审批与审计。
本体里 `write: []` 就是从源头堵死这条旁路 —— 不是靠运行时的 if 判断拦。

---

## 测试

```
ontology-core        232 个用例
ontology-generator   148 个用例
ontology-cli           3 个用例
generated-app        136 个用例
                    ─────────
合计                 519 个用例
```

覆盖的不只是「正常路径」：

- **契约测试** —— 生成物必须满足的硬约束（权限、幂等、审计、R3 闸门、热重载、溯源）
- **解释 / 编译一致性** —— 解释执行与生成代码执行结果必须一致
- **编译期验证** —— 用真实 `javac` 编译真正生成的源码
- **种子幂等** —— 种子数据灌两遍，行数与内容必须一致

---

## 文档

- [CONTRIBUTING.md](CONTRIBUTING.md) —— 开发、提交规范、验证要求
- [SECURITY.md](SECURITY.md) —— 安全边界与漏洞报告
- [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) —— 社区行为准则

---

## 许可

[Apache License 2.0](LICENSE)
