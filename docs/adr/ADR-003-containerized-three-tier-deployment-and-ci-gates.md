# ADR-003：演进为容器化三层分层部署与自动化 CI 质量门禁

- **状态**：已采纳（v4.0 三层容器编排、CI 门禁、MySQL 8 + Flyway + Actuator 与 Vue 3 前端静态产物已并入；校内服务器实机上线与 V3 领域重构按 `#2` 分阶段推进）
- **日期**：2026-12-20
- **关联文档**：[ADR-001](ADR-001-monolith-h2-and-native-web.md)、[概要设计说明书](../02-architecture/MSHD2.0概要设计说明书.md)（第 3 章、第 4 章）、[交付与试运行手册](../05-delivery/交付与试运行手册.md)
- **关联任务**：主任务 `#2`（子任务 `#3` V1、`#4` V2、`#5` V3、`#6` V4）

## 背景

1. `ADR-001` 为早期 Windows 单机零依赖演示选择了“单 JAR + 嵌入式 H2 + 同源原生网页”，帮助第 1–3 迭代快速闭环了 `FR-01`–`FR-20` 业务能力。
2. 随着项目进入课程总结汇报与第 18 周验收阶段，仅靠 Windows PowerShell 裸 JAR（`scripts/run-local.ps1`）暴露出三项工程短板：
   - **环境与部署形态失配**：缺少跨平台 Linux 启动方式与《概要设计说明书》第 3 章规划的“反向代理网关 → 应用服务 → MySQL 8 + 独立媒体/备份存储”三层容器化部署；
   - **缺乏自动化质量门禁**：GitHub Actions CI 为空，PR 合并依赖开发者口头确认本地测试结果，`app/mvnw` 也缺失可执行位导致 Linux 环境下直接执行报错；
   - **宿主机隔离与可观测风险**：拟部署的团队沙河校内 Ubuntu 主机同机已运行其他课程/竞赛服务（占用 `8080`、`8000`、`5173` 端口），必须具备独立 Compose 项目名、独立网络、独立持久化卷与不冲突端口。

## 决策

在保持《概要设计说明书》第 4.1 节“模块化单体”克制边界的前提下，按 **v4.0 架构升级蓝图（`#2`）** 分阶段演进交付形态：

1. **三层容器拓扑（`compose.yaml`，项目名 `mshd`）**：
   - `gateway`（`nginx:1.27-alpine`，配置见 `deploy/nginx.gateway.conf`）：对外统一暴露 `${MSHD_GATEWAY_BIND:-127.0.0.1}:${MSHD_GATEWAY_PORT:-18080}:8080`，关闭版本号泄露（`server_tokens off`），提供 Gzip 压缩、去重后的标准安全响应头（`nosniff`、`SAMEORIGIN`、`Referrer-Policy`）、10 MB 请求体上限透传（保障 Spring Boot `413` 统一 JSON 信封），在真实媒体流路由 `^/api/v1/records/[0-9]+/versions/[0-9]+/media$` 关闭缓冲与 Gzip 以保障 HTTP `206` Range 拖动播放，并独立反代 `/actuator/health`、`/swagger-ui.html`、`/swagger-ui`、`/v3/api-docs` 避免 `#4` V2 接管 SPA 路由后出现 404；自身健康检查走无日志 `/gateway-health` 解耦上游重启。
   - `api`（`deploy/Dockerfile.api` 多阶段构建，显式 `image: mshd-api:${MSHD_IMAGE_TAG:-latest}`）：Builder 阶段使用 `maven:3.9-eclipse-temurin-17-alpine` 缓存依赖并校验唯一可执行 JAR，Runtime 阶段仅包含 `eclipse-temurin:17-jre-alpine` 与 JAR（非 root 用户 `mshd:10001`，`JDK_JAVA_OPTIONS` 直接启动无 `sh -c` 中转），落实课程第 8 章“最少软硬件要素”原则；不向宿主机暴露端口，独立挂载 `api_data`、`media_storage`、`backups_storage` 三个命名卷。
   - `mysql`（`mysql:8.0`，`utf8mb4` + `+08:00`）：仅在 `mshd-net` 容器内网通信，不暴露宿主机端口；配置健康检查与独立 `mysql_data` 卷，并预先向 `api` 注入 `MSHD_DB_*` 连接参数。**与 `#3` V1 交接契约**：V1 合入时需在 `application-mysql.yml` 绑定 `MSHD_DB_HOST/PORT/NAME/USER/PASSWORD`（内网 JDBC 建议携带 `allowPublicKeyRetrieval=true`）、同步在 `compose.yaml` 打开 `SPRING_PROFILES_ACTIVE: "mysql"`，并在 `check_deployment.py` 增加真实 MySQL 生效核验。
   - **共享宿主机防挤占护栏**：三容器均配置 `json-file` 日志轮转（单文件 `10m`、保留 `3` 份）与保守内存上限（`mysql: 1g`、`api: 1536m`、`gateway: 128m`），防止 JVM 按物理机总内存比例扩张或日志撑满同机共享磁盘。
