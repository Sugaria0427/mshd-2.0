# MSHD 2.0软件详细设计说明书（第1迭代）

作者：项目作者　版本：V1.0　编制日期：2026年11月5日

本文件是说明书的文本版，图片在同目录“图”文件夹，排版以Word版为准。

# 1 导言

## 1.1 目的

本文档是MSHD 2.0第1迭代的详细设计，依据《MSHD 2.0软件概要设计说明书》V1.0，把第1迭代涉及的模块细化到类、方法、算法、局部数据结构和数据操作，供编码、单元测试和代码评审直接使用。预期读者为开发人员、测试人员和课程评审教师。

## 1.2 范围

第1迭代的目标是打通“接入、校验解码、保存、查询统计、输出”这条主线（概要设计表5-1）。本文覆盖其中9个模块的第1迭代部分：M01、M02、M03、M04、M05、M07、M08、M09、M10。M06媒体资源、M11审计、M12备份恢复以及各模块推迟的功能放在第2、3迭代，本文只给出与它们相接的接口，不展开内部设计。

文中的数值限制（批次条数、分页大小、线程数等）是设计取值，系统尚未实现，没有任何实测数据。第6章的单元测试用例已经用一个Python参考实现跑过，用来检查判定表和算法本身是否自洽；它不是产品代码，产品代码按本文用Java实现。

## 1.3 版本更新信息

表1-1 版本更新信息

| 修改编号 | 修改日期 | 修改者 | 修改位置 | 修改内容概述 |
| --- | --- | --- | --- | --- |
| 001 | 2026-11-05 | 项目作者 | 全部 | 在实践平台完成详细设计五步并下载文档，按第1迭代范围完善，形成初始版本 |

## 1.4 设计依据与表示方法

表1-2 设计依据

| 依据 | 用途 |
| --- | --- |
| MSHD 2.0需求规格说明书 V1.1 | 功能、质量约束和验收判据，FR、NFR编号沿用 |
| MSHD 2.0软件概要设计说明书 V1.0 | 模块划分、迭代安排、25张表的逻辑结构和外部接口清单 |
| 实验项目需求-MSHD2.0、region_code(1).xls | 编码结构、来源载体灾情字典、589096行地区字典 |
| 第五章详细设计课件 | 表示工具、面向对象详细设计、数据详细设计、TDD和MSHD-1.0示例 |
| 实践平台详细设计五步 | 开发框架与语言、模块详细设计与时序图、伪代码、代码生成、文档生成 |

课件第5章介绍的表示工具各有适用场景，本文按问题选用，见表1-3。

表1-3 表示方法的选用

| 表示方法 | 本文用途 | 位置 |
| --- | --- | --- |
| UML包图 | 代码组织和模块依赖 | 2.3节 |
| UML类图 | 各模块的类、属性、方法和类间关系 | 第4章各节 |
| UML顺序图 | 接入、保存、登录、查询、统计、输出的对象交互 | 第4章各节 |
| 程序流程图（活动图） | 编码校验算法 | 4.2节 |
| UML状态图 | 接入请求、输出批次的状态变化 | 4.1节、4.7节 |
| 决策表 | 校验分级、时效依据、幂等判定、当前版本选择 | 第4章各节 |
| PDL伪代码 | 各模块的关键方法 | 第4章各节 |
| 单元测试用例（TDD） | 作为可执行的详细设计，约束方法的行为 | 第6章 |

# 2 详细设计简述

## 2.1 第1迭代范围

表2-1 第1迭代的模块范围

| 模块 | 第1迭代实现 | 推迟到后续迭代 |
| --- | --- | --- |
| M01 灾情接入 | 接口提交、Excel导入、批次受理与异步逐条处理、逐条结果查询、值单位拆分、异常队列查看 | 数据库导入适配器（迭代2） |
| M02 编码校验与解码 | 结构校验、字典校验、指标值与单位校验、文件类型规则、解码 | 无 |
| M03 记录与版本管理 | 地震事件登记、版本保存、当前版本选择 | 异常补正、授权纠错（迭代2） |
| M04 时效与归档 | 时效时间计算、实时窗口过滤 | 定时归档、归档检索与恢复（迭代2） |
| M05 查询与详情 | 组合查询、稳定分页、详情、历史版本 | 无 |
| M07 统计与地图 | 分类统计、单位换算、口径说明 | 地图（迭代2） |
| M08 数据请求输出 | 请求受理与幂等、快照、分批获取与确认、结果查询 | 失败批次重试（迭代2） |
| M09 账户与权限 | 人员登录、外部系统密钥认证、角色权限、事件与地区范围 | 账户维护页面（迭代2） |
| M10 字典与策略 | 字典初始导入、字典查询与缓存、读取时效窗口 | 字典版本发布、窗口配置页面（迭代2） |
| M06、M11、M12 | 不实现。各模块照常发布审计事件，第1迭代只写应用日志 | 迭代2、3 |

## 2.2 开发框架与语言

后端用Java 17和Spring Boot 3.2，前端用TypeScript和Vue 3。选型与概要设计一致，表2-2补充到版本和用途。

表2-2 开发框架与语言

| 层次 | 选用 | 用途与理由 |
| --- | --- | --- |
| 后端语言与框架 | Java 17、Spring Boot 3.2、Spring MVC | 课程和MSHD-1.0的主流栈，团队熟悉 |
| 安全 | Spring Security 6、jjwt 0.12 | 人员用JWT，外部系统用访问密钥；方法级权限注解 |
| 持久化 | MyBatis-Plus 3.5、MySQL 8.0、HikariCP | 组合查询、统计和快照需要直接控制SQL；批量插入字典 |
| 数据库迁移 | Flyway 10 | 建表脚本和初始字典随版本管理 |
| Excel读取 | Apache POI 5（HSSF事件模型、XSSF流式读取） | 地区字典文件110MB，必须流式读取；编码列按文本读 |
| 缓存 | Caffeine 3 | 字典项进程内缓存 |
| 接口文档 | springdoc-openapi 2 | 满足NFR-12，接口字段、类型、可空性自动成文 |
| 测试 | JUnit 5、Mockito、Testcontainers（MySQL）、ArchUnit | 单元测试、带真实数据库的集成测试、模块依赖检查 |
| 前端 | Vue 3、TypeScript、Vite、Element Plus、ECharts、Pinia、Axios | 列表、表单和统计图 |
| 构建 | Maven 3.9、pnpm | 后端一个jar，前端静态资源交给Nginx |

没有选Spring Data JPA，原因是M05的组合查询、M07的分组统计和M08的快照都是“一条SQL完成”的写法，用MyBatis写XML映射更直观，也便于按执行计划调索引。

## 2.3 代码组织与包设计

后端是一个Maven工程，按模块分包。每个模块包下有api、web、service、repository、domain五个子包：api放对其他模块公开的接口和数据对象，web放控制器，service放实现，repository放Mapper，domain放实体。包间依赖见图2-1。

![图2-1 第1迭代包图](图/pkg.png)

图2-1 第1迭代包图

包设计遵循课件的两条原则。一是内聚：一个模块的类放在同一个包里，一起修改、一起发布。二是稳定依赖：被依赖最多的common、dict、iam最稳定，它们不依赖业务模块；ingest处在依赖链的最上游，变化最频繁，没有模块依赖它。图中没有环。

“其他模块只能依赖api子包”这条规则用ArchUnit在构建时检查，违反即构建失败：

```java
@Test
void modulesDependOnlyOnOtherModulesApi() {
    JavaClasses classes = new ClassFileImporter().importPackages("com.mshd");
    for (String m : List.of("ingest", "codec", "record", "retention", "query",
                            "stats", "output", "iam", "dict")) {
        noClasses().that().resideInAPackage("com.mshd." + m + "..")
            .should().dependOnClassesThat(resideInAPackage("com.mshd..")
                .and(not(resideInAPackage("com.mshd." + m + "..")))   // 本模块内部
                .and(not(resideInAPackage("com.mshd.*.api..")))       // 其他模块的api
                .and(not(resideInAPackage("com.mshd.common.."))))     // 公共技术层
            .check(classes);
    }
}
```

## 2.4 通用设计

**统一响应。**所有接口返回`ApiResponse<T>`，字段为request_id、code、message、data和errors。errors是字段级错误列表，每项含field、segment、reason、hint，hint写处理办法，对应NFR-06“错误提示含字段、原因和处理办法”。

**请求编号。**`RequestIdFilter`读取请求头X-Request-Id，没有则生成UUID，放进日志MDC并写回响应。它是系统内部的追踪编号，和提供方的业务请求编号request_no不是一回事。

**错误码与异常。**业务代码抛出`BizException(ErrorCode, errors)`，由`GlobalExceptionHandler`统一转换。在概要设计表8-4的基础上补了NOT_FOUND（404），用于记录或请求编号不存在。

**时间。**接口时间一律是带时区的ISO 8601字符串，Java中用`OffsetDateTime`接收；数据库DATETIME按北京时间（Asia/Shanghai）保存，JDBC连接参数固定serverTimezone=Asia/Shanghai，避免服务器时区不同造成偏移。

**事务。**服务方法用`@Transactional`。接入时每条明细单独一个事务（REQUIRES_NEW），一条失败只回滚这一条，满足“单条失败不影响同批合法记录”。

**异步处理。**接入用独立线程池ingestExecutor，核心和最大线程都是4（参考环境4vCPU），队列200。队列满时拒绝的批次仍是“已受理”状态，由每分钟运行的恢复任务重新提交，不会丢失。

**审计事件。**写操作发布`AuditEvent`（操作人、动作、对象、请求编号、结果），第1迭代只有一个把事件写进应用日志的监听器，第3迭代由M11接管写库，发布方代码不用改。日志中不出现密码、令牌和访问密钥。

## 2.5 对概要设计的细化与修正

详细设计过程中发现概要设计有几处说法不够具体，或者落到代码时有歧义。下表逐项说明处理，改动都不影响模块划分和表结构的主体。

表2-3 对概要设计的细化与修正

| 序号 | 概要设计的原文或现状 | 问题 | 本文的处理 |
| --- | --- | --- | --- |
| 1 | dict_version含dict_type和version_no；record_version只有一个dict_version_id | 五类字典各有版本时，一个字段说不清用的是哪套字典 | dict_version_id全局递增，代表一次发布后的整套字典状态；version_no为各类型内的序号。字典项的起止版本都引用dict_version_id |
| 2 | M03的子模块“幂等与冲突判定”，幂等键为提供方加请求编号 | ingest_request归M01写，M03判定请求级幂等会跨模块访问数据 | 请求级幂等由M01在自己的表上判定；M03的冲突判定指纠错时的基准版本冲突（迭代2） |
| 3 | ingest_item.result取值为成功、待校核、失败 | 异步处理前明细已入库，需要一个初始状态 | 增加“待处理”；ingest_request.status取值为已受理、处理中、已完成 |
| 4 | 当前版本取时效时间最新者 | 全部版本都待校核时没有“有效版本” | 优先在有效版本中选；没有有效版本时取最新版本，使记录仍能被查到并带待校核标记 |
| 5 | indicator_dict.allowed_units为VARCHAR(100) | 统计需要单位换算系数，程度类指标需要等级取值 | 约定格式“单位:系数”，以逗号分隔，如“平方米:1,平方公里:1000000”；程度类指标存等级取值 |
| 6 | 外部系统用独立令牌 | 表中没有令牌字段 | 外部系统账户account_type为SYSTEM，访问密钥的SHA-256摘要存password_hash，人员账户存BCrypt哈希 |
| 7 | 输出接口只有取批次，没有确认 | FR-15要求记录发送结果，output_batch有“已确认”状态但无入口 | 增加POST /outputs/{requestNo}/batches/{batchNo}/ack |
| 8 | 设计原则2：模块不跨模块访问他方数据表 | 组合查询、统计和快照要联接记录、版本、事件三张表，经接口逐条取会产生大量单条查询，难以达到NFR-01 | 写操作仍只能由所属模块执行。M05、M07、M08用只读Mapper直接查询M03的表；只读Mapper继承自定义的`ReadOnlyMapper`，不继承带增删改方法的`BaseMapper` |
| 9 | 概要设计第10章：地图服务待选定 | 地图在迭代2 | 第1迭代不涉及，留到迭代2详细设计 |
# 3 接口设计

## 3.1 外部接口

接口统一前缀/api/v1，请求和响应都是UTF-8编码的JSON。第1迭代实现的接口见表3-1，比概要设计第8章多了批次确认和字典查询两个接口。

表3-1 第1迭代外部接口

