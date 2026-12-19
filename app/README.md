# app/ — MSHD 2.0 核心应用子系统

本目录为 MSHD 2.0 可执行后端服务与同源前端页面（Spring Boot 3.2.12 / Java 17 / 嵌入式 H2）。

## 源码职责地图

| 文件 | 归属模块 | 职责 |
|---|---|---|
| `MshdApplication.java` | 启动入口 | Spring Boot 装配与 `@EnableScheduling` 定时任务入口 |
| `ApiEnvelope.java` / `ApiProblem.java` / `GlobalExceptionHandler.java` | 公共契约 | 统一 API 响应信封 `{request_id, code, message, data}` 与全局异常映射 |
| `CourseApi.java` | M01 / M05 / M09 | 健康检查、登录、API/表格批量接入、批次查询、灾情列表查询 |
| `IterationTwoApi.java` | M01 / M03–M10 | 数据库导入、异常队列与补正、详情/版本/纠错、媒体上传与读取、归档/恢复、地图/统计、输出快照、账号/策略/字典/事件 |
| `TextCodec.java` | M02 | 36 位编码拆分、字典与日期合法性校验、指标值与单位两级校验及语义解码 |
| `RegionDictionary.java` | M02 / M10 | 启动加载 12 位行政区字典（支持生产 `.xls` 及测试用轻量 `.csv`） |
| `SpreadsheetImport.java` | M01 | Excel (`.xls`/`.xlsx`) 与 UTF-8 CSV 解析，保留数值型编码原始显示值以触发 `FORMAT` 隔离 |
| `DatabaseIntake.java` | M01 | 通过环境变量配置的只读外部 JDBC 源按游标读取 `mshd_disaster_source` |
| `IngestService.java` | M01 / M03 / M05 | 批次受理、内容摘要幂等、异步逐条处理、记录版本保存、条件分页查询 |
| `MediaUpload.java` | M06 | 文件名编码一致性、扩展名与文件魔数签名校验、图片尺寸限制 |
| `RecordWorkflow.java` | M03–M07 | 详情/历史、异常队列与补正、乐观锁纠错、媒体存取、定时/手动归档与恢复、地图与分口径统计 |
| `OutputWorkflow.java` | M08 | 输出请求幂等、快照冻结、200 条分批拉取、确认/失败/重试状态机及 10 分钟超时扫描 |
| `CourseAuth.java` | M09 | 引导管理员持久化、PBKDF2 密码哈希、稳定 HMAC-SHA256 JWT 会话、角色与地区/事件权限 |
| `DeliverySettings.java` | M10 | 实时窗口策略、字典版本发布/回退与快照缓存、基础操作事件写入（`practice_event`） |
| `AuditService.java` | M11 | 多条件分页审计检索、越权拒绝自动留痕与脱敏审计 CSV 导出 |
| `BackupService.java` | M12 | 计划/手动分离目录全量备份、SHA-256 校验清单、受控恢复、差异报告与 RPO/RTO 核验 |
| `OperationsApi.java` | M02 / M05 / M07 / M10–M12 | 服务端总览聚合、解码 CSV/XLSX 导出、5 级地区级联/检索、动态字典与回退、编解码检验、审计检索与备份恢复接口 |
| `resources/static/*` | Web UI | 离线零依赖原生 ES 模块化多视图应急态势前端（`index.html`, `styles.css`, `js/api.js`, `js/charts.js`, `js/map-view.js`, `js/china-map-data.js`, `js/operations.js`, `js/app.js`, `sample.csv`） |

## 配置来源与优先级

Spring Boot 标准配置优先级：**命令行参数 (`--key=value`) > 进程环境变量 > `application.yml` 默认值**。

