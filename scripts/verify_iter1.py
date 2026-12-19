"""Run the course flow against a packaged JAR and an isolated H2 database."""
import argparse
import io
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from zipfile import ZipFile

REPO_ROOT = Path(__file__).resolve().parent.parent
AREA = "632626200206202105220204001010302001"
PEOPLE = "632626200206202105220204001010203001"
SHEET_AREA = "632626200206202105220204001010301002"
DEFAULT_JAR = REPO_ROOT / "app" / "target" / "mshd-core-2.0.0.jar"
FALLBACK_REGIONS = REPO_ROOT / "app" / "src" / "test" / "resources" / "test-regions.csv"


def resolve_default_regions() -> Path:
    env_val = os.environ.get("MSHD_REGIONS")
    if env_val:
        return Path(env_val)
    full = REPO_ROOT.parent / "region_code(1).xls"
    if full.is_file():
        return full
    return FALLBACK_REGIONS


DEFAULT_REGIONS = resolve_default_regions()


def check(condition, message):
    if not condition:
        raise AssertionError(message)


def request(base, path, method="GET", data=None, headers=None):
    req = Request(base + "/api/v1" + path, data, headers or {}, method=method)
    try:
        response = urlopen(req, timeout=10)
    except HTTPError as error:
        response = error
    with response:
        return response.status, json.load(response)


def post_json(base, path, data, headers=None):
    fields = {"Content-Type": "application/json", **(headers or {})}
    return request(base, path, "POST", json.dumps(data, ensure_ascii=False).encode(), fields)


def workbook():
    data = io.BytesIO()
    with ZipFile(data, "w") as archive:
        archive.writestr("[Content_Types].xml", """
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml"
 ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/worksheets/sheet1.xml"
 ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>""".strip())
        archive.writestr("_rels/.rels", """
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1"
 Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"
 Target="xl/workbook.xml"/>
</Relationships>""".strip())
        archive.writestr("xl/workbook.xml", """
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
 xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
<sheets><sheet name="文字灾情" sheetId="1" r:id="rId1"/></sheets></workbook>""".strip())
        archive.writestr("xl/_rels/workbook.xml.rels", """
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1"
 Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet"
 Target="worksheets/sheet1.xml"/>
</Relationships>""".strip())
        archive.writestr("xl/worksheets/sheet1.xml", f"""
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
<row r="1"><c r="A1" t="inlineStr"><is><t>业务编码</t></is></c>
<c r="B1" t="inlineStr"><is><t>描述</t></is></c></row>
<row r="2"><c r="A2" t="inlineStr"><is><t>{SHEET_AREA}</t></is></c>
<c r="B2" t="inlineStr"><is><t>300平方米</t></is></c></row>
<row r="3"><c r="A3" t="n"><v>{int(AREA)}</v></c>
<c r="B3" t="inlineStr"><is><t>50平方米</t></is></c></row>
</sheetData></worksheet>""".strip())
    return data.getvalue()


def upload_excel(base, admin):
    boundary = "mshd-" + secrets.token_hex(12)
    body = (
        f'--{boundary}\r\nContent-Disposition: form-data; name="request_no"\r\n\r\n'
        f'VERIFY-XLSX\r\n--{boundary}\r\n'
        'Content-Disposition: form-data; name="file"; filename="verify.xlsx"\r\n'
        'Content-Type: application/vnd.openxmlformats-officedocument.spreadsheetml.sheet\r\n\r\n'
    ).encode() + workbook() + f"\r\n--{boundary}--\r\n".encode()
    return request(base, "/ingest/requests/excel", "POST", body, {
        **admin, "Content-Type": f"multipart/form-data; boundary={boundary}"
    })


def batch_result(base, number, headers):
    for _ in range(35):
        status, result = request(base, "/ingest/requests/" + number, headers=headers)
        if status != 202:
            return status, result["data"]
        time.sleep(0.2)
    raise AssertionError("异步批次没有完成")