| 编号 | 方法与路径 | 调用方 | 所需权限 | 模块 |
| --- | --- | --- | --- | --- |
| API-01 | POST /auth/login | 人员 | 无 | M09 |
| API-02 | POST /ingest/requests | 数据提供系统 | ingest:submit | M01 |
| API-03 | POST /ingest/requests/excel | 数据提供系统、灾情管理人员 | ingest:submit | M01 |
| API-04 | GET /ingest/requests/{requestNo} | 数据提供系统、灾情管理人员 | ingest:read | M01 |
| API-05 | GET /ingest/items | 灾情管理人员 | ingest:read | M01 |
| API-06 | GET /records | 灾情管理人员、态势分析人员 | record:read | M05 |
| API-07 | GET /records/{recordId} | 同上 | record:read | M05 |
| API-08 | GET /records/{recordId}/versions | 同上 | record:read | M05 |
| API-09 | GET /statistics | 态势分析人员 | stats:read | M07 |
| API-10 | POST /outputs | 外部数据请求系统 | output:request | M08 |
| API-11 | GET /outputs/{requestNo} | 外部数据请求系统、灾情管理人员 | output:request或output:read | M08 |
| API-12 | GET /outputs/{requestNo}/batches/{batchNo} | 外部数据请求系统 | output:request | M08 |
| API-13 | POST /outputs/{requestNo}/batches/{batchNo}/ack | 外部数据请求系统 | output:request | M08 |
| API-14 | GET /dicts/{type} | 已登录人员 | dict:read | M10 |

人员接口在请求头带`Authorization: Bearer <JWT>`，外部系统带`X-MSHD-Key: <访问密钥>`。外部系统只能查到自己提交的请求，查别人的请求返回403。

### 3.1.1 提交灾情批次（API-02）

请求字段见表3-2。一个批次最多1000条，超出返回INVALID_PARAM，由提供方拆成多个批次。

表3-2 API-02请求字段

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| request_no | string(1..64) | 是 | 提供方的稳定请求编号，同一提供方内唯一，用于幂等 |
| items | array(1..1000) | 是 | 灾情明细 |
| items[].line_no | int ≥1 | 是 | 批内行号，不可重复，逐条结果按它对应 |
| items[].business_code | string | 是 | 36位业务编码，必须是字符串；收到数字类型直接按格式错误处理 |
| items[].indicator_value | string | 否 | 指标值。与description二选一 |
| items[].unit | string | 否 | 单位 |
| items[].description | string | 否 | 两列格式的描述，如“500平方米”，由系统拆成值和单位，原文保留 |
| items[].observed_at | string（带时区） | 否 | 观测时间 |
| items[].reported_at | string（带时区） | 否 | 上报时间 |
| items[].longitude、latitude | number | 否 | 坐标，两者同时出现才有效 |
| items[].coordinate_source | string | 否 | 坐标来源 |

请求和受理结果的例子：

```json
POST /api/v1/ingest/requests
{
  "request_no": "QH-101-20261105-0001",
  "items": [
    {"line_no": 1, "business_code": "632626200206202105220204001010302001",
     "indicator_value": "500", "unit": "平方米", "observed_at": "2021-05-22T09:30:00+08:00"},
    {"line_no": 2, "business_code": "632626200206202105220204001010203001",
     "description": "12人", "reported_at": "2021-05-22T10:00:00+08:00"}
  ]
}

HTTP/1.1 202 Accepted
{
  "request_id": "5b0c9d7e-8f6a-4d0e-9a51-1c2f3e4d5a6b",
  "code": "ACCEPTED", "message": "批次已受理，正在处理",
  "data": {"request_no": "QH-101-20261105-0001", "status": "已受理", "total_count": 2,
           "result_url": "/api/v1/ingest/requests/QH-101-20261105-0001"}
}
```

### 3.1.2 查询批次结果（API-04）

处理完成前返回202和当前进度，完成后全部成功返回200，有失败明细返回207。

表3-3 API-04响应字段

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| request_no、status | string | 请求编号；已受理、处理中、已完成 |
| total_count、success_count、failed_count | int | 完成时success_count加failed_count等于total_count；待校核计入成功 |
| received_at、finished_at | string | 接收和完成时间 |
| items[].line_no | int | 行号 |
| items[].business_code | string | 原样返回提交的编码 |
| items[].result | string | 待处理、成功、待校核、失败 |
| items[].errors[] | array | segment（LENGTH、REGION、UNIT等）、reason、hint |
| items[].record_id、version_no | long、int | 成功或待校核时给出内部记录编号和版本号 |

### 3.1.3 组合查询（API-06）

表3-4 API-06查询参数

| 参数 | 说明 |
| --- | --- |
| mode | live（默认，实时窗口）或all（含窗口外） |
| recent | 24h、7d、30d，只在mode=live下生效，与窗口T取较小者 |
| event_id、region_prefix | 事件；地区码前缀（2、4、6、9或12位） |
| source_code、carrier_code、disaster_type_code、indicator_code | 编码各段，可多选，逗号分隔 |
| quality_status | 有效、待校核 |
| page、size | 页码从1开始；size默认20，最大100 |

响应data为{total, page, size, records[]}，records每项含record_id、business_code、地区名称、地震时间、来源、载体、类别、指标、指标值、单位、时效时间、时效依据、质量状态和版本号。合法的空结果返回200，records为空，total为0。

### 3.1.4 数据请求（API-10、API-12、API-13）

API-10请求体为{request_no, receiver, filter}，filter的字段与API-06的查询参数相同（不含分页）。同一请求方同一request_no：参数相同返回原请求的结果，参数不同返回409。受理成功返回201和{request_no, total_count, batch_count, batch_size}。

API-12返回{batch_no, record_count, records[]}，records每项含business_code、record_id、version_no、指标值、单位、时效时间、解码字段和dict_version。API-13无请求体，把批次标记为已确认，重复确认幂等。

## 3.2 内部接口

模块之间只通过api子包里的接口调用，都是进程内调用。第1迭代的内部接口如下，参数和返回的数据对象都放在各自模块的api包。

```java
// M02 com.mshd.codec.api
public interface CodecApi {
    ValidationResult validateText(String rawCode, String value, String unit, long dictVersionId, OffsetDateTime receivedAt);
    ValidationResult validateMedia(String rawCode, String originalFilename, long dictVersionId); // 迭代2由M06调用
    DecodedCode decode(String businessCode, long dictVersionId);
}
// M03 com.mshd.record.api
public interface RecordApi {
    SaveOutcome saveVersion(SaveCommand cmd);              // 调用方负责事务边界
    Optional<RecordSnapshot> findCurrent(long recordId);
    List<VersionView> listVersions(long recordId);
}
// M04 com.mshd.retention.api
public interface RetentionApi {
    EffectiveTime effectiveTime(OffsetDateTime observed, OffsetDateTime reported, OffsetDateTime received);
    TimeWindow liveWindow(OffsetDateTime now);             // 闭区间[now-T, now]
}
// M09 com.mshd.iam.api
public interface IamApi {
    CurrentUser currentUser();                             // 从安全上下文取当前账户
    boolean hasPermission(long accountId, String permCode);
    DataScope scopeOf(long accountId);                     // 事件集合与地区前缀集合，ALL表示不限
}
// M10 com.mshd.dict.api
public interface DictApi {
    long currentVersionId();
    Optional<RegionItem> region(String regionCode, long versionId);
    Optional<SourceItem> source(String sourceCode, long versionId);
    Optional<CarrierItem> carrier(String carrierCode, long versionId);
    Optional<DisasterTypeItem> disasterType(String typeCode, long versionId);
    Optional<IndicatorItem> indicator(char majorCode, String indicatorCode, long versionId);
    Set<String> levelValues(long versionId);
    int currentWindowDays();
}
```

第1迭代的调用关系是：M01调用M02、M03、M04；M05调用M02、M03、M04、M09；M07调用M04、M09、M10；M08调用M02、M04、M09；M02、M03、M04调用M10。与概要设计表5-1相比有两处变化。一是时效时间由M01调用M04算好，放进SaveCommand交给M03，M03不调用M04；否则迭代2的归档（M04调用M03更新归档状态）会和它形成环。二是M05和M08增加了对M02的依赖，用来展示解码结果。调整后依赖图仍然没有环。
# 4 模块详细设计

本章按模块编号逐个说明。每个模块包含类设计、关键方法、动态交互和算法四部分，必要时补充决策表、状态图和局部数据结构。类图只画与本迭代有关的属性和方法，getter、setter和构造方法省略。

## 4.1 M01 灾情接入模块

### 4.1.1 类设计

接入采用“先持久化、后异步处理”的结构：控制器只做受理，逐条处理交给后台线程。不同来源的输入（JSON、Excel，以后还有数据库）由`IngestAdapter`的不同实现转换成统一的`RawItem`列表，新增通道只增加实现类，符合开放封闭原则。类图见图4-1。

![图4-1 M01灾情接入类图](图/cls_m01.png)

图4-1 M01灾情接入类图

表4-1 M01的类

| 类 | 版型 | 职责 |
| --- | --- | --- |
| IngestController | boundary | API-02至API-05；解析请求，调用IngestService，组装响应 |
| IngestService | control | 受理：参数检查、幂等判定、保存请求和明细、提交异步任务；查询结果 |
| IngestAdapter | 接口 | 把一种输入转换成`List<RawItem>`；实现类JsonIngestAdapter、ExcelIngestAdapter |
| ValueUnitSplitter | 工具 | 把两列格式的描述拆成指标值和单位，原文保留 |
| ContentHasher | 工具 | 把明细规范化后计算SHA-256摘要，供幂等判定 |
| IngestWorker | control | 后台逐条处理：拆分、校验、计算时效、保存版本、更新计数 |
| ItemProcessor | control | 处理一条明细，单独一个事务（REQUIRES_NEW） |
| IngestRecoveryJob | control | 每分钟扫描未完成的请求重新提交，处理重启和线程池拒绝 |
| IngestRequest、IngestItem | entity | 对应ingest_request、ingest_item |
| IngestRequestMapper、IngestItemMapper | 数据访问 | 两张表的读写 |

### 4.1.2 关键方法设计

表4-2 M01关键方法

| 方法 | 说明 |
| --- | --- |
| `AcceptResult IngestService.accept(long providerId, String requestNo, Channel channel, List<RawItem> items)` | 前置：providerId有ingest:submit权限；1≤items≤1000；line_no不重复。后置：返回NEW时请求和全部明细已提交到数据库，明细result为待处理；返回REPLAY时数据库不变；内容不同抛出CONFLICT |
| `void IngestWorker.process(long ingestId)` | 前置：请求状态为已受理或处理中。后置：所有明细不再是待处理；状态为已完成；success_count+failed_count=total_count。可重复执行：已处理的明细跳过 |
| `ItemOutcome ItemProcessor.processItem(IngestItem item, long providerId)` | 一条明细的完整处理，事务内同时写版本和明细结果，两者要么都成功要么都不写 |
| `List<RawItem> ExcelIngestAdapter.read(InputStream in)` | 按表头名称识别列；编码单元格若为数值类型，该行记为格式错误，不尝试还原（前导零和科学计数法无法可靠恢复，对应NFR-07） |
| `Split ValueUnitSplitter.split(String description)` | 匹配“数值＋单位”，如“500平方米”得到(500, 平方米)；不能识别时整体作为值、单位为空；空串返回空 |

`ValueUnitSplitter`使用的正则为`^\s*([+-]?\d+(?:\.\d+)?)\s*(\S.*?)?\s*$`，第1组是数值，第2组是单位。负号也拆出来，是否合法交给M02判断，拆分本身不做业务判断。

### 4.1.3 幂等判定

请求级幂等由M01在ingest_request上判定，判定依据是(provider_id, request_no)唯一约束和内容摘要。

表4-3 接入请求幂等决策表

| 条件与动作 | 规则1 | 规则2 | 规则3 |
| --- | --- | --- | --- |
| 同一提供方已有该request_no | 否 | 是 | 是 |
| 内容摘要与已有请求相同 | — | 是 | 否 |
| 新建请求和明细，返回202 | √ | | |
| 不写库，返回原请求的当前结果 | | √ | |
| 返回409 CONFLICT | | | √ |

内容摘要的规范化：按line_no排序，字段名排序，字符串去掉首尾空白，再序列化为紧凑JSON后取SHA-256。所以仅空白不同的重传算同一内容。两个请求并发提交同一request_no时，第二个插入会违反唯一约束，捕获`DuplicateKeyException`后按规则2或3重新判定。

### 4.1.4 动态设计

批量接入的交互见图4-2。受理和处理是两个阶段：受理阶段同步返回202，处理阶段在线程池中进行，提供方用请求编号查询结果。这样提交接口的响应时间与批次大小基本无关，NFR-02的“接收确认”和“60秒内终态”分开满足。

![图4-2 批量接入顺序图](图/seq_ingest.png)

图4-2 批量接入顺序图

接入请求和明细的状态变化见图4-3。

![图4-3 接入请求与明细状态图](图/st_ingest.png)

图4-3 接入请求与明细状态图

### 4.1.5 算法

