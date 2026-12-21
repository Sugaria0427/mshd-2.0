# docs/ — 全生命周期过程文档地图与事实来源矩阵

本目录按软件工程生命周期完整收纳 MSHD 2.0 从立项需求、概要设计、详细设计、测试验证到交付试运行、架构决策与质量审评的全部过程文档与图形资产。

## 事实来源矩阵（Single Source of Truth）

同一事实只在一个权威位置维护，其他文档仅摘要引用并链接到权威来源：

| 事实类别 | 唯一权威来源 | 摘要/导航入口 | 自动校验手段 |
|---|---|---|---|
| 原始课程任务与 36 位编码规范 | [00-project-brief/实验项目需求-MSHD2.0.docx](00-project-brief/实验项目需求-MSHD2.0.docx) | [01-requirements/MSHD2.0需求规格说明书.md](01-requirements/MSHD2.0需求规格说明书.md) | `TextCodecTest` |
| 功能/非功能需求与验收场景 (FR/NFR/AC) | [01-requirements/MSHD2.0需求规格说明书.md](01-requirements/MSHD2.0需求规格说明书.md) | [01-requirements/MSHD2.0平台需求基线_V1.1.json](01-requirements/MSHD2.0平台需求基线_V1.1.json) | `verify.py` + JUnit |
| 模块划分、ER、原型与架构蓝图 | [02-architecture/MSHD2.0概要设计说明书.md](02-architecture/MSHD2.0概要设计说明书.md) | [adr/](adr/) | — |
| 技术栈裁减、口径与容器化部署决策 | [adr/ADR-001](adr/ADR-001-monolith-h2-and-native-web.md), [adr/ADR-002](adr/ADR-002-coding-validation-and-statistics-invariants.md), [adr/ADR-003](adr/ADR-003-containerized-three-tier-deployment-and-ci-gates.md) | 根 [README.md](../README.md) & [AGENTS.md](../AGENTS.md) | JUnit + `verify.py` + CI |
| 第 1 / 第 2 / 第 3 迭代详细设计 | [03-detailed-design/MSHD2.0详细设计说明书.md](03-detailed-design/MSHD2.0详细设计说明书.md), [03-detailed-design/第2迭代详细设计.md](03-detailed-design/第2迭代详细设计.md), [03-detailed-design/第3迭代详细设计.md](03-detailed-design/第3迭代详细设计.md) | [app/README.md](../app/README.md) | `mshd_ref.py` + JUnit |
| API 契约、依赖与构建版本 | [app/pom.xml](../app/pom.xml), [app/README.md](../app/README.md), [app/src/main/resources/schema.sql](../app/src/main/resources/schema.sql) | 根 [README.md](../README.md) | `mvnw test` + `verify.py` |
| 系统测试与实测度量报告 | [04-testing/MSHD2.0软件测试报告.md](04-testing/MSHD2.0软件测试报告.md) | [review/全链路质量审评与迭代报告.md](review/全链路质量审评与迭代报告.md) | `python scripts/verify.py` |
| 部署、试运行与回退规程 | [05-delivery/交付与试运行手册.md](05-delivery/交付与试运行手册.md) | 根 [README.md](../README.md) | `compose.yaml` + `check_deployment.py` + `run-local.sh` / `run-local.ps1` |
| 全链路质量审评与缺陷跟踪账本 | [review/全链路质量审评与迭代报告.md](review/全链路质量审评与迭代报告.md) | Git 提交历史 | `python scripts/verify.py` |

| 账号、会话和 M09 设计核查 | [review/账号系统设计核查与修复.md](review/账号系统设计核查与修复.md) | 账号生命周期、会话密钥与缺口 | 21 项 JUnit + `verify.py` |

## 阶段目录索引

| 目录 | 阶段 | 收录内容 |
|---|---|---|
| `00-project-brief/` | 原始任务书 | 课程实验项目需求书（含 36 位一体化编码完整规范表） |
| `01-requirements/` | 需求分析 | 需求规格说明书（Markdown / Word）、平台基线 JSON（V1.1）、系统用例图（`.drawio` / `.png`）、需求提示词集与实践完成记录 |
| `02-architecture/` | 概要设计 | 概要设计说明书（Markdown / Word）、平台录入稿、架构/部署/功能模块/ER/运行视图图（10 张 PNG）、低保真界面原型 HTML/CSS 源文件与实践完成记录 |
| `03-detailed-design/` | 详细设计 | 第 1 迭代详细设计说明书（Markdown / Word）、第 2 / 第 3 迭代详细设计、平台录入稿、14 张 UML 类/时序/状态/流程图与 `.mmd` 源码、`validation/` Python 参考实现与 MySQL 建表脚本 |
| `04-testing/` | 软件测试 | 软件测试计划与总结报告（单元/集成/系统验收/并发基线实测度量）、实践平台测试文档下载故障取证记录 |
| `05-delivery/` | 交付与验收 | 交付与试运行手册、第 1/2 迭代安装与功能验收记录、原编码实现 README 归档及 `screenshots/`（`v3.0.0` 多视图界面实测截图） |
| `adr/` | 架构决策 | `ADR-001`（模块化单体 + H2 + 原生 Web 取舍）、`ADR-002`（36 位编码两级校验与非可加指标统计口径）、`ADR-003`（v4.0 容器化三层部署与 CI 门禁） |
| `review/` | 质量审评 | 对照《软件工程理论与实践》第 3–9 章课程要求的全链路质量审评报告及 `DEF-01`–`DEF-12` 缺陷闭环账本 |