| 配置项 | 环境变量 | 默认值 | 说明 |
|---|---|---|---|
| `server.port` | `SERVER_PORT` | `8080` | 监听端口（默认绑定 `127.0.0.1`） |
| `mshd.regions` | `MSHD_REGIONS` | `../../region_code(1).xls` | 地区字典文件路径（支持 `.xls` 或测试 `.csv`） |
| `mshd.admin-username` | `MSHD_ADMIN_USERNAME` | `course-admin` | 启动引导管理员用户名 |
| `mshd.admin-password` | `MSHD_ADMIN_PASSWORD` | 无（必填，≥12 字符） | 管理员密码，禁止与接入密钥相同 |
| `mshd.provider-key` | `MSHD_PROVIDER_KEY` | 无（必填，≥16 字符） | 外部数据提供方 `X-MSHD-Key` 接入密钥 |
| `mshd.jwt-secret` | `MSHD_JWT_SECRET` | 空（按启动凭据稳定派生） | JWT 稳定签名密钥，设置后重启不使会话失效 |
| `mshd.live-days` | `MSHD_LIVE_DAYS` | `30` | 初始实时时间窗口天数（1–3650） |
| `mshd.backup-dir` | `MSHD_BACKUP_DIR` | `./backups` | 独立备份存储目录（与主数据目录 `./data` 分离） |
| `mshd.backup-delay-ms` | `MSHD_BACKUP_DELAY_MS` | `900000` | 计划全量备份周期间隔（默认 15 分钟，对应 NFR-04 RPO 目标） |
| `mshd.source-jdbc-url` | `MSHD_SOURCE_JDBC_URL` | 空（可选） | 只读外部数据库导入源 JDBC URL |
| `mshd.source-username` | `MSHD_SOURCE_USERNAME` | 空（可选） | 只读外部数据源账号 |
| `mshd.source-password` | `MSHD_SOURCE_PASSWORD` | 空（可选） | 只读外部数据源密码 |

## API 响应与失败语义

- **统一信封**：所有非二进制 JSON 接口返回 `{"request_id": "<uuid>", "code": "...", "message": "...", "data": ...}`，响应头包含 `Cache-Control: no-store`。
- **账号生命周期**：首次启动用 `MSHD_ADMIN_PASSWORD` 创建持久化 `course-admin` 引导管理员。后续启动从 `practice_account` 读取其 PBKDF2 哈希，不再把管理员当作纯环境变量会话。系统不开放公共自助注册，普通账户由管理员通过 `/api/v1/accounts` 创建、停用和改权。JWT 默认 2 小时，`MSHD_JWT_SECRET` 用于跨重启保持签名稳定，账户 revision 变化会立即撤销旧会话。
- **角色矩阵**：
  - `PROVIDER`（`X-MSHD-Key`）：API 批次接入、Excel 接入、查询自己提交的批次结果；
  - `ADMIN`：全部人员功能及账户、字典发布/回退、窗口、归档、数据库导入、M11 审计检索/导出与 M12 备份恢复核验；
  - `MANAGER`：授权地区/事件范围内的表格导入与批次查询、记录查询/导出与详情、多媒体批量上传、异常补正、纠错、归档恢复、编解码助手、地图与统计；
  - `ANALYST`：授权范围内的只读查询/导出、详情、历史版本、媒体查看、编解码助手、地图与统计；
  - `REQUESTER`：授权范围内的外部输出快照创建、状态查询、分批拉取、确认、报失败、重试，以及通过 `media_ref` 经鉴权（支持 HTTP Range 206）读取授权媒体。
- **常见错误码**：`INVALID_PARAM` (400)、`UNAUTHORIZED` (401)、`FORBIDDEN` (403)、`NOT_FOUND` (404)、`REQUEST_CONFLICT` / `CONFLICT` / `BACKUP_CORRUPTED` (409)、`PAYLOAD_TOO_LARGE` (413)、`SOURCE_UNAVAILABLE` (502)、`BACKUP_FAILED` / `INTERNAL_ERROR` (500)。

### 组码与字典升级

`POST /api/v1/codec/inspect` 支持直接检验原码或按字段组码。分段输入的 `region_code`、`source_code`、`carrier_code`、`disaster_type_code`、`indicator_code` 分别为 12、3、1、3、3 位 ASCII 数字，`quake_time` 为 14 位时间码或 ISO 本地时间。宽度错误返回 HTTP 400 和 `INVALID_PARAM`，消息标明字段。字典按实际发布顺序继承旧版增量，回退后按明确的父版本发布。

## 构建与测试

```powershell
# 运行 JUnit 单元测试与 MockMvc 契约测试（秒级，不依赖 110MB xls）
.\mvnw.cmd test

# 构建可执行 JAR（跳过测试请显式传 -DskipTests）
.\mvnw.cmd package
```