```pdl
PROCEDURE accept(providerId, requestNo, channel, items)
  IF items 为空 OR items 条数 > 1000 OR line_no 有重复 THEN 抛出 INVALID_PARAM
  h ← ContentHasher.hash(items)
  old ← ingestRequestMapper.findByProviderAndNo(providerId, requestNo)
  IF old 存在 THEN
     IF old.contentHash = h THEN RETURN REPLAY(old) ELSE 抛出 CONFLICT
  开始事务
     插入 ingest_request(状态=已受理, total=条数, success=0, failed=0, received_at=now)
        捕获唯一约束冲突 → 回滚, 重新执行本过程的“old 存在”分支
     批量插入 ingest_item(行号, 原始编码, 原始载荷JSON, result=待处理)
  提交事务
  提交后发布 IngestAcceptedEvent(ingestId)   -- 监听器把 process(ingestId) 放进线程池
  RETURN NEW(ingestId)
END

PROCEDURE process(ingestId)
  req ← 按编号读取请求; 将状态置为处理中
  FOR EACH item IN 按 line_no 升序读取 result=待处理 的明细 DO
     TRY
        outcome ← ItemProcessor.processItem(item, req.providerId)   -- 独立事务
     CATCH 未预期异常 e
        在新事务中把 item 记为 失败(segment=SYSTEM, reason=处理异常, 请凭请求编号重试)
        记录错误日志(ingestId, line_no, e)
  END FOR
  在一个事务中: 按明细结果重新统计 success、failed, 状态=已完成, finished_at=now
  发布审计事件(INGEST, ingestId, 结果)
END

PROCEDURE processItem(item, providerId)       -- REQUIRES_NEW
  raw ← 解析 item.rawPayload
  IF raw.description 非空 AND raw.indicatorValue 为空 THEN
     (value, unit) ← ValueUnitSplitter.split(raw.description)
  ELSE (value, unit) ← (raw.indicatorValue, raw.unit)
  dv ← dictApi.currentVersionId()
  vr ← codecApi.validateText(raw.businessCode, value, unit, dv, item.receivedAt)
  IF vr.level = HARD THEN
     更新 item: result=失败, error_segment, error_reason; RETURN 失败
  et ← retentionApi.effectiveTime(raw.observedAt, raw.reportedAt, item.receivedAt)
  quality ← (vr.level = WARN OR et.future) ? 待校核 : 有效
  saved ← recordApi.saveVersion(SaveCommand(raw, value, vr.valueNum, vr.unit, et, quality, dv, providerId))
  更新 item: result=(quality=有效 ? 成功 : 待校核), version_id=saved.versionId, 待校核时写原因
  RETURN item.result
END
```

计数在最后按明细结果重新统计，而不是每处理一条加一，这样process被恢复任务重复执行时计数仍然正确。

### 4.1.6 局部数据结构与限制

`RawItem`是适配器的统一输出，字段为lineNo、businessCode、indicatorValue、unit、description、observedAt、reportedAt、longitude、latitude、coordinateSource，全部按字符串保存原文，时间在处理时才解析，解析失败按时间格式错误处理。原始载荷以JSON存入ingest_item.raw_payload，异常校核时可以对照原始输入。

表4-4 M01的设计限制

| 项目 | 取值 | 理由 |
| --- | --- | --- |
| 每批最多条数与请求体大小 | 1000条，5MB | 与NFR-02的参考批次一致；超出时返回INVALID_PARAM并提示拆分 |
| Excel文件大小 | 10MB | 足够1000行；超出提示拆分 |
| Excel列识别 | 按表头名称：业务编码、指标值、单位、描述、观测时间、上报时间、经度、纬度、坐标来源 | 两列格式只需“业务编码、描述” |
| 线程池 | 4线程、队列200 | 参考环境4vCPU；批次级并行，批内顺序处理 |
| 恢复任务 | 每分钟扫描已受理超过1分钟或处理中超过5分钟的请求 | 处理重启、线程池拒绝 |

## 4.2 M02 编码校验与解码模块

### 4.2.1 类设计

M02没有状态，不写业务数据。36位编码先由`MshdCode.parse`拆成值对象，再交给一串校验规则依次检查。规则分为三类：结构规则检查长度和字符，字典规则检查各码段，内容规则检查指标值、单位和文件类型。规则实现同一个`ValidationRule`接口，`CodeValidator`按顺序调用，新增规则只需增加实现类。类图见图4-4。

![图4-4 M02编码校验与解码类图](图/cls_m02.png)

图4-4 M02编码校验与解码类图

表4-5 M02的类

| 类 | 职责 |
| --- | --- |
| MshdCode | 不可变值对象，保存36位原码和各段：regionCode(12)、quakeTime(14)、sourceCode(3)、carrierCode(1)、majorCode(1)、subCode(2)、indicatorCode(3)。全部是String，前导零不会丢失 |
| CodeSegment | 枚举：LENGTH、CHARSET、FORMAT、REGION、QUAKE_TIME、SOURCE、CARRIER、DISASTER_TYPE、INDICATOR、VALUE、UNIT、FILE_NAME、FILE_TYPE |
| ValidationRule | 接口：`void check(ValidationContext ctx)`，发现问题时向ctx添加硬错误或语义警告 |
| StructureRule | 长度必须为36，字符必须全为数字 |
| DictionaryRule | 地区、地震时间、来源、载体、灾情类别、指标六段，逐段检查，一次返回所有错误段 |
| TextContentRule | 文字载体：指标值必填；按指标的值类型检查数值、单位、等级 |
| MediaContentRule | 媒体载体：文件名须含同一编码；扩展名须在载体允许列表内 |
| ValueTypeChecker | 按值类型（COUNT、DECIMAL、MAGNITUDE、INTENSITY、LEVEL、TEXT、DATETIME）检查值和单位 |
| CodeValidator | 组织规则链：结构规则失败即停止；字典规则收集全部错误；有硬错误时不做内容检查 |
| ValidationResult | level（PASS、WARN、HARD）、errors（SegmentError列表）、valueNum（BigDecimal）、unit |
| CodeDecoder | 按字典版本把编码译成名称，返回DecodedCode |
| DecodedCode | 地区五级名称、地震时间、来源大类和名称、载体名称、类别大类和子类名称、指标名称、所用字典版本 |

### 4.2.2 校验分级决策表

校验结果分三级，对应需求规格4.1.4节和概要设计原则7。表4-6列出全部规则，“—”表示该条件不影响结果。时效时间超前由M04判断，放在表中是为了把待校核的全部来源列全。

表4-6 校验分级决策表

| 条件与动作 | R1 | R2 | R3 | R4 | R5 | R6 | R7 | R8 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| C1 长度为36且全为数字 | 否 | 是 | 是 | 是 | 是 | 是 | 是 | 是 |
| C2 六个码段都合法 | — | 否 | 是 | 是 | 是 | 是 | 是 | 是 |
| C3 载体 | — | — | 文字 | 文字 | 文字 | 媒体 | 媒体 | 媒体 |
| C4 文字有指标值／媒体文件名编码一致 | — | — | 否 | 是 | 是 | 否 | 是 | 是 |
| C5 值和单位符合指标／扩展名符合载体 | — | — | — | 否 | 是 | — | 否 | 是 |
| A1 失败，进入异常队列 | √ | √ | √ | | | √ | | |
| A2 入库，标记待校核 | | | | √ | 注 | | √ | 注 |
| A3 入库，标记有效 | | | | | √ | | | √ |

注：R5、R8在M04判定时效时间晚于接收时间5分钟以上时改为A2。

### 4.2.3 校验算法

`CodeValidator.validate`的伪代码如下，对应的流程图见图4-5。

```pdl
PROCEDURE validateText(raw, value, unit, dv, receivedAt) RETURNS ValidationResult
  IF raw 为空 OR 长度(raw) ≠ 36 THEN RETURN HARD(LENGTH, "长度为n位，应为36位")
  IF raw 含非数字字符 THEN RETURN HARD(CHARSET, "含非数字字符")
  c ← MshdCode.parse(raw)
  errors ← 空列表
  IF dict.region(c.regionCode, dv) 不存在 THEN 加入 (REGION, 地区码不在字典)
  IF c.quakeTime 不是有效的 yyyyMMddHHmmss THEN 加入 (QUAKE_TIME, 不是有效日期时间)
  ELSE IF c.quakeTime 晚于 receivedAt THEN 加入 (QUAKE_TIME, 地震时间晚于接收时间)
  IF dict.source(c.sourceCode, dv) 不存在 THEN 加入 (SOURCE, …)
  IF dict.carrier(c.carrierCode, dv) 不存在 THEN 加入 (CARRIER, …)
  IF dict.disasterType(c.majorCode + c.subCode, dv) 不存在 THEN 加入 (DISASTER_TYPE, …)
  ind ← dict.indicator(c.majorCode, c.indicatorCode, dv)
  IF ind 不存在 THEN 加入 (INDICATOR, 指标不适用于该大类)
  IF errors 非空 THEN RETURN HARD(errors)
  IF c.carrierCode ≠ "0" THEN RETURN HARD(CARRIER, "非文字载体须随附媒体文件")
  IF value 为空 THEN RETURN HARD(VALUE, "缺少指标值")
  RETURN ValueTypeChecker.check(ind, trim(value), unit)
END

PROCEDURE ValueTypeChecker.check(ind, value, unit) RETURNS ValidationResult
  CASE ind.valueType OF
    TEXT, DATETIME: RETURN PASS
    LEVEL: IF value ∈ 等级字典 THEN RETURN PASS ELSE RETURN WARN(VALUE, 不是等级字典值)
    其他数值类型:
      num ← 解析为 BigDecimal; 失败则 RETURN WARN(VALUE, 不是数值)
      IF unit 为空 THEN
         IF ind.defaultUnit 为空 THEN RETURN WARN(UNIT, 缺少单位) ELSE unit ← ind.defaultUnit
      IF unit ∉ ind.allowedUnits THEN RETURN WARN(UNIT, 单位不适用于该指标)
      IF num < 0 THEN RETURN WARN(VALUE, 数值为负)
      IF valueType = COUNT AND num 不是整数 THEN RETURN WARN(VALUE, 应为整数)
      IF valueType = MAGNITUDE AND num > 10 THEN RETURN WARN(VALUE, 震级超出范围)
      IF valueType = INTENSITY AND (num ∉ [1,12] OR 不是整数) THEN RETURN WARN(VALUE, 烈度超出范围)
      RETURN PASS(num, unit)
  END CASE
END
```

![图4-5 编码校验流程图](图/flow_validate.png)

图4-5 编码校验流程图

字典规则不在第一个错误处停止，而是一次检查完六个码段。这样提供方一次就能看到所有错误段（如来源、载体、类别同时写错），不用反复提交。结构规则失败时必须停止，因为长度不对就无法按位置拆分。

### 4.2.4 指标值类型

每个指标的值类型、允许单位和缺省单位登记在indicator_dict中（初始数据见5.4节）。值类型决定检查方式：

表4-7 指标值类型

| 值类型 | 检查 | 适用指标 |
| --- | --- | --- |
| COUNT | 非负整数；缺单位时用缺省单位 | 受灾人数（人）、受灾设施数（个、处、座、条、台） |
| DECIMAL | 非负数值；必须有允许的单位 | 一般损坏面积、严重损坏面积、震源深度、灾害损失 |
| MAGNITUDE | 0至10，单位“级”或“M” | 震级 |
| INTENSITY | 1至12的整数，单位“度” | 烈度 |
| LEVEL | 属于程度等级字典：无、轻微、中等、严重、特别严重 | 四个“受灾程度” |
| TEXT、DATETIME | 只检查非空，原文保存 | 地理位置、时间、受灾范围、灾害范围 |

程度等级的五个取值是本设计的假设，需求材料没有给出，放在字典中可以由管理员调整。

### 4.2.5 解码

`CodeDecoder.decode(businessCode, dictVersionId)`按记录保存时所用的字典版本解码，所以字典以后变更也不影响历史记录的解释（FR-17）。样例632626200206202105220204001010302001的解码结果为：青海省果洛藏族自治州玛多县黄河乡果洛新村；2021-05-22 02:04:00；业务报送／后方地震应急指挥部；文字；房屋破坏／砖木；一般损坏面积。某段在该字典版本中找不到时（只会出现在字典数据被人为删改后），该段显示“未知（字典版本n无此码）”，不抛异常，详情页照常显示其他字段。
## 4.3 M03 记录与版本管理模块

### 4.3.1 类设计

M03是disaster_record、record_version、earthquake_event三张表唯一的写入方。第1迭代只实现保存版本和选择当前版本，补正和纠错在迭代2加到同一个服务中。类图见图4-6。

![图4-6 M03记录与版本管理类图](图/cls_m03.png)

图4-6 M03记录与版本管理类图

表4-8 M03的类

| 类 | 职责 |
| --- | --- |
| RecordService | 实现RecordApi。保存版本、读取当前快照和版本列表 |
| EventRegistrar | 按26位震情码查找或登记地震事件，并发安全 |
| VersionSelector | 纯函数：在一条记录的全部版本中选出当前版本 |
| SaveCommand | 输入：业务编码、原始描述、指标值、数值、单位、观测/上报/接收时间、时效时间与依据、质量状态、字典版本、坐标、操作者 |
| SaveOutcome | 输出：recordId、versionId、versionNo、是否成为当前版本 |
| DisasterRecord、RecordVersion、EarthquakeEvent | 实体，对应三张表 |
| RecordMapper、VersionMapper、EventMapper | 数据访问，见5.3节 |

### 4.3.2 关键方法设计

表4-9 M03关键方法

