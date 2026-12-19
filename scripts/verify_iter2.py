"""Exercise Chapter 8 acceptance against a packaged second iteration."""
import argparse
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import secrets
import socket
import struct
import subprocess
import tempfile
import time
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from zipfile import ZipFile
import zlib

from verify_iter1 import AREA, DEFAULT_JAR, DEFAULT_REGIONS, PEOPLE, batch_result, post_json, request, verify

def sample_png():
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))
    header = struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header)
            + chunk(b"IDAT", zlib.compress(b"\x00\xf0\x00\x00")) + chunk(b"IEND", b""))


PNG = sample_png()
MEDIA = AREA[:29] + "1" + AREA[30:]
OLD = AREA[:30] + "303001"
DAMAGE = AREA[:30] + "304002"


def call(base, path, headers, *, method="GET", payload=None, expected=200):
    h = dict(headers)
    data = None
    if payload is not None:
        h["Content-Type"] = "application/json"
        data = json.dumps(payload, ensure_ascii=False).encode()
    code, obj = request(base, path, method=method, headers=h, data=data)
    assert code == expected, (path, expected, code, obj)
    return obj.get("data")


def login(base, username, password):
    code, obj = post_json(base, "/auth/login", {"username": username, "password": password})
    assert code == 200, obj
    return {"Authorization": "Bearer " + obj["data"]["token"]}


def multipart_upload(base, admin, code, name, file, attachment_type):
    boundary = "mshd-" + secrets.token_hex(16)
    metadata = json.dumps({"business_code": code, "longitude": 98.21, "latitude": 34.62,
                           "coordinate_source": "课程样例坐标"}).encode()
    body = (
        f'--{boundary}\r\nContent-Disposition: form-data; name="metadata"\r\n\r\n'.encode() + metadata
        + f'\r\n--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{name}"\r\n'
        f'Content-Type: {attachment_type}\r\n\r\n'.encode()
        + file + f"\r\n--{boundary}--\r\n".encode()
    )
    return request(base, "/media", "POST", body, {**admin, "Content-Type": f"multipart/form-data; boundary={boundary}"})


def row(base, headers, code):
    values = call(base, "/records?" + urlencode({"mode": "all", "region_prefix": code[:12]}), headers)
    return next(item for item in values["records"] if item["business_code"] == code)


