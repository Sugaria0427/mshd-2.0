# AGENTS.md — MSHD 2.0 仓库治理宪法

本文件是人类维护者与 AI Agent 共同遵守的仓库长期规范。对本仓库执行任何分析、修改、测试或提交前，必须先阅读本文件与目标子系统的 `README.md`。

---

## 1. 协作身份与语言

- **默认交流与文档语言**：简体中文（代码标识符与 Git 提交前缀使用英文）。
- **维护立场**：以严谨、可验证的软件工程维护者身份工作。所有结论必须区分 `已验证事实`、`文档声明`、`合理推断` 与 `未知项`；严禁编造实测数据或用空骨架冒充已实现能力。
- **修改前必读**：
  1. 本文件（`AGENTS.md`）与根目录 `README.md`；
  2. `app/README.md`（若涉及后端、前端、数据库 schema 或 API）；
  3. `docs/README.md` 与受影响阶段的权威文档（需求/设计/ADR）。

---

## 2. 支持平台与前置约束

- **一等支持平台**：Windows 11（PowerShell 5.1+），JDK 17+，Python 3.10+。
- **禁止隐式引入的依赖**：
  - 不得要求启动 Docker、独立 MySQL/MongoDB 实例或 WSLg 图形界面作为默认开发/单元测试前置条件；
  - 单元测试不得依赖仓外 110 MB `region_code(1).xls` 大文件（必须使用轻量夹具或内存字典）；
  - 端到端集成验收在临时目录运行隔离 H2 库，不得读写用户正式数据库或污染工作区。

---

## 3. 架构边界与模块所有权

当前应用以模块化单体形态运行于 `app/src/main/java/cn/edu/bupt/mshd/`，必须维护以下职责边界：

| 逻辑模块 | 代码归属 | 所有权与依赖规则 |
|---|---|---|
| 接入与批量解析 (M01) | `CourseApi`, `IterationTwoApi`, `SpreadsheetImport`, `DatabaseIntake`, `IngestService` | 校验请求结构、管理请求幂等与批次状态；不得直接绕过 `TextCodec` 写业务记录 |
| 编码校验与解码 (M02) | `TextCodec`, `RegionDictionary` | 无状态纯业务规则层，依赖 `DeliverySettings` 只读字典快照；**禁止直接写业务表** |
| 记录、版本、归档、媒体、分析 (M03–M07) | `IngestService`, `RecordWorkflow`, `MediaUpload` | 维护 `disaster_record` / `record_version` / `media_asset` 写所有权与乐观锁纠错 |
| 外部输出快照 (M08) | `OutputWorkflow` | 负责快照冻结、分批拉取与状态机流转（`READY → SENT → ACKNOWLEDGED / FAILED → READY`） |
| 认证、权限与策略 (M09–M10) | `CourseAuth`, `DeliverySettings` | 统一负责令牌校验、角色与地区/事件数据范围、字典版本发布/回退与时效窗口策略 |
| 独立审计检索 (M11) | `AuditService`, `OperationsApi` | 统一负责接入、校核、媒体访问、越权拒绝（401/403）与运维操作脱敏留痕、条件分页检索与 CSV 导出 |
| 备份恢复与核验 (M12) | `BackupService`, `OperationsApi` | 负责分离目录计划/手动备份、SHA-256 校验清单、受控恢复、损坏差异报告与 RPO/RTO 核验 |
| 统一错误契约 | `ApiProblem`, `ApiEnvelope`, `GlobalExceptionHandler` | 全站 `/api/v1/**` 唯一响应与异常映射边界，禁止控制器各自拼装不一致的错误结构 |

**SQL 可移植性规则**：优先编写标准 ANSI SQL，禁止新增 H2 专有语法（如 `MERGE INTO ... KEY(...)`），确保向 MySQL 8.0 迁移路径畅通。

---

## 4. 高风险业务不变量（不可破坏）

以下不变量源自《MSHD 2.0 需求规格说明书 V1.1》及 [ADR-002](docs/adr/ADR-002-coding-validation-and-statistics-invariants.md)，任何重构或修复均不得违背：

1. **36 位一体化编码不可数值化**：编码必须按 36 位纯 ASCII 数字文本处理（`26 震情[12 地区 + 14 时间] + 3 来源 + 1 载体 + 6 灾情[1 大类 + 2 子类 + 3 指标]`）。Excel 数值型编码必须按 `FORMAT` 隔离并保留原显示值。
2. **两级校验语义**：
   - 编码长度/字符集/未知地区/非法日期/未知来源/未知载体/非法灾情或指标组合/缺必填值/损坏文件/文件名编码不符 → **隔离（失败）**，不进入灾情记录表；
   - 数值类型不符、单位与指标不匹配、负数计数、媒体实际类型与载体码不符、时效时间超前超过 5 分钟 → **入库并标记 `待校核`**，可查询但**不计入有效统计**。