| 方法 | 说明 |
| --- | --- |
| `SaveOutcome saveVersion(SaveCommand cmd)` | 前置：编码已通过M02校验；调用方已开启事务。后置：record_version新增一行，version_no等于该记录原最大版本号加1；current_version_id按VersionSelector的规则更新；业务编码对应的逻辑记录有且只有一条 |
| `long EventRegistrar.findOrCreate(String quakeCode, String regionCode, LocalDateTime occurredAt, Coordinate c)` | 按quake_code查找，不存在则插入；并发插入时依靠唯一约束，捕获冲突后重新查询。坐标只在事件原来没有坐标时补写 |
| `Long VersionSelector.select(List<VersionKey> versions)` | 输入每个版本的(versionId, versionNo, effectiveAt, quality)，返回选中版本的versionId。规则见表4-10，空列表返回null |

### 4.3.3 当前版本选择

表4-10 当前版本选择决策表

| 条件与动作 | 规则1 | 规则2 |
| --- | --- | --- |
| 存在质量为有效的版本 | 是 | 否 |
| 在有效版本中取时效时间最大者，相同时取版本号大者 | √ | |
| 在全部版本中取时效时间最大者，相同时取版本号大者 | | √ |

迟到报送是这条规则要处理的典型情况：v2比v1晚到，但观测时间更早，当前版本仍是v1，v2保存在历史中。较新的版本如果待校核，也不会把已经有效的旧版本挤下去，统计口径因此保持稳定。

### 4.3.4 动态设计与算法

单条明细从校验到保存的交互见图4-7，它是图4-2中“逐条处理”一步的展开。

![图4-7 单条明细保存顺序图](图/seq_save.png)

图4-7 单条明细保存顺序图

```pdl
PROCEDURE saveVersion(cmd)                       -- 在调用方的事务中执行
  code ← MshdCode.parse(cmd.businessCode)
  eventId ← EventRegistrar.findOrCreate(code.前26位, code.regionCode, code.quakeTime, cmd.coordinate)
  rec ← recordMapper.selectByBusinessCodeForUpdate(cmd.businessCode)     -- 行锁
  IF rec 不存在 THEN
     TRY 插入 disaster_record(业务编码, eventId, 来源, 载体, 类别, 指标, current_version_id=NULL)
     CATCH 唯一约束冲突: 另一事务刚插入 → 重新 selectByBusinessCodeForUpdate
  nextNo ← versionMapper.maxVersionNo(rec.recordId) + 1         -- 空则为 1
  插入 record_version(rec.recordId, nextNo, change_type=报送, 值, 数值, 单位, 原始描述,
                      观测/上报/接收时间, 时效时间与依据, 质量状态, archive_state=实时, 字典版本)
  keys ← versionMapper.listKeys(rec.recordId)    -- (versionId, versionNo, effectiveAt, quality)
  cur ← VersionSelector.select(keys)             -- 返回选中版本的 versionId
  IF cur ≠ rec.currentVersionId THEN 更新 disaster_record.current_version_id ← cur
  RETURN SaveOutcome(rec.recordId, 新版本编号, nextNo, cur = 新版本编号)
END
```

同一业务编码的两个版本并发保存时，`SELECT ... FOR UPDATE`锁住disaster_record的那一行，第二个事务等第一个提交后再取最大版本号，版本号不会重复；(record_id, version_no)唯一约束作为最后一道保护。加锁顺序固定为事件、记录、版本，不同事务不会交叉等待形成死锁。

## 4.4 M04 时效与归档模块（第1迭代部分）

### 4.4.1 类设计

第1迭代实现两个纯计算类，归档任务留到迭代2。

表4-11 M04的类

| 类 | 职责 |
| --- | --- |
| RetentionService | 实现RetentionApi |
| EffectiveTimeCalculator | 按观测、上报、接收的优先顺序确定时效时间和依据，判断是否超前 |
| LiveWindowProvider | 读取M10的窗口天数T，计算闭区间[now-T, now] |
| EffectiveTime | 值对象：at、basis（观测、上报、接收）、future |
| TimeWindow | 值对象：lower、upper，方法`contains(t)`判断lower≤t≤upper |

### 4.4.2 时效时间决策表

表4-12 时效依据决策表

| 条件与动作 | 规则1 | 规则2 | 规则3 |
| --- | --- | --- | --- |
| 有观测时间 | 是 | 否 | 否 |
| 有上报时间 | — | 是 | 否 |
| 时效时间取观测时间，依据为“观测” | √ | | |
| 时效时间取上报时间，依据为“上报” | | √ | |
| 时效时间取接收时间，依据为“接收” | | | √ |

确定时效时间后再判断是否超前：时效时间晚于接收时间加5分钟，future为真，记录待校核。5分钟用来容忍提供方与本系统的时钟误差，是本设计的取值。

### 4.4.3 实时窗口

```pdl
PROCEDURE liveWindow(now) RETURNS TimeWindow
  T ← dictApi.currentWindowDays()          -- 缓存60秒，策略变更最迟1分钟生效
  RETURN TimeWindow(lower = now − T 天, upper = now)
END
```

查询时把窗口转换成条件`v.effective_at BETWEEN :lower AND :upper`。BETWEEN两端都包含，正好是需求要求的闭区间。窗口在每次查询时用当时的now计算，不依赖归档任务是否运行过，这是FR-08“逻辑筛选独立于物理归档”的实现方式。

## 4.5 M05 查询与详情模块

### 4.5.1 类设计

M05只读。组合查询由一条SQL完成，权限范围由M09给出后转换成SQL条件，列表和详情用同一个转换器，保证两者看到的数据一致。类图见图4-8。

![图4-8 M05查询与详情类图](图/cls_m05.png)

图4-8 M05查询与详情类图

表4-13 M05的类

| 类 | 职责 |
| --- | --- |
| RecordQueryController | API-06至API-08 |
| RecordQueryService | 组装查询条件，调用只读Mapper，补充解码名称 |
| QueryFilter | 查询条件值对象，构造时校验：编码参数只能是数字串；region_prefix长度只能是2、4、6、9、12 |
| ScopeConditionBuilder | 把DataScope转换成SQL片段和参数；DataScope为ALL时不加条件，为空时直接返回空结果 |
| RecordQueryMapper | 只读Mapper，XML中写组合查询和计数SQL |
| RecordRow、RecordDetail、VersionView | 列表行、详情、版本历史的视图对象 |

### 4.5.2 组合查询SQL

```sql
SELECT r.record_id, r.business_code, e.region_code, e.occurred_at,
       r.source_code, r.carrier_code, r.disaster_type_code, r.indicator_code,
       v.version_no, v.indicator_value, v.unit, v.effective_at, v.effective_basis, v.quality_status
FROM disaster_record r
JOIN record_version v   ON v.version_id = r.current_version_id
JOIN earthquake_event e ON e.event_id = r.event_id
WHERE 1 = 1
  <if mode = live>        AND v.effective_at BETWEEN #{lower} AND #{upper}  </if>
  <if eventId>            AND r.event_id = #{eventId}                       </if>
  <if regionPrefix>       AND e.region_code LIKE CONCAT(#{regionPrefix}, '%') </if>
  <if sourceCodes>        AND r.source_code IN (...)                        </if>
  <if carrierCodes>       AND r.carrier_code IN (...)                       </if>
  <if typeCodes>          AND r.disaster_type_code IN (...)                 </if>
  <if indicatorCodes>     AND r.indicator_code IN (...)                     </if>
  <if qualityStatus>      AND v.quality_status = #{qualityStatus}           </if>
  <scope>                 AND (r.event_id IN (...) OR e.region_code LIKE 'p1%' OR ...) </scope>
ORDER BY v.effective_at DESC, r.record_id DESC
LIMIT #{size} OFFSET #{offset}
```

几点说明：条件之间是AND（FR-10）；所有参数用#{}绑定，地区前缀在QueryFilter中已校验为纯数字，不会拼进SQL；排序加上record_id，时效时间相同时顺序也是确定的，翻页不会重复或遗漏（稳定分页）。计数SQL用同样的WHERE。分页用OFFSET，第1迭代够用；如果以后出现很深的翻页，再改为按(effective_at, record_id)的游标分页。

### 4.5.3 动态设计

![图4-9 组合查询顺序图](图/seq_query.png)

图4-9 组合查询顺序图

详情（API-07）先按record_id读记录，用同一个ScopeConditionBuilder检查是否在范围内，不在范围内返回403。然后读当前版本，调用`CodecApi.decode`按该版本的字典版本解码，再附上版本历史。版本历史（API-08）按version_no升序返回，每个版本带变更类型、值、单位、时效时间、质量状态和接收时间。
## 4.6 M07 统计与地图模块（第1迭代部分）

### 4.6.1 类设计

表4-14 M07的类

| 类 | 职责 |
| --- | --- |
| StatsController | API-09，参数为筛选条件（同API-06）和分组维度group_by（event、province、city、county、source、disaster_type） |
| StatsService | 执行分组查询，单位换算后合并，生成口径说明 |
| StatsQueryMapper | 只读Mapper：数量类分组求和、程度类分布计数 |
| UnitNormalizer | 按indicator_dict中“单位:系数”把数值换算到基准单位；计数类不换算 |
| StatRow、StatResult | 统计行（来源、分组键与名称、类别、指标、基准单位、记录数、合计）；结果含行列表和口径说明 |

### 4.6.2 统计算法

数量必须先按单位分组，再换算合并。如果直接在SQL里对value_num求和，“0.5平方公里”和“300平方米”会被当成0.5加300。

```sql
SELECT r.source_code, <分组列> AS group_key, r.disaster_type_code, r.indicator_code, v.unit,
       COUNT(*) AS record_count, SUM(v.value_num) AS total, MAX(v.received_at) AS last_received
FROM disaster_record r
JOIN record_version v   ON v.version_id = r.current_version_id
JOIN earthquake_event e ON e.event_id = r.event_id
WHERE v.quality_status = '有效' AND v.value_num IS NOT NULL
  AND <与4.5.2节相同的窗口、筛选和范围条件>
GROUP BY r.source_code, group_key, r.disaster_type_code, r.indicator_code, v.unit
-- <分组列>：event→r.event_id；province→LEFT(e.region_code,2)；city→LEFT(e.region_code,4)；county→LEFT(e.region_code,6)
```

```pdl
PROCEDURE aggregate(filter, groupBy) RETURNS StatResult
  rows ← statsQueryMapper.sumByUnit(filter, groupBy, scope, window)
  merged ← 空映射, 键为 (来源, 分组键, 类别, 指标, 基准单位)
  FOR EACH row IN rows DO
     (value, baseUnit) ← UnitNormalizer.normalize(row.indicator, row.total, row.unit)
     merged[键].total += value; merged[键].recordCount += row.recordCount
  END FOR
  levelRows ← statsQueryMapper.countLevels(filter, groupBy, scope, window)   -- 程度类按取值计数
  为分组键补名称（地区前缀取地区字典中任一匹配行的省、市、县名称）
  caliber ← 口径说明(当前有效版本, 待校核与异常不计入, 按来源分列, 换算单位, 窗口, 数据截至时间)
  RETURN StatResult(merged 按来源和分组键排序, levelRows, caliber)
END
```

统计口径的几条规则来自需求规格4.1.2和4.1.4节：每个业务编码只取当前有效版本；待校核和异常记录不计入；不同来源分列，不做跨来源合计，因为同一区域可能被不同来源重复观测，去重规则未定义；计数类指标的单位（个、处、座）含义不同，不换算，分行展示。口径说明随结果一起返回，前端在图表下方显示。

## 4.7 M08 数据请求输出模块（第1迭代部分）

### 4.7.1 类设计

表4-15 M08的类

| 类 | 职责 |
| --- | --- |
| OutputController | API-10至API-13 |
| OutputService | 受理请求、幂等判定、生成快照、查询结果、取批次、确认 |
| SnapshotBuilder | 用一条INSERT…SELECT把满足条件的当前有效版本写入output_item，再按每批500条划分批次 |
| OutputRequest、OutputBatch、OutputItem | 实体，对应三张表 |
| OutputMapper、OutputSnapshotMapper | 数据访问；后者含只读查询M03表的快照SQL |

### 4.7.2 算法

```pdl
PROCEDURE createOutput(requesterId, requestNo, receiver, filter)
  h ← SHA-256(规范化JSON(filter, receiver))
  old ← outputMapper.find(requesterId, requestNo)
  IF old 存在 THEN IF old.paramsHash = h THEN RETURN old ELSE 抛出 CONFLICT
  scope ← iamApi.scopeOf(requesterId)
  开始事务
     插入 output_request(状态=生成中, snapshot_at=now, filter_json, receiver, params_hash=h)
     INSERT INTO output_item(output_id, version_id)
        SELECT :outputId, r.current_version_id FROM … WHERE 质量=有效 AND 筛选 AND 范围 AND 窗口
     n ← 插入的行数
     FOR i ← 1 TO ceil(n / 500) DO
        插入 output_batch(batch_no=i, record_count=min(500, n−500(i−1)), 状态=待发送)
        UPDATE output_item SET batch_id=该批次 WHERE output_id=:outputId AND batch_id IS NULL
               ORDER BY version_id LIMIT 500
     END FOR
     更新 output_request: total_count=n, 状态=(n=0 ? 已完成 : 已就绪)
  提交事务
  RETURN output_request
END

PROCEDURE getBatch(requesterId, requestNo, batchNo)
  req ← 查询请求; 不存在 → NOT_FOUND; req.requesterId ≠ requesterId → FORBIDDEN
  batch ← 查询批次; 记录 ← 按 output_item.version_id 读取版本、记录与事件, 并解码
  IF batch.状态 = 待发送 THEN 更新为 已发送, sent_at=now
  RETURN 批次与记录
END

PROCEDURE ack(requesterId, requestNo, batchNo)
  校验同 getBatch; IF batch.状态 ≠ 已确认 THEN 更新为 已确认, ack_at=now
  IF 该请求全部批次已确认 THEN output_request.状态 ← 已完成
END
```

