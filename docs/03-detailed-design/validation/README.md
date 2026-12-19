# 设计验证文件说明

| 文件 | 内容 |
| --- | --- |
| mshd_ref.py | 按说明书第4章伪代码和决策表写的Python参考实现及45个单元测试用例，只用于检查设计自洽，不是产品代码 |
| 运行结果.txt | 2026年11月5日的运行输出：45个用例全部通过，加载地区字典589096行 |
| 导出地区字典.py | 用Excel把region_code(1).xls的全部工作表导出为一个UTF-8 CSV，供参考实现加载 |
| V1__init.sql | 第1迭代建表脚本（20张表），已用sqlglot按MySQL语法解析，字段与概要设计逐表一致 |

运行方法（在“软工理论”目录下）：

```bash
python docs/03-detailed-design/validation/导出地区字典.py region.csv
python -I docs/03-detailed-design/validation/mshd_ref.py region.csv
```

导出需要本机安装Excel和pywin32。