def accept_two(base, admin_password, provider_key):
    verify(base, admin_password, provider_key)
    admin = login(base, "course-admin", admin_password)
    provider = {"X-MSHD-Key": provider_key}
    password = secrets.token_urlsafe(20)
    for user, role, region in [("teacher", "ANALYST", "632626"), ("other-reader", "ANALYST", "110000"),
                               ("partner", "REQUESTER", "632626"), ("other-partner", "REQUESTER", "632626")]:
        call(base, "/accounts/" + user, admin, method="PUT", payload={"role":role,
             "enabled":True,"region_prefix":region,"event_code":AREA[:26],"password":password})
    analyst, outsider = login(base,"teacher",password),login(base,"other-reader",password)
    receiver, other = login(base,"partner",password),login(base,"other-partner",password)
    assert len(call(base,"/accounts",admin)) == 4
    area = row(base,admin,AREA)
    rid=f"/records/{area['record_id']}"
    assert call(base,rid,analyst)["indicator_value"] == "500"
    call(base,rid,outsider,expected=403)
    call(base,rid+"/corrections",analyst,method="POST",payload={},expected=403)
    call(base,"/accounts/other-reader",admin,method="PUT",
         payload={"enabled":False,"role":"ANALYST","region_prefix":"110000","event_code":AREA[:26]})
    call(base,rid,outsider,expected=401)
    print("A01 账户、地区与事件授权、停用失效", flush=True)

    snap = call(base,"/outputs",receiver,method="POST",expected=201,payload={
        "request_no":"SNAPSHOT","filter":{"event_id":AREA[:26],"quality_status":"有效","disaster_type_code":"302"}})
    assert snap["total_count"] == 1
    call(base,"/outputs/SNAPSHOT",other,expected=404)
    batch="/outputs/SNAPSHOT/batches/1"
    original=call(base,batch,receiver)["records"][0]
    correction={"base_version":area["version_no"],"indicator_value":"601","unit":"平方米","reason":"现场复核"}
    updated=call(base,rid+"/corrections",admin,method="POST",payload=correction)
    assert updated["version_no"]==2
    call(base,rid+"/corrections",admin,method="POST",payload=correction,expected=409)
    assert [v["indicator_value"] for v in call(base,rid+"/versions",admin)]==["601","500"]
    call(base,batch+"/fail",receiver,method="POST",payload={"reason":"教学演示：接收方暂不可用"})
    call(base,batch,receiver,expected=409)
    call(base,batch+"/retry",receiver,method="POST",payload={})
    call(base,batch+"/retry",receiver,method="POST",payload={})
    assert call(base,batch,receiver)["records"][0]==original
    assert call(base,batch+"/ack",receiver,method="POST",payload={})["batches"][0]["attempts"]==2
    assert call(base,batch+"/ack",receiver,method="POST",payload={})["batches"][0]["state"]=="ACKNOWLEDGED"
    print("A02 版本纠错、冲突、快照不变、失败重试和重复确认", flush=True)

    issues=call(base,"/ingest/exceptions",admin)
    assert any(e["request_no"]=="SYS-20261127-BATCH-01" and e["line_no"]==3 for e in issues)
    path="/ingest/requests/SYS-20261127-BATCH-01/items/3/repair"
    call(base,path,admin,method="POST",payload={"business_code":DAMAGE,"indicator_value":"300","unit":"人",
         "reason":"先验证错误不会改动原始行"},expected=400)
    corrected=call(base,path,admin,method="POST",payload={"business_code":DAMAGE,"indicator_value":"300",
                                                         "unit":"平方米","reason":"校正截断段与单位"})
    assert corrected["result"]=="成功"
    call(base,path,admin,method="POST",payload={"business_code":DAMAGE},expected=409)
    assert all(not(e["request_no"]=="SYS-20261127-BATCH-01" and e["line_no"]==3) for e in
               call(base,"/ingest/exceptions",admin))
    print("A03 异常隔离、补正失败保持原状、合法补正和重复保护", flush=True)

    imported = call(base,"/ingest/database",admin,method="POST",expected=202,payload={
        "request_no":"DB-001","after_id":0,"limit":10})
    assert imported["count"]==1 and imported["next_after_id"]==1
    assert batch_result(base,"DB-001",admin)[0]==200
    assert call(base,"/ingest/database",admin,method="POST",payload={
        "request_no":"DB-EMPTY","after_id":1,"limit":10})["count"]==0
    print("A04 外部数据库只读游标导入和空游标",flush=True)

    receipt=call(base,"/dictionaries/releases",admin,method="POST",expected=201,payload={"entries":[
        {"type":"source","code":"101","label":"后方指挥部 V2"},{"type":"source","code":"102","label":"样例数据联络点"}]})
    assert receipt["version"]==2
    call(base,"/dictionaries/releases",admin,method="POST",expected=400,payload={"entries":[
        {"type":"indicator","code":"3999","label":"无效指标"}]})
    assert call(base,rid+"/versions",admin)[0]["source_name"]!="后方指挥部 V2"
    code, out=multipart_upload(base,admin,MEDIA,MEDIA+".png",PNG,"image/png")
    assert code==201,(code,out)
    assert out["data"]["result"]=="成功",out
    media_id=out["data"]["record_id"]
    mpath=f"/api/v1/records/{media_id}/versions/1/media"
    with urlopen(Request(base+mpath,headers=analyst)) as response:
        assert response.headers["Content-Type"]=="image/png" and response.read()==PNG
    call(base,mpath.removeprefix("/api/v1"),outsider,expected=401)
    assert call(base,f"/records/{media_id}",admin)["source_name"]=="后方指挥部 V2"
    bad_status,_=multipart_upload(base,admin,MEDIA,"wrong.png",PNG,"image/png")
    assert bad_status==400
    mapped=call(base,"/map?mode=all",analyst)
    assert mapped["unmapped_count"]>0 and mapped["features"][0]["geometry"]["coordinates"]==[98.21,34.62]
    stats=call(base,"/statistics?mode=all&group_by=source",analyst)
    assert any(i["disaster_type"]=="302" and i["unit"]=="平方米" and i["value"]==601 for i in stats["data"])
    print("A05 字典发布、版本保留、授权媒体、坐标地图、分类统计",flush=True)

    observed=(datetime.now(timezone.utc)-timedelta(days=45)).isoformat()
    response=call(base,"/ingest/requests",provider,method="POST",expected=202,payload={
        "request_no":"OLD-001","items":[{"line_no":1,"business_code":OLD,"description":"99平方米","observed_at":observed}]})
    assert response["total_count"]==1
    assert batch_result(base,"OLD-001",provider)[0]==200
    call(base,"/archive/run",admin,method="POST",payload={})
    old=next(v for v in call(base,"/records?mode=archive",admin)["records"] if v["business_code"]==OLD)
    old_path=f"/records/{old['record_id']}"
    call(base,old_path+"/restore",admin,method="POST",payload={})
    call(base,"/archive/run",admin,method="POST",payload={})
    restored=call(base,old_path,admin)
    assert restored["effective_at"]==old["effective_at"] and not restored["archived"]
    assert all(v["business_code"]!=OLD for v in call(base,"/records?mode=live",admin)["records"])
    assert call(base,"/policy",admin,method="PUT",payload={"live_days":60})["previous_days"]==30
    assert any(v["business_code"]==OLD for v in call(base,"/records?mode=live",admin)["records"])
    print("A06 定时归档路径、检索、恢复保留原时效、动态窗口",flush=True)

    # A07: Regression checks for quality review fixes (DEF-01, DEF-02, DEF-03, DEF-08)
    mag_a = "632626200206202105220204001010101003"
    mag_b = "632626200206202105220205001010101003"
    call(base, "/ingest/requests", provider, method="POST", expected=202, payload={
        "request_no": "REVIEW-MAG-01",
        "items": [
            {"line_no": 1, "business_code": mag_a, "description": "5.4级"},
            {"line_no": 2, "business_code": mag_b, "description": "6.2M"},
        ],
    })
    assert batch_result(base, "REVIEW-MAG-01", provider)[0] == 200
    stats_mag = call(base, "/statistics?mode=all&group_by=source", admin)
    mag_row = next(r for r in stats_mag["data"] if r["disaster_type"] == "101" and r["indicator"] == "003")
    assert mag_row["aggregation"] == "MAX_AVG" and mag_row["unit"] == "级"
    assert abs(float(mag_row["value"]) - 6.2) < 1e-6 and abs(float(mag_row["avg_value"]) - 5.8) < 1e-6
    assert mag_row["record_count"] == 2
    # Event-scoped analyst must only see mag_a within its authorized event
    analyst_mag = next(r for r in call(base, "/statistics?mode=all&group_by=source", analyst)["data"]
                       if r["disaster_type"] == "101" and r["indicator"] == "003")
    assert analyst_mag["record_count"] == 1 and abs(float(analyst_mag["value"]) - 5.4) < 1e-6

    mgr_pass = secrets.token_urlsafe(20)
    call(base, "/accounts/qh-mgr", admin, method="PUT", payload={
        "role": "MANAGER", "enabled": True, "region_prefix": "632626", "password": mgr_pass
    })
    mgr = login(base, "qh-mgr", mgr_pass)
    boundary = "mshd-csv-" + secrets.token_hex(8)
    csv_ok = f"业务编码,描述\n{AREA[:30]}301001,150平方米\n".encode("utf-8")
    body_ok = (
        f'--{boundary}\r\nContent-Disposition: form-data; name="request_no"\r\n\r\nMGR-CSV-01\r\n'
        f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="ok.csv"\r\n'
        f'Content-Type: text/csv\r\n\r\n'
    ).encode() + csv_ok + f"\r\n--{boundary}--\r\n".encode()
    st_ok, _ = request(base, "/ingest/requests/excel", "POST", body_ok,
                       {**mgr, "Content-Type": f"multipart/form-data; boundary={boundary}"})
    assert st_ok == 202 and batch_result(base, "MGR-CSV-01", mgr)[0] == 200

    bad_status, bad_body = request(base, "/records/not-a-number", headers=admin)
    assert bad_status == 400 and bad_body["code"] == "INVALID_PARAM" and bad_body.get("request_id")
    events = call(base, "/events?limit=20", admin)
    assert any(e["action"] == "LOGIN_OK" for e in events)
    print("A07 审评缺陷回归：非可加统计口径、MANAGER范围导入、统一异常信封、脱敏审计事件", flush=True)