快照保存的是version_id而不是查询条件，所以请求方几天后再取同一批次，拿到的仍然是请求那一刻的数据，后到的新版本不会混进来；迭代2的重试也沿用这份快照（FR-15）。

### 4.7.3 动态设计

![图4-10 数据请求与分批获取顺序图](图/seq_output.png)

图4-10 数据请求与分批获取顺序图

![图4-11 输出请求与批次状态图](图/st_output.png)

图4-11 输出请求与批次状态图

## 4.8 M09 账户与权限模块

### 4.8.1 类设计

人员和外部系统是两种认证方式，经过各自的过滤器后都变成Spring Security的认证对象，后面的权限检查不再区分。类图见图4-12。

![图4-12 M09账户与权限类图](图/cls_m09.png)

图4-12 M09账户与权限类图

表4-16 M09的类

| 类 | 职责 |
| --- | --- |
| AuthController | API-01登录 |
| AuthService | 校验用户名密码，签发JWT，更新最后登录时间 |
| JwtTokenService | 签发和解析JWT（HS256，有效期2小时），载荷含账户编号和权限编码 |
| JwtAuthFilter | 解析Authorization头；账户状态经60秒缓存核对，停用后最迟1分钟失效 |
| ApiKeyAuthFilter | 解析X-MSHD-Key，取SHA-256后查SYSTEM账户 |
| PermissionService | 账户的权限编码集合（经角色汇总），缓存60秒 |
| ScopeService | 读取data_scope中当前生效的行，生成DataScope |
| DataScope | 值对象：all、eventIds、regionPrefixes；方法`allows(eventId, regionCode)` |
| Account、Role、DataScopeRow | 实体 |

方法级权限用注解声明，如`@PreAuthorize("hasAuthority('record:read')")`，控制器方法上必须有，ArchUnit检查所有`@RestController`的公开方法都带该注解（登录接口除外）。

### 4.8.2 登录算法

参照课件中`LoginManager.login()`的设计方式，登录的分支用伪代码表示如下，交互见图4-13。

```pdl
PROCEDURE login(username, password) RETURNS LoginResult
  IF username 为空串 OR password 为空串 THEN 抛出 INVALID_PARAM(为空的字段)
  acc ← accountMapper.findByUsername(username)
  IF acc 不存在 OR acc.accountType ≠ STAFF OR NOT BCrypt.matches(password, acc.passwordHash) THEN
     发布审计事件(LOGIN, username, 失败)
     抛出 UNAUTHENTICATED("用户名或密码错误")      -- 不提示是哪一项错，避免探测账户
  IF acc.status ≠ 启用 THEN 抛出 UNAUTHENTICATED("账户已停用，请联系系统管理员")
  perms ← permissionService.permsOf(acc.id)
  token ← jwtTokenService.issue(acc.id, perms, 2 小时)
  更新 acc.last_login_at ← now; 发布审计事件(LOGIN, acc.id, 成功)
  RETURN LoginResult(token, 过期时间, 用户名, 角色, 权限)
END
```

![图4-13 登录顺序图](图/seq_login.png)

图4-13 登录顺序图

### 4.8.3 权限矩阵

表4-17 角色与权限

| 权限编码 | 数据提供系统 | 灾情管理人员 | 态势分析人员 | 外部数据请求系统 | 系统管理员 |
| --- | --- | --- | --- | --- | --- |
| ingest:submit | √ | √（Excel导入） | | | |
| ingest:read | √（仅本方请求） | √ | | | |
| record:read | | √ | √ | | |
| stats:read | | | √ | | |
| output:request | | | | √ | |
| output:read | | √ | | | |
| dict:read | | √ | √ | | √ |
| account:manage、dict:manage | | | | | √ |

灾情管理人员需要统计时，按需求规格的约定同时赋予态势分析人员角色，权限取并集。数据范围按data_scope计算：一行的event_id和region_prefix都为空表示不限范围；否则事件编号和地区前缀之间是“或”的关系，任一命中即可见。没有任何生效范围行的人员账户看不到灾情数据。

## 4.9 M10 字典与策略模块（第1迭代部分）

### 4.9.1 类设计

表4-18 M10的类

| 类 | 职责 |
| --- | --- |
| DictQueryService | 实现DictApi；按字典版本查字典项 |
| SmallDictCache | 来源、载体、类别、指标、等级五类小字典（合计约70项）启动时全量载入内存 |
| RegionCache | 地区字典按需缓存：Caffeine，键为(地区码, 字典版本)，最多10万项 |
| RegionDictImporter | 从region_code.xls流式导入地区字典 |
| PolicyService | 读取当前生效的时效策略，缓存60秒，没有策略时返回课程默认值30天 |
| DictVersion、RegionItem等 | 实体 |

地区字典约58.9万行，若全部载入内存，按每行约300字节的对象开销估算要180MB左右，在8GB的参考环境中能放下，但启动慢且多数地区码用不到，所以采用按需缓存。灾情数据集中在少数事件的地区，10万项足以让绝大多数查询命中缓存。

### 4.9.2 地区字典导入

region_code.xls是110MB的BIFF8文件，分为多个工作表，每表最多65536行。用POI的usermodel会把整个文件读入内存，所以改用HSSF事件模型（`HSSFEventFactory`加`HSSFListener`）逐条读取单元格记录，内存占用与文件大小无关。

```pdl
PROCEDURE importRegions(file)
  v ← 插入 dict_version(dict_type=REGION, version_no=上一版本号+1, 状态=草稿)
  buffer ← 空列表; total ← 0
  对 file 注册 HSSFListener, 逐个单元格回调:
     跳过各工作表的表头行
     code ← 第1列; 若为数值则格式化为12位整数串, 若为文本则去空白
     IF code 不是12位数字 OR 省、市、县、乡、村任一为空 THEN 记录到错误清单, 继续
     buffer 加入 (code, v, 省, 市, 县, 乡, 村); total += 1
     IF buffer 满1000行 THEN 批量插入 region_dict 并清空 buffer
  插入剩余行
  IF 错误清单非空 OR 数据库中 from_version=v 的行数 ≠ total THEN
     删除 from_version=v 的行; 版本状态=失败; RETURN 错误清单     -- 原版本保持生效
  版本状态=已发布, effective_at=now; 通知 RegionCache 失效
END
```

导入在已有版本上新增一个版本，而不是覆盖，失败时删除本次插入的行即可回到原状态，满足FR-17“失败保持原版本”。课程数据导入后应得到589096行，这个数可以作为导入验收的检查值。

### 4.9.3 字典项的版本查询

```sql
SELECT region_code, province, city, county, town, village
FROM region_dict
WHERE region_code = #{code} AND from_version <= #{v} AND (to_version IS NULL OR to_version > #{v})
```

主键是(region_code, from_version)，这条查询走主键前缀，返回至多一行。
# 5 数据详细设计

## 5.1 持久化类与数据表

按课件“类对应表、对象对应记录、属性对应字段”的映射方式，第1迭代需要持久化的类和数据表见表5-1。25张表中有20张在第1迭代建立；media_asset、archive_job、audit_log、backup_job、restore_job这5张表随所属模块在后续迭代建立。

表5-1 持久化类与数据表

| 实体类 | 数据表 | 写入模块 | 主键生成 |
| --- | --- | --- | --- |
| Account、Role、DataScopeRow | account、role、account_role、role_permission、data_scope | M09 | 自增 |
| EarthquakeEvent、DisasterRecord、RecordVersion | earthquake_event、disaster_record、record_version | M03 | 自增 |
| IngestRequest、IngestItem | ingest_request、ingest_item | M01 | 自增 |
| OutputRequest、OutputBatch、OutputItem | output_request、output_batch、output_item | M08 | 自增；output_item为联合主键 |
| DictVersion、RegionItem、SourceItem、CarrierItem、DisasterTypeItem、IndicatorItem | dict_version与五类字典表 | M10 | dict_version自增；字典项为(代码, 起始版本)联合主键 |
| RetentionPolicy | retention_policy | M10读取（迭代2由管理页面写入） | 自增 |

建表脚本见附录A，由Flyway在应用启动时执行（V1__init.sql建表，V2__seed.sql写入初始字典、角色和策略）。表结构与概要设计6.2节一致，本章补充的是约束、索引、数据操作和初始数据。

## 5.2 约束与索引

表5-2 第1迭代的约束与索引

| 表 | 约束或索引 | 支撑的设计 |
| --- | --- | --- |
| ingest_request | UNIQUE(provider_id, request_no) | 请求级幂等（4.1.3节），并发重复提交由数据库兜底 |
| ingest_item | UNIQUE(ingest_id, line_no)；INDEX(result, ingest_id) | 逐条结果；异常队列按结果查询 |
| earthquake_event | UNIQUE(quake_code)；INDEX(region_code) | 事件登记并发安全；地区前缀查询 |
| disaster_record | UNIQUE(business_code)；INDEX(event_id)；INDEX(source_code, disaster_type_code, indicator_code) | 一个编码一条逻辑记录；组合查询和统计 |
| record_version | UNIQUE(record_id, version_no)；INDEX(effective_at) | 版本号不重复；实时窗口过滤 |
| output_request | UNIQUE(requester_id, request_no) | 输出请求幂等 |
| output_item | PRIMARY KEY(output_id, version_id)；INDEX(output_id, batch_id) | 快照不重复；按批次取数据 |
| region_dict | PRIMARY KEY(region_code, from_version) | 4.9.3节的版本查询走主键前缀 |
| 各子表 | 外键：record_version→disaster_record→earthquake_event；ingest_item→ingest_request；output_batch、output_item→output_request | 保证引用完整；删除时RESTRICT |

编码类字段全部是CHAR定长字符，不用数值类型，这是“编码语义不可变”原则在库表上的落实。枚举字段沿用概要设计的中文取值，在Java中用枚举类映射，数据库不加CHECK约束，便于以后增加取值。

## 5.3 数据操作设计

课件把数据操作分为写入、查询、更新、删除和数据验证。第1迭代各Mapper的操作见表5-3，第1迭代没有物理删除操作，失败的字典导入是唯一的例外。

表5-3 数据操作

| Mapper | 方法 | 类型 | 说明 |
| --- | --- | --- | --- |
| IngestRequestMapper | insert、findByProviderAndNo、updateStatus、recount | 写入、查询、更新 | recount用子查询按明细结果重新统计计数 |
| IngestItemMapper | insertBatch、listPending、updateResult、pageByResult | 写入、查询、更新 | insertBatch一次插入整批明细 |
| EventMapper | insert、findByQuakeCode、fillCoordinateIfAbsent | 写入、查询、更新 | 坐标只在原值为空时写入 |
| RecordMapper | insert、selectByBusinessCodeForUpdate、updateCurrentVersion | 写入、查询、更新 | FOR UPDATE加行锁 |
| VersionMapper | insert、maxVersionNo、listKeys、listByRecord | 写入、查询 | 版本只增不改（第1迭代） |
| RecordQueryMapper（只读） | search、count、detail | 查询 | 4.5.2节的组合查询 |
| StatsQueryMapper（只读） | sumByUnit、countLevels | 查询 | 4.6.2节的分组统计 |
| OutputMapper | insert、find、insertBatch、assignBatch、updateBatchStatus、allAcked | 写入、查询、更新 | assignBatch为UPDATE…ORDER BY…LIMIT |
| OutputSnapshotMapper | snapshot、batchRecords | 写入、查询 | snapshot为INSERT…SELECT |
| AccountMapper等 | findByUsername、findSystemByKeyHash、permsOf、activeScopes、touchLogin | 查询、更新 | activeScopes按当前时间过滤生效期 |
| DictMapper | insertRegionBatch、deleteByFromVersion、countByFromVersion、lookup、currentVersionId | 写入、删除、查询 | 删除只用于导入失败的回滚 |

数据验证操作分散在两处：业务规则的验证在M02完成，进入数据库前已经确定合法或待校核；数据库层的唯一约束、外键和非空约束负责兜住并发和程序错误。

## 5.4 初始数据

表5-4 指标字典初始数据

| 大类 | 指标码 | 名称 | 值类型 | allowed_units（单位:系数） |
| --- | --- | --- | --- | --- |
| 1 | 001 | 地理位置 | TEXT | 空 |
| 1 | 002 | 时间 | DATETIME | 空 |
| 1 | 003 | 震级 | MAGNITUDE | 级:1,M:1 |
| 1 | 004 | 震源深度 | DECIMAL | 千米:1,公里:1,km:1 |
| 1 | 005 | 烈度 | INTENSITY | 度:1 |
| 2 | 001 | 受灾人数 | COUNT | 人:1 |
| 2、3、4、5 | 002/003/003/003 | 受灾程度 | LEVEL | 空（取值见等级字典） |
| 3 | 001、002 | 一般损坏面积、严重损坏面积 | DECIMAL | 平方米:1,m2:1,㎡:1,平方千米:1000000,平方公里:1000000 |
| 4 | 001 | 受灾设施数 | COUNT | 个:1,处:1,座:1,条:1,台:1 |
| 4、5 | 002 | 受灾范围、灾害范围 | TEXT | 空 |
| 5 | 001 | 灾害损失 | DECIMAL | 元:1,万元:10000,亿元:100000000 |

