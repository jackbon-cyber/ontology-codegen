# Contributing to ontology-codegen

感谢你愿意参与。本文档说明本地开发、提交规范与验证要求。

---

## 环境要求

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 21 | `maven.compiler.release=21` |
| Maven | 3.9+ | 构建入口 |
| Node.js | 20+ | 仅 `generated-app` 的前端构建需要 |

---

## 构建

```bash
# 全量构建 + 测试（跳过前端）
mvn clean install -DskipFrontendBuild=true

# 完整构建（含前端）
mvn clean install

# 只跑测试
mvn test
```

**首次构建必须带 `-DskipFrontendBuild=true` 或先执行 `npm install`**，否则 `generated-app` 会在
`generate-resources` 阶段因缺少 `node_modules` 失败。

---

## 目录结构

```
ontology/            本体定义工程（YAML）—— 事实源
ontology-core/       本体模型、加载器、校验器、解释执行器
ontology-generator/  代码投影生成器 + Maven 目标
ontology-cli/        命令行入口（validate / generate）
generated-app/       生成物落地应用
frontend/            值班台前端
```

**修改顺序很重要**：本体是事实源。先改 `ontology/` 下的 YAML，再重新生成，
**不要手改 `generated-app/src/main/java` 下由生成器产出的代码** —— 下次生成会被覆盖。

---

## 提交前必做

```bash
mvn clean install -DskipFrontendBuild=true
```

必须满足：

- 全部测试通过（当前基线 516+ 用例）
- 无新增编译警告
- 新增公共方法/类须带单元测试（happy path + 至少一条失败路径）

---

## 提交规范

采用 [Conventional Commits](https://www.conventionalcommits.org/)：

```
<type>(<scope>): <subject>

feat(ontology-core): 支持对象类型的复合身份键
fix(generator): 修复关联表外键方向错误
docs(readme): 补充生成器顺序说明
```

**type 取值**：`feat` / `fix` / `refactor` / `test` / `docs` / `build` / `chore` / `perf`

**scope 取值**：`ontology-core` / `ontology-generator` / `ontology-cli` / `generated-app` / `ontology`

---

## 提交信息规范

- 标题行 ≤ 72 字符，使用中文或英文均可，但同一条提交内保持一致
- 标题末尾不加句号
- 正文说明「为什么改」，而非「改了什么」—— 变更内容看 diff 就知道，**理由**才是 review 需要的信息
- 引用 issue 用 `Refs #123` 或 `Closes #123`

---

## 代码风格

- 命名使用完整英文单词组合，**禁止拼音**；Boolean 字段**不加 `is` 前缀**
- 魔法值必须常量化（`static final` 或枚举）
- 日期格式化用 `yyyy`（小写），金额用 `BigDecimal`
- 公共方法必须有 Javadoc（`@param` / `@return` / `@throws`）
- 注释解释「为什么这样设计」，不解释「这行在做什么」

---

## 安全

**严禁提交任何密钥、令牌、口令、私钥。** 包括但不限于：

- API Key / Access Token
- 数据库口令
- `.env`、证书私钥（`*.pem` / `*.key`）

配置项一律走环境变量或外部配置文件，仓库里只保留占位符。

---

## 提交 PR 前

1. `mvn clean install -DskipFrontendBuild=true` 通过
2. PR 描述说明**变更动机**与**影响范围**（是否破坏向后兼容）
3. 涉及本体变更时，附上 `ontology/` 的 YAML diff 说明

---

## 报告安全问题

**不要开公开 issue**。请见 [SECURITY.md](SECURITY.md)。