2. **可选 Compose 叠加层**：
   - `deploy/compose.full-regions.yaml`：以只读 bind mount（`create_host_path: false`）挂载宿主机 110 MB `region_code(1).xls` 全量 589,096 条行政区字典，保持仓库轻量化；
   - `deploy/compose.dev-mysql.yaml`：仅本地开发用，将 MySQL 暴露至 `127.0.0.1:13306`，便于 `#3` V1 / `#5` V3 宿主机跑测。
3. **跨平台脚本与自动化部署冒烟**：
   - 新增 Linux/macOS 启动脚本 `scripts/run-local.sh`（与 `run-local.ps1` 对等），补齐 `app/mvnw` 可执行位；
   - 新增零第三方依赖的 `scripts/check_deployment.py`，自动校验健康探针、`Cache-Control: no-store`、网关安全头、匿名 `401` 拒绝、登录、样例编码解码、全量字典省级节点数量以及“写入 → 查询 → 审计留痕”闭环。
4. **GitHub Actions CI 门禁（`.github/workflows/ci.yml`）**：
   - 每次 push / PR 自动执行三个独立 Job：`backend-verify`（JUnit + 打包 + 隔离端到端 `A01–A08`）、`frontend-build`（检测 `web/package.json` 存在即校验 `package-lock.json` 并自动构建，预留给 `#4` V2）、`docker-compose-smoke`（语法检查 + 三层容器构建拉起 + `check_deployment.py --env-file .env --smoke-ingest` 冒烟 + 清理）。
5. **校内服务器隔离规约**：
   - 独立目录 `~/mshd-2.0`，严禁触碰同机其他项目目录或执行 `docker volume prune` / 重启宿主机；网关固定使用 `18080` 端口避开 `8080`、`8000`、`5173`。

## 替代方案与取舍

- **方案 A：继续使用裸机 JAR + PowerShell 启动**
  - 缺点：无法跨平台复现环境，缺少三层部署隔离与网关安全边界，难以支撑第 8 章部署验收。
- **方案 B：引入 Spring Cloud 微服务 + Kubernetes**
  - 缺点：课程项目 3–4 人协作规模下运维复杂度与单机资源占用过高，违背概要设计表 4-1 的权衡结论。

## 后果与演进阶段边界

- **第一阶段已就绪（本 ADR 落地范围）**：任意装有 Docker 的 Linux/macOS/Windows 主机均可通过 `cp .env.example .env && docker compose up -d --build` 拉起三层栈并通过自动化冒烟；每次 PR 均受 CI 门禁自动校验。
- **当前集成状态说明**：V1（`#3`，MySQL 8 + Flyway + Actuator）已默认接管主数据源，`api` 启动时自动执行 `V1__init.sql` 迁移并由 `check_deployment.py` 严格校验 `/actuator/health -> 200 UP`；Vue 3 前端重构（PR `#9`）的构建产物已随 `app/src/main/resources/static/` 打包并由 `gateway` 反代提供（后续 `#4` V2 可进一步演进为独立静态容器）。
- **后续收口条件**：待 `#3`、`#4`、`#5` 合入 `feat/v4-architecture` 并确认上线窗口后，在校内服务器 `~/mshd-2.0` 部署真实环境（`18080` 端口），并同步更新测试报告中的 MySQL 8 并发压测数据。