COUNT、MAGNITUDE、INTENSITY三种值类型把列表中的第一个单位作为缺省单位，缺单位时自动补上；DECIMAL没有缺省单位，缺单位就待校核，因为面积写“500”无法判断是平方米还是平方公里。

表5-5 其他初始数据

| 数据 | 初始内容 |
| --- | --- |
| 载体字典allowed_ext | 0文字：空；1图像：jpg,jpeg,png,bmp,gif,tif,tiff；2音频：mp3,wav,aac,amr,m4a；3视频：mp4,avi,mov,mkv,flv；4其他：不限 |
| 来源字典 | 需求规格附录A.1的17项 |
| 灾情类别字典 | 附录A.3的24个子类 |
| 等级字典 | 无、轻微、中等、严重、特别严重（本设计的假设） |
| 地区字典 | region_code.xls的589096行，由4.9.2节的导入程序写入，不放在V2脚本中 |
| 时效策略 | window_days=30，状态“生效” |
| 角色与权限 | 五类角色及表4-17的权限 |
| 初始账户 | 一个系统管理员账户，首次登录后必须修改密码 |

## 5.5 数据设计评审

按课件提出的四个方面检查：

表5-6 数据设计评审

| 方面 | 检查结果 |
| --- | --- |
| 正确性 | 需求要求保存的原码、原始描述、拆分后的值和单位、观测/上报/接收三个时间、时效依据、字典版本都有对应字段；单条记录的历史版本完整保留 |
| 一致性 | 表结构与第4章的实体类一一对应；disaster_record中的来源、载体、类别、指标冗余字段由业务编码唯一决定，只有M03写入，可以用SQL核对：`SUBSTRING(business_code,27,3) = source_code`等 |
| 时空效率 | NFR-01的条件为10万条有效灾情。record_version每行连同索引约0.5KB，按每条记录平均3个版本计，30万行约150MB；地区字典约59万行，连同主键约100MB。组合查询的主要过滤条件effective_at、source_code等都有索引；1000条批次每条约4至6条SQL，按每条10毫秒估算10秒内可以处理完，留有余量。这些都是估算，需在测试阶段实测 |
| 可扩展性 | 新增来源、类别、指标只需发布字典版本，不改表；新增指标值类型需要在ValueTypeChecker中增加分支，这是有意保留的代码扩展点；版本表只增不改，数据量增长后可按effective_at分区 |
# 6 单元测试设计

## 6.1 测试驱动的设计方式

课件指出，在测试驱动开发中，单元测试用例本身就是详细设计的一种输出：先写出一个类在各种输入下“应该怎样”，再写刚好让测试通过的代码。本章把第4章的决策表和算法转换成单元测试用例，开发时先写这些测试。

用例来源有三类：一是决策表的每一条规则至少一个用例；二是边界值，如35位和37位编码、窗口下边界now-T、时钟误差5分钟；三是教师样例里发现的问题数据，如地区码130127200206不在字典、“失踪人数”填“500平方米”、音频用.mp4扩展名。

## 6.2 单元测试用例

表6-1中的“参考实现”一列是用Python参考实现运行的结果。参考实现按第4章的伪代码和决策表编写，加载了完整的589096行地区字典，45个用例全部通过，说明判定表、算法和预期结果三者之间没有矛盾。它不能代替Java产品代码的测试，产品代码写好后要用JUnit重新跑这些用例。

表6-1 单元测试用例
| 编号 | 被测方法 | 场景 | 预期结果 | 参考实现 |
| --- | --- | --- | --- | --- |
| UT-M02-01 | CodeValidator.validateText | 样例编码＋500平方米 | PASS，平方米，500 | 通过 |
| UT-M02-02 | CodeDecoder.decode | 样例解码 | 632626200206，2021-05-22 02:04:00，101，文字，302，一般损坏面积 | 通过 |
| UT-M02-03 | CodeValidator.validateText | 35位编码 | LENGTH | 通过 |
| UT-M02-04 | CodeValidator.validateText | 37位编码 | LENGTH | 通过 |
| UT-M02-05 | CodeValidator.validateText | 含字母 | CHARSET | 通过 |
| UT-M02-06 | CodeValidator.validateText | 地区码130127200206（教师样例） | REGION | 通过 |
| UT-M02-07 | CodeValidator.validateText | 2月31日 | QUAKE_TIME | 通过 |
| UT-M02-08 | CodeValidator.validateText | 地震时间晚于接收时间 | QUAKE_TIME | 通过 |
| UT-M02-09 | CodeValidator.validateText | 来源、载体、类别同时错误 | SOURCE、CARRIER、DISASTER_TYPE | 通过 |
| UT-M02-10 | CodeValidator.validateText | 房屋破坏没有指标004 | INDICATOR | 通过 |
| UT-M02-11 | CodeValidator.validateText | 失踪人数填“500平方米”（教师样例） | WARN，UNIT | 通过 |
| UT-M02-12 | CodeValidator.validateText | 受灾人数缺省单位 | PASS，人 | 通过 |
| UT-M02-13 | CodeValidator.validateText | 受灾人数为小数 | WARN | 通过 |
| UT-M02-14 | CodeValidator.validateText | 受灾人数为负 | WARN | 通过 |
| UT-M02-15 | CodeValidator.validateText | 面积缺少单位 | UNIT | 通过 |
| UT-M02-16 | CodeValidator.validateText | 文字记录缺少指标值 | HARD | 通过 |
| UT-M02-17 | CodeValidator.validateText | 程度等级为“严重” | PASS | 通过 |
| UT-M02-18 | CodeValidator.validateText | 程度等级为“很严重” | WARN | 通过 |
| UT-M02-19 | CodeValidator.validateMedia | 音频载体用.mp4（教师样例） | FILE_TYPE | 通过 |
| UT-M02-20 | CodeValidator.validateMedia | 文件名编码与记录不符 | HARD | 通过 |
| UT-M02-21 | MshdCode.parse | 前导零编码保持字符串 | 000000000001 | 通过 |
| UT-M01-01 | ValueUnitSplitter.split | “500平方米”拆分 | 500，平方米 | 通过 |
| UT-M01-02 | ValueUnitSplitter.split | “ 12 人 ”拆分 | 12，人 | 通过 |
| UT-M01-03 | ValueUnitSplitter.split | “严重”不拆分 | 严重，空 | 通过 |
| UT-M01-04 | ValueUnitSplitter.split | “3.5”无单位 | 3.5，空 | 通过 |
| UT-M01-05 | ValueUnitSplitter.split | 空描述 | 空，空 | 通过 |
| UT-M01-06 | IngestService.accept（幂等判定） | 首次请求 | NEW | 通过 |
| UT-M01-07 | IngestService.accept（幂等判定） | 同号同内容（仅空白不同）重放 | REPLAY | 通过 |
| UT-M01-08 | IngestService.accept（幂等判定） | 同号不同内容 | CONFLICT | 通过 |
| UT-M01-09 | IngestService.accept（幂等判定） | 其他提供方使用相同请求号 | NEW | 通过 |
| UT-M04-01 | EffectiveTimeCalculator.calculate | 有观测时间 | 2026-11-05 09:00，观测 | 通过 |
| UT-M04-02 | EffectiveTimeCalculator.calculate | 仅有上报时间 | 2026-11-05 09:30，上报 | 通过 |
| UT-M04-03 | EffectiveTimeCalculator.calculate | 两者都缺失 | 2026-11-05 10:00，接收 | 通过 |
| UT-M04-04 | EffectiveTimeCalculator.calculate | 观测时间超前接收时间1小时 | 是 | 通过 |
| UT-M04-05 | EffectiveTimeCalculator.calculate | 超前4分钟（时钟误差内） | 否 | 通过 |
| UT-M04-06 | TimeWindow.contains | 恰好now-30天（下边界） | 是 | 通过 |
| UT-M04-07 | TimeWindow.contains | 早于下边界1秒 | 否 | 通过 |
| UT-M04-08 | TimeWindow.contains | T改为7天后，10天前的记录 | 否 | 通过 |
| UT-M03-01 | VersionSelector.select | 迟到报送：v2时效更早 | 1 | 通过 |
| UT-M03-02 | VersionSelector.select | 时效相同取版本号大者 | 2 | 通过 |
| UT-M03-03 | VersionSelector.select | 较新版本待校核 | 1 | 通过 |
| UT-M03-04 | VersionSelector.select | 全部待校核时取最新 | 2 | 通过 |
| UT-M07-01 | UnitNormalizer.normalize | 0.5平方公里换算 | 500000.0，平方米 | 通过 |
| UT-M07-02 | UnitNormalizer.normalize | 3万元换算 | 30000，元 | 通过 |
| UT-M07-03 | UnitNormalizer.normalize | 设施数“处”不换算 | 2，处 | 通过 |

用例在JUnit中的写法以UT-M02-11为例。测试名直接写业务含义，Given、When、Then三段对应用例表的场景、操作和预期：

```java
@Test
void missingPeopleWithAreaUnit_isPendingReview() {
    // Given：编码合法，指标为失踪人数（203001），值和单位来自教师样例“500平方米”
    String code = "632626200206202105220204001010203001";
    // When
    ValidationResult r = validator.validateText(code, "500", "平方米", DICT_V1, RECEIVED_AT);
    // Then：编码合法，但单位不适用于人数指标，入库待校核而不是进异常队列
    assertThat(r.level()).isEqualTo(Level.WARN);
    assertThat(r.errors()).extracting(SegmentError::segment).containsExactly(CodeSegment.UNIT);
}
```

## 6.3 集成测试设计

下列场景涉及数据库、事务和线程池，单元测试覆盖不到，用Testcontainers启动MySQL 8做集成测试。这些用例已经设计，尚未执行。

表6-2 集成测试用例

| 编号 | 场景 | 预期结果 | 对应需求 |
| --- | --- | --- | --- |
| IT-01 | 提交10条的批次，其中3条地区码错误、2条单位不符 | 最终success_count=7（含2条待校核），failed_count=3，合计10；5条进入组合查询结果 | FR-01、FR-03 |
| IT-02 | 同一请求原样重放 | 返回原结果，record_version行数不变 | FR-05 |
| IT-03 | 同一请求号改动一条的值后重放 | 返回409，数据库无变化 | FR-05 |
| IT-04 | 两个线程同时为同一业务编码保存版本 | 版本号为1和2，不重复，无死锁 | FR-05 |
| IT-05 | 处理到第500条时停止应用，再启动 | 恢复任务继续处理剩余明细，前500条不重复保存 | NFR-09 |
| IT-06 | 时效时间为now-30天的记录，再把T改为7天 | 改前在实时结果中，改后最迟1分钟退出 | FR-08 |
| IT-07 | 只授权632626地区前缀的人员查询和查看另一地区记录详情 | 列表看不到；直接访问详情返回403 | FR-16、NFR-05 |
| IT-08 | 统计同一事件的0.5平方公里和300平方米两条面积 | 合计500300平方米，口径说明含换算单位 | FR-12 |
| IT-09 | 数据请求生成快照后，同一编码再报送新版本，然后取批次 | 批次中仍是快照时的版本 | FR-14、FR-15 |
| IT-10 | 外部系统A查询外部系统B的输出请求 | 返回403 | NFR-05 |
| IT-11 | 导入region_code.xls | region_dict中新版本共589096行；中途制造失败时新版本的行全部删除，原版本仍生效 | FR-17 |
| IT-12 | 运行ArchUnit规则 | 无跨模块依赖非api包的类；所有控制器公开方法带权限注解 | NFR-08 |
# 7 需求追踪

表7-1把第1迭代涉及的功能需求追踪到类、方法和测试用例。FR-06、FR-07、FR-09、FR-11（媒体部分）、FR-13、FR-18至FR-20不在第1迭代，未列入。

表7-1 功能需求到设计和测试的追踪