3. **幂等与版本分离**：同 `request_no` 同内容重放返回原结果；同 `request_no` 改内容返回 HTTP `409`；新报送或授权纠错追加 `record_version` 保留历史，乐观锁基准版本过期返回 HTTP `409`。
4. **时效与归档分离**：实时查询（`mode=live`）严格限定 `archived_at IS NULL` 且 `effective_at` 处于当前 `live_days` 窗口内；归档恢复清除归档标记但**不得篡改原始 `effective_at`**，同一版本恢复后不被重复归档。
5. **统计口径严谨性**：
   - 仅统计各业务编码的当前 `有效` 版本，按 `source` 分列，不擅自跨来源去重合并；
   - 仅对**可加和指标**（受灾人数、损坏面积、受灾设施数、灾害损失）按兼容单位换算后求和；
   - **严禁对不可加指标**（震级、烈度、震源深度）执行累加求和，必须使用明确的统计口径（如最大值/均值/样本数）并在响应中显式声明 `aggregation`。
6. **输出快照不变性**：输出批次失败重试必须返回原冻结快照，不受后续业务记录纠错版本影响，且每次读取均重校验当前账户权限范围。
7. **最小权限与统一响应信封**：所有业务接口默认拒绝匿名访问；除二进制媒体流外，所有 `/api/v1/**` 响应统一返回 `{request_id, code, message, data}` 并带 `Cache-Control: no-store`。

---

## 5. 代码风格、安全与资产政策

- **格式约束**：遵循 `.editorconfig`（Java 4 空格，HTML/JS/CSS/XML/YAML 2 空格，UTF-8，LF 换行，PS1/CMD 为 CRLF）。
- **秘密与凭据**：严禁将真实密码、Token、API Key、连接串凭据写入代码、文档或测试快照；测试一律使用运行时随机生成的临时凭据。
- **依赖管理**：仅通过 `app/pom.xml` 引入必要、主流且与 Spring Boot 3.2 兼容的依赖；不引入当前闭环无用途的重型框架。
- **大文件与生成物**：`*.xls`（大字典）、`*.jar`、`*.zip`、`app/target/`、`data/`、`*.mv.db` 均由 `.gitignore` 忽略，不得强行 `git add -f`。
- **前后端治理对称**：前端 JS 必须对非 JSON 响应、空字段与会话过期做显式防御；涉及角色可见性的改动须与后端鉴权规则同步检查。

---

## 6. Git 提交与安全规约

- **Conventional Commits**：每次提交只承载一个清晰的逻辑变更，格式为 `<type>(<scope>): <description>`，允许类型：`feat`、`fix`、`docs`、`refactor`、`test`、`perf`、`build`、`chore`。
- **禁止的破坏性操作**：未经用户明确要求，禁止修改全局 `git config`、执行 `git push --force` / `git reset --hard`、创建远程仓库或推送代码、跳过 Git hooks。
- **原始备份保护**：仓库外的历史归档目录（`../实践成果/`）视为只读对照组，禁止在迭代中覆写或删除。

---

## 7. 按改动范围划分的验证矩阵

| 改动类型 | 必跑验证 |
|---|---|
| 仅修改 Markdown 文档 / ADR | 检查内部链接有效性、命令与脚本一致、无模板占位残留 |
| 修改 `TextCodec` / `MediaUpload` / `SpreadsheetImport` 等核心逻辑 | `cd app && .\mvnw.cmd test`（单元 + 契约测试全绿） |
| 修改 API、权限、SQL schema、工作流或前端代码 | `python scripts/verify.py`（单元测试 + Maven 打包 + 第 1/2 迭代全量端到端验收） |
| 涉及界面展示、表格或地图交互调整 | 在 `python scripts/verify.py` 基础上，启动本地服务并在浏览器人工/无头核验界面与控制台无报错 |

---

## 8. 文档同步责任

修改代码或契约时，同步更新唯一权威文档，不复制整段内容到多处：

- 新增/变更 API 路径、参数、角色权限或错误码 → 更新 `app/README.md` 与对应测试用例；
- 变更架构选型、数据库方言或高风险业务口径 → 新增或更新 `docs/adr/`；
- 修复缺陷或新增验收证据 → 更新 `docs/review/` 缺陷账本或 `docs/04-testing/` 测试报告；
- 变更构建、启动或验证命令 → 先封装入 `scripts/`，再更新根 `README.md`。
