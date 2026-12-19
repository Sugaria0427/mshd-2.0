# MSHD 2.0 课程项目

课程演示版实现文字灾情的 Excel/CSV 接入、36 位编码校验和解码、批次结果，以及可筛选分页的灾情列表。数据来自上级课程目录的地区字典，网页和 API 随同一个 Spring Boot JAR 运行。

## 本机运行

需要 JDK 17 或更新版本。Windows PowerShell 在本目录运行：

~~~powershell
.\mvnw.cmd package
$env:MSHD_ADMIN_PASSWORD = Read-Host '设置本机演示密码（至少 12 位）'
$env:MSHD_PROVIDER_KEY = Read-Host '设置不同的接入密钥（至少 16 位）'
java -jar target/mshd-core-2.0.0.jar
~~~

浏览器打开 <http://127.0.0.1:8080/>，人员账号为 course-admin。登录后下载样例或上传自己的实验表格。Excel 中业务编码列须保存为文本。第一行可用“业务编码、描述”或 id,description，每批最多 1000 条，读取工作簿的第一个工作表。

默认将数据库保存到本目录的 data。可以用 --mshd.regions=字典路径 指定另一个格式相同的 .xls 文件，用 --server.port=端口 指定端口。PowerShell 在路径含空格时应将整个参数放进引号。

## 接口和验证

| 入口 | 请求 |
| --- | --- |
| 人员登录 | POST /api/v1/auth/login，提交 username、password，返回短时令牌 |
| API-02 批次接入 | POST /api/v1/ingest/requests，请求头 X-MSHD-Key |
| 表格上传 | POST /api/v1/ingest/requests/excel，表单字段 request_no 和 file |
| 批次查询 | GET /api/v1/ingest/requests/{requestNo} |
| API-06 灾情列表 | GET /api/v1/records，请求头 Authorization: Bearer 令牌 |

打包后用 Python 3.10 或更新版本运行 python scripts/verify.py。脚本启动打包产物，以相邻的课程地区字典和临时数据库验证两条接口、批次结果、重放冲突、筛选、空结果和 Excel 导入。字典位置可用 --regions 指定。java 未加入 PATH 时，可用 --java 传入实际路径。

### 课程实测记录

2026 年 11 月 27 日在本机验证了表格导入和列表展示，并用独立副本接收学校平台发出的测试请求。以下为最终有效响应。

| 测试 | 实际结果 |
| --- | --- |
| API-02 批次接入 | HTTP 202，受理 3 条。终态 HTTP 207，有效 1 条、待校核 1 条、隔离 1 条。请求 ID 为 492351fb-1fe2-409e-9827-9125cb138a41。 |
| API-06 组合查询 | HTTP 200，地区前缀 632626、灾情类别 302、来源 101 匹配 1 条有效记录。返回果洛新村及一般损坏面积 500 m2。请求 ID 为 8abe417c-bd71-41b7-a8b7-b678edd367c3。 |
| ST-01 表格导入与展示 | 浏览器上传两行 CSV，均为有效记录。列表保留 36 位原码并展示解码结果。另在打包服务上验证了 Excel 文本编码导入和数值编码隔离。 |

学校平台发送中文单位时将字符替换成了问号，接口实测采用字典中等价的 ASCII 单位 m2。平台的 JSON 请求由平台设置 Content-Type，自行重复设置会导致 HTTP 415。接口和功能结果已保存到平台，临时连接与测试副本已关闭。

2026 年 11 月 28 日执行了 PERF-01 样例基线。实验平台以 10 线程各查 1 次，5 秒逐步启动。隔离副本的 10 次查询均返回 HTTP 200，每次返回 1 条样例灾情。转发端单次耗时为 8.53–57.36 ms，平均 21.22 ms，观测到的同时处理峰值为 1。耗时从转发端收到已授权请求开始计算，至发送响应结束。

平台执行后统计图渲染报错，列表状态仍显示「未开始」。实际结果已保存到 PERF-01 的用例描述，临时连接与测试副本已关闭。正式 NFR-01 验收需使用 10 万条有效记录、50 并发，并在预热 5 分钟后采样 30 分钟。

## 实现边界

第一迭代交付包保留在相邻的「MSHD2.0 交付实践」目录。本源码为第二迭代，沿用 Spring Boot、嵌入式 H2 和同源网页，补齐媒体上传及查看、数据库导入、异常补正、版本纠错、归档恢复、坐标地图、分类统计、输出快照与重试、账户和字典策略维护。应用默认监听本机。

数据库接入在启动前设置 `MSHD_SOURCE_JDBC_URL`、`MSHD_SOURCE_USERNAME` 和 `MSHD_SOURCE_PASSWORD`，使用只有只读权限的账号和固定源表。配置样例、试运行步骤及回退方法见[交付手册](交付与试运行手册.md)，接口与数据详见[第 2 迭代详细设计](../03-detailed-design/第2迭代详细设计.md)。

打包后运行 `python scripts/verify_iteration_two.py` 可验收第二迭代。该入口同时执行第一迭代接口回归。