| 需求 | 第1迭代覆盖的内容 | 主要类与方法 | 测试用例 |
| --- | --- | --- | --- |
| FR-01 接口接收与批量导入 | 接口提交、Excel导入、逐条结果、计数守恒 | IngestService.accept、IngestWorker.process、ExcelIngestAdapter.read、ValueUnitSplitter.split | UT-M01-01至05，IT-01、IT-05 |
| FR-02 36位编码合法性校验 | 长度、字符、六个码段、真实日期 | MshdCode.parse、StructureRule、DictionaryRule | UT-M02-03至10、21 |
| FR-03 指标与载体一致性校验 | 值类型、单位、等级、文件类型规则 | TextContentRule、ValueTypeChecker、MediaContentRule | UT-M02-11至20 |
| FR-04 语义解码与原码关联 | 按字典版本解码，样例还原 | CodeDecoder.decode | UT-M02-02 |
| FR-05 报送幂等与历史版本 | 请求级幂等、版本链、迟到报送、当前版本 | IngestService.accept、RecordService.saveVersion、VersionSelector.select | UT-M01-06至09，UT-M03-01至04，IT-02至04 |
| FR-08 动态时间窗口管理 | 时效依据、超前判定、闭区间窗口 | EffectiveTimeCalculator、LiveWindowProvider、TimeWindow.contains | UT-M04-01至08，IT-06 |
| FR-10 多条件查询与分页 | 组合条件、稳定分页、空结果 | RecordQueryService.search、RecordQueryMapper | IT-07 |
| FR-11 详情（文字部分） | 详情、解码、版本历史、范围检查 | RecordQueryService.detail、versions | IT-07 |
| FR-12 有明确口径的分类统计 | 按单位分组再换算、来源分列、口径说明 | StatsService.aggregate、UnitNormalizer | UT-M07-01至03，IT-08 |
| FR-14、FR-15 数据请求与发送结果 | 请求幂等、快照、分批获取、确认 | OutputService.createOutput、getBatch、ack | IT-09、IT-10 |
| FR-16 账户认证与角色权限 | 登录、密钥认证、权限注解、数据范围 | AuthService.login、ApiKeyAuthFilter、ScopeService | IT-07、IT-10、IT-12 |
| FR-17 字典与时效策略配置（部分） | 地区字典导入与版本、窗口读取 | RegionDictImporter.importRegions、PolicyService | IT-06、IT-11 |

表7-2 非功能需求在详细设计中的落实

| 需求 | 详细设计中的措施 |
| --- | --- |
| NFR-01 查询性能 | 一条SQL完成组合查询；冗余分类字段和effective_at有索引；地区字典按需缓存；分页最大100条 |
| NFR-02 接入吞吐 | 受理与处理分离，受理只做两次写库；批次上限与参考批次一致；单条处理约4至6条SQL |
| NFR-05 安全与最小权限 | BCrypt与SHA-256分别保存人员密码和外部密钥；登录失败不区分原因；控制器权限注解由ArchUnit检查；列表和详情共用范围条件；外部系统只能读自己的请求 |
| NFR-06 错误提示 | SegmentError含字段、原因和处理办法；一次返回全部错误码段 |
| NFR-07 数据兼容 | 编码全程字符串；Excel编码列为数值类型时报格式错误 |
| NFR-08 可维护扩展 | 规则链和接入适配器为扩展点；模块只依赖对方api包；字典项版本化 |
| NFR-09 鲁棒性 | 单条独立事务；恢复任务处理重启和线程池拒绝；计数按结果重算，重复执行仍正确 |
| NFR-10 数据一致性 | 只有M03写记录和版本；行锁加唯一约束；冗余字段可用SQL核对 |
| NFR-11 可见性 | 版本提交即可查询；实时窗口每次查询时计算，不依赖归档任务 |
| NFR-12 接口契约 | 统一响应结构、错误码和request_id；springdoc生成接口文档 |
# 8 设计评审与遗留问题

## 8.1 实践平台过程与AI生成内容的评审

本迭代按课件第96页的要求，在实践平台完成了详细设计五步。课件第84页提醒，AI不具备完整上下文，容易出现调用顺序和依赖关系错误，设计成果必须人工评审。平台各步的实际情况见表8-1。

表8-1 平台五步的执行情况

| 步骤 | 操作 | 结果 |
| --- | --- | --- |
| 1 开发框架和语言 | 在编辑框写入框架和语言 | 300字左右的完整说明保存时服务器返回500，改为约100字的精简说明后保存成功。11月12日把完整说明（约420字）间隔约10分钟再保存三次，都返回500，平台上仍是精简版 |
| 2 模块分析 | 先对M01点“生成”，再逐个编辑；生成时序图 | M01的“生成”提示成功但描述为空，没有再对其他模块重试；12个模块的详细设计描述按本说明书录入（M06、M11、M12只写推迟说明）。第1迭代9个模块的时序图：首轮5个成功，失败的4个各重试一次后又成功2个，M01、M09两次都返回500（约43秒，像是服务端超时），总时序图生成一次也返回500。11月12日补做三轮，每轮间隔约10分钟：M09在第2轮、总时序图在第3轮生成成功；M01三轮都返回500，平台上没有M01的时序图 |
| 3 模块伪代码 | 9个模块各生成一次，评审后替换 | 7个模块生成了内容，M03、M07为空；评审结论见表8-2，最终全部替换为第4章的伪代码 |
| 4 代码生成 | 当前平台只提供“根据详细设计生成”。11月5日选M02生成一次作为样本；11月12日补生成M01、M03、M04、M05、M07、M08、M09、M10 | 9个模块都生成成功，补生成的每个约2分钟。代码包共200个Java文件、9个索引文件，以及pom.xml和application.yml各一份，评审见表8-3。编码阶段仍按本说明书编写 |
| 5 详细设计文档 | 生成并下载 | 得到“详细设计文档（平台导出）.docx”。模板只收录前5个模块（M01至M05）及M02至M05的时序图；封面、版本表是模板样例，包图是模板旧图。本说明书以平台文档的章节为基础重写和扩充，平台原件保留。11月12日删除旧文档后重新生成，新文档只多了总时序图；M09的时序图仍不在文档中，单独保存在平台原件目录 |

平台生成的伪代码与本设计逐一对照，发现的问题如下。这些问题大多来自AI只看到模块的一段描述，看不到需求规格和其他模块的设计。

表8-2 平台生成伪代码的评审

| 模块 | 平台生成内容中的问题 | 本设计的处理 |
| --- | --- | --- |
| M01 | 批次内同步逐条处理；请求编号由系统生成，提供方重传时无法识别为同一请求；把批次和记录写到M06（媒体模块）；在接入时调用M03做单位换算 | 先受理后异步处理；请求编号由提供方给出，作为幂等键；批次和明细写M01自己的表；单位换算只在M07统计时进行，入库保留原单位 |
| M02 | 按26/3/1/6拆分后，把第2段（3位来源码）当作时间解析，没有把26位震情码再拆成12位地区码和14位时间；遇到第一个错误即返回；只有通过和失败两级 | 按位置拆成7段；字典规则一次收集全部错误段；结果分PASS、WARN、HARD三级（表4-6） |
| M04 | 时效时间算成“当前时间减事件时间”；按地震时间过滤，并要求记录状态为“实时”；归档数据写入M10 | 时效时间按观测、上报、接收的顺序选取（表4-12）；按时效时间闭区间过滤，与归档状态无关（FR-08）；归档在迭代2设计 |
| M05 | 按title、created_at和关键字模糊匹配查询，这些字段在本系统不存在；权限范围从M03获取 | 按编码各段、事件、地区前缀、质量状态查询；范围由M09给出，列表和详情共用 |
| M08 | 内容只有359字，在返回语句中途截断；事务由M09开启 | 按4.7.2节重写，快照、批次和确认在M08内完成 |
| M09 | 权限按“资源×动作”建模并增加锁定状态，比需求复杂，与本设计的权限编码可以对应 | 保留权限编码方式（表4-17）；账户锁定列为遗留问题 |
| M10 | 时效窗口可按地区、来源、载体等范围分别配置，需求只有一个全局窗口T | 采用单一窗口T，默认30天 |
| M03、M07 | 未生成内容 | 按4.3节、4.6节编写 |

AI生成内容中也有可取之处：M01把输入通道分为接口、Excel、数据库三种并分别转换，与本设计的接入适配器一致；M02校验真实日期时间、M09同时校验角色和数据范围，方向都正确。问题集中在跨模块的约定上，例如编码的分段位置、时效时间的定义、数据归哪个模块写，这正是课件所说AI缺少上下文的地方。

平台根据详细设计描述生成的时序图（M02至M05、M07、M08、M10）基本按描述中的类和方法展开，但也有依赖关系错误。例如M02的时序图让外部的“数据提供系统”直接调用`CodecApi`，而`CodecApi`是模块内部接口，只由M01的`ItemProcessor`调用。本说明书第4章的顺序图按实际调用关系重画，平台生成的图保存在平台原件目录。

11月12日补生成了两张图。M09的时序图覆盖人员登录、JWT校验和外部系统访问密钥三条路径，与4.8节一致，可作参考。总时序图把12个模块串在一张图里，但有三处与本设计不符：M01自己生成批次号和请求编号，本设计由提供方给出请求编号（见表8-2）；第1迭代的接入流程调用了M06核对媒体，而M06推迟到迭代2；时效时间由M03调用M04登记，本设计由M01算好交给M03，避免M03与M04互相依赖（见表2-3）。

平台生成代码的评审结果见表8-3。M02是11月5日的样本，逐项看了算法；其余8个模块是11月12日补生成的，与M02合在一个代码包里，主要检查整个工程能否使用。

表8-3 平台生成代码的评审

| 方面 | 生成代码的情况 | 结论 |
| --- | --- | --- |
| 编码拆分 | `MshdCode`按12/14/3/1/1/2/3拆成7段，全部用String，与4.2.1节一致 | 可直接采用 |
| 字典规则 | 逐段检查并收集全部错误，地震时间用STRICT模式解析并检查不晚于接收时间 | 可采用 |
| 指标查询 | 只按3位指标码查询，没有带上大类；不同大类的“001”含义不同，无法发现“指标不适用于该大类” | 需修改为按(大类, 指标码)查询 |
| 值类型检查 | COUNT、DECIMAL的规则与表4-7一致；震级、烈度没有检查单位；计数类没有缺省单位时硬编码为“个” | 需按字典补齐 |
| 持久化 | 字典用MongoDB保存，另建JPA的`ValidationRecord`表记录校验结果 | 不采用：与MySQL加MyBatis-Plus的选型不符，且M02应无状态、不写数据 |
| 包名与工程 | 包名为com.example.codec；每个文件第一行多出“java”，压缩包内文件名带反引号 | 不能直接编译，需整理 |
| 合包结构（9个模块） | 9个模块写入同一个工程。M02的包名是com.example.codec，其余8个都是com.example.module；`ModuleApplication.java`、`Result.java`、`application.yml`等8个文件被多个模块重复生成，后生成的覆盖先生成的，包里只剩一份；pom.xml只有M08生成的一份 | 不能作为一个工程直接构建，需按2.3节的包结构重组 |
| 持久化（9个模块） | 8个模块用到MongoDB或JPA，只有M05用MyBatis；pom.xml引入data-jpa和data-mongodb，没有MyBatis-Plus；application.yml用`ddl-auto: update`让JPA自动建表 | 不采用：与MySQL加MyBatis-Plus、Flyway管理建表的选型不符 |
| 文件格式（9个模块） | 200个Java文件的第一行都是多余的“java”，application.yml第一行是“yaml”；M07、M10用了Lombok，但pom.xml没有引入 | 不能直接编译 |

结论是：平台生成的代码在规则拆分和单个算法上可以作为编码起点，但技术选型、跨模块约定和工程结构需要按本说明书修改，不能直接合入。补生成的8个模块情况相同。
## 8.2 设计假设与遗留问题

表8-4 设计假设与遗留问题

| 事项 | 影响 | 处理 |
| --- | --- | --- |
| 程度等级取值（无、轻微、中等、严重、特别严重） | 需求材料没有给出，取值不同会让部分记录在待校核和有效之间变化 | 放在等级字典中，管理员可调整；需要向课程确认是否有标准取值 |
| 各指标的允许单位和换算系数 | 单位列表不全时，合法记录会被判为待校核 | 先按常用单位配置，待校核记录由管理人员复核后补充字典 |
| 时钟误差容忍5分钟、批次500条、每批最多1000条、分页最多100条 | 都是设计取值，没有实测依据 | 在测试阶段按NFR-01、NFR-02实测后调整，均为配置项 |
| 地区字典按需缓存而不全量载入 | 首次访问某地区时多一次数据库查询 | 主键查询开销小；如测试发现解码成为瓶颈，再改为启动时预热热点地区 |
| 单实例与进程内线程池 | 应用重启时进行中的批次会中断 | 恢复任务继续处理，计数按明细结果重算；概要设计第10章的可用性风险仍然存在 |
| 外部系统输出采用“请求方拉取”方式 | 概要设计中“发送”的含义未细化，本文按拉取加确认实现 | 如课程要求主动推送，迭代2在M08增加推送适配器，快照和批次结构不变 |
| 详细设计只经过参考实现验证 | 判定表和算法已自洽，但数据库、事务、并发相关行为尚未运行验证 | 编码阶段先写第6章的单元测试，集成测试IT-01至IT-12在第1迭代结束前完成 |
| 实践平台第二步的AI生成没有产生内容，部分时序图生成失败 | 平台文档中的这些内容来自人工录入或缺失 | 已在8.1节说明；平台原件保留，以本说明书为准 |
# 附录A 第1迭代建表脚本

下面是Flyway迁移脚本V1__init.sql的全文，共20张表，已用SQL解析器按MySQL语法解析通过，字段与概要设计6.2节逐表核对一致。