def verify(base, password, key):
    status, credentials = post_json(base, "/auth/login", {"username": "course-admin", "password": password})
    check(status == 200, "人员登录失败")
    admin = {"Authorization": "Bearer " + credentials["data"]["token"]}
    provider = {"X-MSHD-Key": key}
    check(request(base, "/records")[0] == 401, "匿名列表请求应返回 401")

    batch = {
        "request_no": "SYS-20261127-BATCH-01",
        "items": [
            {"line_no": 1, "business_code": AREA, "description": "500平方米"},
            {"line_no": 2, "business_code": PEOPLE, "description": "500平方米"},
            {"line_no": 3, "business_code": AREA[:-1], "description": "300平方米"},
        ],
    }
    status, receipt = post_json(base, "/ingest/requests", batch, provider)
    check(status == 202 and receipt["code"] == "ACCEPTED" and receipt["data"]["total_count"] == 3,
          "API-02 首次应异步受理 3 条")
    status, result = batch_result(base, batch["request_no"], provider)
    check(status == 207 and (result["total_count"], result["success_count"], result["failed_count"],
                            result["review_count"]) == (3, 2, 1, 1), "混合批次的统计有误")
    check([row["result"] for row in result["items"]] == ["成功", "待校核", "失败"], "逐条校验分类有误")
    check(result["items"][1]["errors"][0]["segment"] == "UNIT"
          and result["items"][2]["errors"][0]["segment"] == "LENGTH", "异常码段不正确")
    status, replay = post_json(base, "/ingest/requests", batch, provider)
    check(status == 207 and replay["data"]["items"] == result["items"], "请求重放生成了其他结果")
    batch["items"][0]["description"] = "600平方米"
    check(post_json(base, "/ingest/requests", batch, provider)[0] == 409, "同号异文应返回 409")

    params = {"mode": "live", "region_prefix": "632626", "quality_status": "有效",
              "source_code": "101", "carrier_code": "0", "page": 1, "size": 20}
    status, listing = request(base, "/records?" + urlencode(params), headers=admin)
    check(status == 200 and listing["data"]["total"] == 1, "API-06 查询应只返回一条匹配的有效记录")
    area = listing["data"]["records"][0]
    check(area["business_code"] == AREA and area["version_no"] == 1
          and "果洛新村" in area["region_name"] and area["source_code"] == "101"
          and area["quake_time"].startswith("2021-05-22T02:04:00") and area["subtype_name"] == "砖木"
          and area["indicator_name"] == "一般损坏面积" and area["indicator_value"] == "500"
          and area["unit"] == "平方米", "列表中的原码或解码字段错误")
    params["source_code"] = "120"
    status, empty = request(base, "/records?" + urlencode(params), headers=admin)
    check(status == 200 and empty["data"]["total"] == 0 and empty["data"]["records"] == [], "空结果契约不一致")

    check(upload_excel(base, admin)[0] == 202, "Excel 导入未受理")
    status, excel = batch_result(base, "VERIFY-XLSX", admin)
    check(status == 207 and excel["success_count"] == 1 and excel["failed_count"] == 1,
          "Excel 文本与数值编码应分别接受、隔离")
    check(excel["items"][1]["errors"][0]["segment"] == "FORMAT", "Excel 数值编码未报告格式错误")
    check(excel["items"][1]["business_code"], "Excel 数值编码的原显示值丢失")
    check(request(base, "/ingest/requests/VERIFY-XLSX", headers=provider)[0] == 404,
          "提供方密钥可读取人员上传的批次")
    status, imported = request(base, "/records?" + urlencode({"region_prefix": "632626", "quality_status": "有效"}),
                               headers=admin)
    check(status == 200 and any(row["business_code"] == SHEET_AREA and row["indicator_value"] == "300"
                               for row in imported["data"]["records"]), "Excel 导入的记录无法查询")
    edge = {"request_no": "VERIFY-EXTREME-VALUE", "items": [
        {"line_no": 1, "business_code": PEOPLE, "indicator_value": "100e+2147483647", "unit": "人"}
    ]}
    check(post_json(base, "/ingest/requests", edge, provider)[0] == 202, "极端数值批次未受理")
    status, edge_result = batch_result(base, edge["request_no"], provider)
    check(status == 200 and edge_result["items"][0]["result"] == "成功",
          "极端数值阻塞或破坏了计数规则")
    print("API-02 HTTP 202；混合批次 HTTP 207（有效 1、待校核 1、隔离 1）；重放结果一致，冲突 HTTP 409。")
    print("API-06 HTTP 200；组合筛选、真实地区名称、解码字段和空结果通过。")
    print("Excel 端到端通过；文本编码可查，数值型业务编码按 FORMAT 隔离。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    parser.add_argument("--regions", type=Path, default=DEFAULT_REGIONS)
    options = parser.parse_args()
    with socket.socket() as reservation:
        reservation.bind(("127.0.0.1", 0))
        port = reservation.getsockname()[1]
    env = dict(os.environ, MSHD_ADMIN_PASSWORD=secrets.token_urlsafe(24), MSHD_PROVIDER_KEY=secrets.token_urlsafe(24))
    base = f"http://127.0.0.1:{port}"
    with tempfile.TemporaryDirectory(prefix="mshd-verify-") as tmp:
        logfile = Path(tmp) / "server.log"
        with logfile.open("wb") as log:
            command = [options.java, "-jar", str(options.jar.resolve(strict=True)), f"--server.port={port}",
                       f"--mshd.regions={options.regions.resolve(strict=True)}"]
            flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
            process = subprocess.Popen(command, cwd=tmp, env=env, stdout=log, stderr=subprocess.STDOUT,
                                       creationflags=flags)
            try:
                for _ in range(150):
                    check(process.poll() is None, "服务在启动时退出")
                    try:
                        if request(base, "/health")[0] == 200:
                            break
                    except (URLError, OSError):
                        time.sleep(0.2)
                else:
                    raise AssertionError("服务未在 30 秒内就绪")
                verify(base, env["MSHD_ADMIN_PASSWORD"], env["MSHD_PROVIDER_KEY"])
            except Exception:
                print(logfile.read_text(encoding="utf-8", errors="replace")[-10000:])
                raise
            finally:
                process.terminate()
                try:
                    process.wait(timeout=8)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()


if __name__ == "__main__":
    main()