def source_fixture(java, jar, root):
    with ZipFile(jar) as archive:
        h2=next(name for name in archive.namelist() if name.startswith("BOOT-INF/lib/h2-"))
        lib=root/"h2.jar"
        lib.write_bytes(archive.read(h2))
    url="jdbc:h2:file:"+str(root/"source").replace("\\","/")
    sql=root/"sample-source.sql"
    sql.write_text("""
        CREATE TABLE mshd_disaster_source(source_id BIGINT PRIMARY KEY,business_code VARCHAR(36),
            description VARCHAR(120),indicator_value VARCHAR(80),unit VARCHAR(16),observed_at VARCHAR(40),
            reported_at VARCHAR(40),longitude DECIMAL(10,6),latitude DECIMAL(10,6),coordinate_source VARCHAR(40));
        INSERT INTO mshd_disaster_source(source_id,business_code,indicator_value,unit)
            VALUES(1,'632626200206202105220204001010305001','35','m2');
        CREATE USER fixture PASSWORD 'fixture-only';
        GRANT SELECT ON mshd_disaster_source TO fixture;
        """,encoding="utf-8")
    subprocess.run([java,"-cp",str(lib),"org.h2.tools.RunScript","-url",url,"-user","sa","-script",str(sql)],
                   cwd=root,check=True,capture_output=True)
    return url+";IFEXISTS=TRUE;ACCESS_MODE_DATA=r"


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java",default="java")
    parser.add_argument("--jar",type=Path,default=DEFAULT_JAR)
    parser.add_argument("--regions",type=Path,default=DEFAULT_REGIONS)
    opts=parser.parse_args()
    jar=opts.jar.resolve(strict=True)
    regions=opts.regions.resolve(strict=True)
    with tempfile.TemporaryDirectory(prefix="mshd-v2-accept-") as temporary:
        root=Path(temporary)
        creds={"MSHD_ADMIN_PASSWORD":secrets.token_urlsafe(24),"MSHD_PROVIDER_KEY":secrets.token_urlsafe(24)}
        source=source_fixture(opts.java,jar,root)
        env={**os.environ,**creds,"MSHD_SOURCE_JDBC_URL":source,"MSHD_SOURCE_USERNAME":"fixture",
             "MSHD_SOURCE_PASSWORD":"fixture-only","MSHD_ARCHIVE_DELAY_MS":"60000"}
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1",0))
            port=reservation.getsockname()[1]
        base=f"http://127.0.0.1:{port}"
        log=root/"service.log"
        with log.open("wb") as stream:
            process=subprocess.Popen([opts.java,"-jar",str(jar),f"--server.port={port}", f"--mshd.regions={regions}"],
                                     cwd=root,env=env,stdout=stream,stderr=subprocess.STDOUT)
            try:
                for _ in range(150):
                    assert process.poll() is None, "服务退出"
                    try:
                        if request(base,"/health")[0]==200:
                            break
                    except (OSError,URLError):
                        time.sleep(.2)
                else:
                    raise RuntimeError("服务未就绪")
                accept_two(base,creds["MSHD_ADMIN_PASSWORD"],creds["MSHD_PROVIDER_KEY"])
            except Exception:
                print(log.read_text(encoding="utf-8",errors="replace")[-13000:])
                raise
            finally:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()


if __name__=="__main__":
    main()