```sql
-- MSHD 2.0 第1迭代建表脚本（Flyway V1__init.sql），MySQL 8.0
SET NAMES utf8mb4;

CREATE TABLE account (
  account_id    BIGINT       NOT NULL AUTO_INCREMENT,
  username      VARCHAR(50)  NOT NULL,
  password_hash VARCHAR(100) NOT NULL COMMENT '人员为BCrypt，外部系统为访问密钥的SHA-256',
  account_type  VARCHAR(20)  NOT NULL COMMENT 'STAFF或SYSTEM',
  status        VARCHAR(20)  NOT NULL COMMENT '启用、停用',
  last_login_at DATETIME     NULL,
  PRIMARY KEY (account_id),
  UNIQUE KEY uk_account_username (username),
  KEY idx_account_key (account_type, password_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账户';

CREATE TABLE role (
  role_id   BIGINT      NOT NULL AUTO_INCREMENT,
  role_code VARCHAR(50) NOT NULL,
  role_name VARCHAR(50) NOT NULL,
  PRIMARY KEY (role_id),
  UNIQUE KEY uk_role_code (role_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色';

CREATE TABLE account_role (
  account_id BIGINT NOT NULL,
  role_id    BIGINT NOT NULL,
  PRIMARY KEY (account_id, role_id),
  CONSTRAINT fk_ar_account FOREIGN KEY (account_id) REFERENCES account (account_id),
  CONSTRAINT fk_ar_role    FOREIGN KEY (role_id)    REFERENCES role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账户角色';

CREATE TABLE role_permission (
  role_id   BIGINT      NOT NULL,
  perm_code VARCHAR(50) NOT NULL,
  PRIMARY KEY (role_id, perm_code),
  CONSTRAINT fk_rp_role FOREIGN KEY (role_id) REFERENCES role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色权限';

CREATE TABLE data_scope (
  scope_id      BIGINT      NOT NULL AUTO_INCREMENT,
  account_id    BIGINT      NOT NULL,
  event_id      BIGINT      NULL,
  region_prefix VARCHAR(12) NULL COMMENT '与event_id都为空表示不限范围',
  effective_at  DATETIME    NOT NULL,
  expired_at    DATETIME    NULL,
  PRIMARY KEY (scope_id),
  KEY idx_scope_account (account_id),
  CONSTRAINT fk_scope_account FOREIGN KEY (account_id) REFERENCES account (account_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据范围';

CREATE TABLE dict_version (
  dict_version_id BIGINT      NOT NULL AUTO_INCREMENT COMMENT '全局递增，代表发布后的整套字典',
  dict_type       VARCHAR(20) NOT NULL COMMENT 'REGION、SOURCE、CARRIER、DISASTER_TYPE、INDICATOR、LEVEL',
  version_no      INT         NOT NULL,
  status          VARCHAR(20) NOT NULL COMMENT '草稿、已发布、失败',
  effective_at    DATETIME    NOT NULL,
  published_by    BIGINT      NULL,
  PRIMARY KEY (dict_version_id),
  UNIQUE KEY uk_dict_type_no (dict_type, version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='字典版本';

CREATE TABLE region_dict (
  region_code  CHAR(12)     NOT NULL,
  from_version BIGINT       NOT NULL,
  province     VARCHAR(50)  NOT NULL,
  city         VARCHAR(50)  NOT NULL,
  county       VARCHAR(50)  NOT NULL,
  town         VARCHAR(50)  NOT NULL,
  village      VARCHAR(100) NOT NULL,
  to_version   BIGINT       NULL,
  PRIMARY KEY (region_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地区字典';

CREATE TABLE source_dict (
  source_code  CHAR(3)      NOT NULL,
  from_version BIGINT       NOT NULL,
  major_name   VARCHAR(50)  NOT NULL,
  minor_name   VARCHAR(100) NOT NULL,
  to_version   BIGINT       NULL,
  PRIMARY KEY (source_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='来源字典';

CREATE TABLE carrier_dict (
  carrier_code CHAR(1)      NOT NULL,
  from_version BIGINT       NOT NULL,
  name         VARCHAR(20)  NOT NULL,
  allowed_ext  VARCHAR(100) NULL COMMENT '逗号分隔；为空表示不限',
  to_version   BIGINT       NULL,
  PRIMARY KEY (carrier_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='载体字典';

CREATE TABLE disaster_type_dict (
  type_code    CHAR(3)      NOT NULL,
  from_version BIGINT       NOT NULL,
  major_name   VARCHAR(50)  NOT NULL,
  minor_name   VARCHAR(100) NOT NULL,
  to_version   BIGINT       NULL,
  PRIMARY KEY (type_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='灾情类别字典';

CREATE TABLE indicator_dict (
  major_code     CHAR(1)      NOT NULL,
  indicator_code CHAR(3)      NOT NULL,
  from_version   BIGINT       NOT NULL,
  name           VARCHAR(50)  NOT NULL,
  value_type     VARCHAR(20)  NOT NULL COMMENT 'COUNT、DECIMAL、MAGNITUDE、INTENSITY、LEVEL、TEXT、DATETIME',
  allowed_units  VARCHAR(100) NULL COMMENT '单位:系数，逗号分隔，第一个为基准单位',
  to_version     BIGINT       NULL,
  PRIMARY KEY (major_code, indicator_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标字典';

CREATE TABLE retention_policy (
  policy_id    BIGINT      NOT NULL AUTO_INCREMENT,
  window_days  INT         NOT NULL,
  status       VARCHAR(20) NOT NULL COMMENT '生效、停用',
  effective_at DATETIME    NOT NULL,
  created_by   BIGINT      NOT NULL,
  PRIMARY KEY (policy_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='时效策略';

CREATE TABLE earthquake_event (
  event_id          BIGINT       NOT NULL AUTO_INCREMENT,
  quake_code        CHAR(26)     NOT NULL,
  region_code       CHAR(12)     NOT NULL,
  occurred_at       DATETIME     NOT NULL,
  longitude         DECIMAL(9,6) NULL,
  latitude          DECIMAL(9,6) NULL,
  coordinate_source VARCHAR(50)  NULL,
  PRIMARY KEY (event_id),
  UNIQUE KEY uk_event_quake (quake_code),
  KEY idx_event_region (region_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地震事件';

CREATE TABLE disaster_record (
  record_id          BIGINT   NOT NULL AUTO_INCREMENT,
  business_code      CHAR(36) NOT NULL,
  event_id           BIGINT   NOT NULL,
  source_code        CHAR(3)  NOT NULL,
  carrier_code       CHAR(1)  NOT NULL,
  disaster_type_code CHAR(3)  NOT NULL,
  indicator_code     CHAR(3)  NOT NULL,
  current_version_id BIGINT   NULL,
  PRIMARY KEY (record_id),
  UNIQUE KEY uk_record_code (business_code),
  KEY idx_record_event (event_id),
  KEY idx_record_class (source_code, disaster_type_code, indicator_code),
  CONSTRAINT fk_record_event FOREIGN KEY (event_id) REFERENCES earthquake_event (event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='灾情记录';

CREATE TABLE record_version (
  version_id      BIGINT        NOT NULL AUTO_INCREMENT,
  record_id       BIGINT        NOT NULL,
  version_no      INT           NOT NULL,
  change_type     VARCHAR(20)   NOT NULL COMMENT '报送、补正、纠错',
  indicator_value VARCHAR(255)  NULL,
  value_num       DECIMAL(18,4) NULL,
  unit            VARCHAR(20)   NULL,
  raw_description TEXT          NULL,
  observed_at     DATETIME      NULL,
  reported_at     DATETIME      NULL,
  received_at     DATETIME      NOT NULL,
  effective_at    DATETIME      NOT NULL,
  effective_basis VARCHAR(20)   NOT NULL COMMENT '观测、上报、接收',
  quality_status  VARCHAR(20)   NOT NULL COMMENT '有效、待校核',
  archive_state   VARCHAR(20)   NOT NULL COMMENT '实时、已归档',
  archived_at     DATETIME      NULL,
  dict_version_id BIGINT        NOT NULL,
  operator_id     BIGINT        NULL,
  change_reason   VARCHAR(255)  NULL,
  PRIMARY KEY (version_id),
  UNIQUE KEY uk_version_no (record_id, version_no),
  KEY idx_version_effective (effective_at),
  CONSTRAINT fk_version_record FOREIGN KEY (record_id) REFERENCES disaster_record (record_id),
  CONSTRAINT fk_version_dict FOREIGN KEY (dict_version_id) REFERENCES dict_version (dict_version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='记录版本';

CREATE TABLE ingest_request (
  ingest_id     BIGINT      NOT NULL AUTO_INCREMENT,
  provider_id   BIGINT      NOT NULL,
  request_no    VARCHAR(64) NOT NULL,
  content_hash  CHAR(64)    NOT NULL,
  channel       VARCHAR(20) NOT NULL COMMENT 'API、EXCEL、DB',
  status        VARCHAR(20) NOT NULL COMMENT '已受理、处理中、已完成',
  total_count   INT         NOT NULL,
  success_count INT         NOT NULL DEFAULT 0,
  failed_count  INT         NOT NULL DEFAULT 0,
  received_at   DATETIME    NOT NULL,
  finished_at   DATETIME    NULL,
  PRIMARY KEY (ingest_id),
  UNIQUE KEY uk_ingest_req (provider_id, request_no),
  KEY idx_ingest_status (status, received_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接入请求';

CREATE TABLE ingest_item (
  item_id       BIGINT       NOT NULL AUTO_INCREMENT,
  ingest_id     BIGINT       NOT NULL,
  line_no       INT          NOT NULL,
  raw_code      VARCHAR(64)  NULL,
  raw_payload   TEXT         NOT NULL,
  result        VARCHAR(20)  NOT NULL COMMENT '待处理、成功、待校核、失败',
  error_segment VARCHAR(20)  NULL,
  error_reason  VARCHAR(255) NULL,
  handle_state  VARCHAR(20)  NULL COMMENT '迭代2补正使用',
  version_id    BIGINT       NULL,
  PRIMARY KEY (item_id),
  UNIQUE KEY uk_item_line (ingest_id, line_no),
  KEY idx_item_result (result, ingest_id),
  CONSTRAINT fk_item_ingest FOREIGN KEY (ingest_id) REFERENCES ingest_request (ingest_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接入明细及异常队列';

CREATE TABLE output_request (
  output_id    BIGINT       NOT NULL AUTO_INCREMENT,
  requester_id BIGINT       NOT NULL,
  request_no   VARCHAR(64)  NOT NULL,
  params_hash  CHAR(64)     NOT NULL,
  filter_json  JSON         NOT NULL,
  snapshot_at  DATETIME     NOT NULL,
  receiver     VARCHAR(100) NOT NULL,
  total_count  INT          NOT NULL DEFAULT 0,
  status       VARCHAR(20)  NOT NULL COMMENT '生成中、已就绪、已完成',
  PRIMARY KEY (output_id),
  UNIQUE KEY uk_output_req (requester_id, request_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='输出请求';

CREATE TABLE output_batch (
  batch_id     BIGINT       NOT NULL AUTO_INCREMENT,
  output_id    BIGINT       NOT NULL,
  batch_no     INT          NOT NULL,
  record_count INT          NOT NULL,
  send_status  VARCHAR(20)  NOT NULL COMMENT '待发送、已发送、已确认、失败',
  sent_at      DATETIME     NULL,
  ack_at       DATETIME     NULL,
  error_reason VARCHAR(255) NULL,
  PRIMARY KEY (batch_id),
  UNIQUE KEY uk_batch_no (output_id, batch_no),
  CONSTRAINT fk_batch_output FOREIGN KEY (output_id) REFERENCES output_request (output_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='输出批次';

CREATE TABLE output_item (
  output_id  BIGINT NOT NULL,
  version_id BIGINT NOT NULL,
  batch_id   BIGINT NULL,
  PRIMARY KEY (output_id, version_id),
  KEY idx_oi_batch (output_id, batch_id),
  CONSTRAINT fk_oi_output  FOREIGN KEY (output_id)  REFERENCES output_request (output_id),
  CONSTRAINT fk_oi_version FOREIGN KEY (version_id) REFERENCES record_version (version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='输出快照明细';
```
# 附录B Excel导入模板

ExcelIngestAdapter按第一行的列名识别各列，列的顺序不限，不认识的列忽略。模板有两种写法：

表B-1 标准格式

| 业务编码 | 指标值 | 单位 | 观测时间 | 上报时间 | 经度 | 纬度 | 坐标来源 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 632626200206202105220204001010302001 | 500 | 平方米 | 2021-05-22 09:30:00 | | 98.21 | 34.62 | 现场测量 |
| 632626200206202105220204001010201001 | 3 | 人 | | 2021-05-22 10:00:00 | | | |

表B-2 两列格式

| 业务编码 | 描述 |
| --- | --- |
| 632626200206202105220204001010302001 | 500平方米 |
| 632626200206202105220204001010203001 | 12人 |

填写要求：

- 业务编码列必须设为“文本”格式。如果该列是数值格式，Excel会把36位编码显示成科学计数法，末尾数字已经丢失，系统按格式错误拒绝该行，不尝试还原。
- 时间不带时区时按北京时间解释。
- 两列格式的描述以数值开头时，数值后面的部分作为单位；不以数值开头时（如“严重”）整体作为指标值。
- 表中的数值是格式示例，不是真实灾情数据。
