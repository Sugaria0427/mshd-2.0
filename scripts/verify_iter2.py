"""Exercise Chapter 8 acceptance against a packaged JAR backed by MySQL 8."""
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
from urllib.parse import urlencode
from urllib.request import Request, urlopen
import zlib

from verify_iter1 import (
    AREA,
    DEFAULT_JAR,
    DEFAULT_REGIONS,
    PEOPLE,
    batch_result,
    post_json,
    request,
    reset_mysql_schema,
    resolve_mysql_config,
    run_mysql_sql,
    verify,
    wait_service_ready,
)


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
        call(base, "/accounts/" + user, admin, method="PUT", payload={"role": role,
             "enabled": True, "region_prefix": region, "event_code": AREA[:26], "password": password})
    analyst, outsider = login(base, "teacher", password), login(base, "other-reader", password)
    receiver, other = login(base, "partner", password), login(base, "other-partner", password)
    assert len(call(base, "/accounts", admin)) == 5
    area = row(base, admin, AREA)
    rid = f"/records/{area['record_id']}"
    assert call(base, rid, analyst)["indicator_value"] == "500"
    call(base, rid, outsider, expected=403)
    call(base, rid + "/corrections", analyst, method="POST", payload={}, expected=403)
    call(base, "/accounts/other-reader", admin, method="PUT",
         payload={"enabled": False, "role": "ANALYST", "region_prefix": "110000", "event_code": AREA[:26]})
    call(base, rid, outsider, expected=401)
    print("A01 账户、地区与事件授权、停用失效", flush=True)

    snap = call(base, "/outputs", receiver, method="POST", expected=201, payload={
        "request_no": "SNAPSHOT", "filter": {"event_id": AREA[:26], "quality_status": "有效", "disaster_type_code": "302"}})
    assert snap["total_count"] == 1
    call(base, "/outputs/SNAPSHOT", other, expected=404)
    batch = "/outputs/SNAPSHOT/batches/1"
    original = call(base, batch, receiver)["records"][0]
    correction = {"base_version": area["version_no"], "indicator_value": "601", "unit": "平方米", "reason": "现场复核"}
    updated = call(base, rid + "/corrections", admin, method="POST", payload=correction)
    assert updated["version_no"] == 2
    call(base, rid + "/corrections", admin, method="POST", payload=correction, expected=409)
    assert [v["indicator_value"] for v in call(base, rid + "/versions", admin)] == ["601", "500"]
    call(base, batch + "/fail", receiver, method="POST", payload={"reason": "教学演示：接收方暂不可用"})
    call(base, batch, receiver, expected=409)
    call(base, batch + "/retry", receiver, method="POST", payload={})
    call(base, batch + "/retry", receiver, method="POST", payload={})
    assert call(base, batch, receiver)["records"][0] == original
    assert call(base, batch + "/ack", receiver, method="POST", payload={})["batches"][0]["attempts"] == 2
    assert call(base, batch + "/ack", receiver, method="POST", payload={})["batches"][0]["state"] == "ACKNOWLEDGED"
    print("A02 版本纠错、冲突、快照不变、失败重试和重复确认", flush=True)

    issues = call(base, "/ingest/exceptions", admin)
    assert any(e["request_no"] == "SYS-20261127-BATCH-01" and e["line_no"] == 3 for e in issues)
    path = "/ingest/requests/SYS-20261127-BATCH-01/items/3/repair"
    call(base, path, admin, method="POST", payload={"business_code": DAMAGE, "indicator_value": "300", "unit": "人",
         "reason": "先验证错误不会改动原始行"}, expected=400)
    corrected = call(base, path, admin, method="POST", payload={"business_code": DAMAGE, "indicator_value": "300",
                                                                 "unit": "平方米", "reason": "校正截断段与单位"})
    assert corrected["result"] == "成功"
    call(base, path, admin, method="POST", payload={"business_code": DAMAGE}, expected=409)
    assert all(not (e["request_no"] == "SYS-20261127-BATCH-01" and e["line_no"] == 3) for e in
               call(base, "/ingest/exceptions", admin))
    print("A03 异常隔离、补正失败保持原状、合法补正和重复保护", flush=True)

    imported = call(base, "/ingest/database", admin, method="POST", expected=202, payload={
        "request_no": "DB-001", "after_id": 0, "limit": 10})
    assert imported["count"] == 1 and imported["next_after_id"] == 1
    assert batch_result(base, "DB-001", admin)[0] == 200
    assert call(base, "/ingest/database", admin, method="POST", payload={
        "request_no": "DB-EMPTY", "after_id": 1, "limit": 10})["count"] == 0
    print("A04 外部数据库只读游标导入和空游标", flush=True)

    receipt = call(base, "/dictionaries/releases", admin, method="POST", expected=201, payload={"entries": [
        {"type": "source", "code": "101", "label": "后方指挥部 V2"}, {"type": "source", "code": "102", "label": "样例数据联络点"}]})
    assert receipt["version"] == 2
    call(base, "/dictionaries/releases", admin, method="POST", expected=400, payload={"entries": [
        {"type": "indicator", "code": "3999", "label": "无效指标"}]})
    assert call(base, rid + "/versions", admin)[0]["source_name"] != "后方指挥部 V2"
    code, out = multipart_upload(base, admin, MEDIA, MEDIA + ".png", PNG, "image/png")
    assert code == 201, (code, out)
    assert out["data"]["result"] == "成功", out
    media_id = out["data"]["record_id"]
    mpath = f"/api/v1/records/{media_id}/versions/1/media"
    with urlopen(Request(base + mpath, headers=analyst)) as response:
        assert response.headers["Content-Type"] == "image/png" and response.read() == PNG
    call(base, mpath.removeprefix("/api/v1"), outsider, expected=401)
    assert call(base, f"/records/{media_id}", admin)["source_name"] == "后方指挥部 V2"
    bad_status, _ = multipart_upload(base, admin, MEDIA, "wrong.png", PNG, "image/png")
    assert bad_status == 400
    mapped = call(base, "/map?mode=all", analyst)
    assert mapped["unmapped_count"] > 0 and mapped["features"][0]["geometry"]["coordinates"] == [98.21, 34.62]
    stats = call(base, "/statistics?mode=all&group_by=source", analyst)
    assert any(i["disaster_type"] == "302" and i["unit"] == "平方米" and i["value"] == 601 for i in stats["data"])
    print("A05 字典发布、版本保留、授权媒体、坐标地图、分类统计", flush=True)

    observed = (datetime.now(timezone.utc) - timedelta(days=45)).isoformat()
    response = call(base, "/ingest/requests", provider, method="POST", expected=202, payload={
        "request_no": "OLD-001", "items": [{"line_no": 1, "business_code": OLD, "description": "99平方米", "observed_at": observed}]})
    assert response["total_count"] == 1
    assert batch_result(base, "OLD-001", provider)[0] == 200
    call(base, "/archive/run", admin, method="POST", payload={})
    old = next(v for v in call(base, "/records?mode=archive", admin)["records"] if v["business_code"] == OLD)
    old_path = f"/records/{old['record_id']}"
    call(base, old_path + "/restore", admin, method="POST", payload={})
    call(base, "/archive/run", admin, method="POST", payload={})
    restored = call(base, old_path, admin)
    assert restored["effective_at"] == old["effective_at"] and not restored["archived"]
    assert all(v["business_code"] != OLD for v in call(base, "/records?mode=live", admin)["records"])
    assert call(base, "/policy", admin, method="PUT", payload={"live_days": 60})["previous_days"] == 30
    assert any(v["business_code"] == OLD for v in call(base, "/records?mode=live", admin)["records"])
    print("A06 定时归档路径、检索、恢复保留原时效、动态窗口", flush=True)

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

    # A08: Iteration 3 & full-requirement acceptance
    provs = call(base, "/regions/children?parent=", admin)
    assert any(p["code"] == "63" for p in provs), provs
    villages = call(base, "/regions/children?parent=632626200", admin)
    assert any(v["code"] == "632626200206" for v in villages), villages
    searched = call(base, "/regions/search?q=%E6%9E%9C%E6%B4%9B%E6%96%B0%E6%9D%91", admin)
    assert any(r["code"] == "632626200206" for r in searched), searched

    inspected = call(base, "/codec/inspect", admin, method="POST", payload={
        "region_code": "632626200206", "quake_time": "2021-05-22T02:04:00",
        "source_code": "101", "carrier_code": "0", "disaster_type_code": "302",
        "indicator_code": "001", "description": "500平方米"
    })
    assert inspected["business_code"] == AREA and inspected["status"] == "有效"

    deg_code = AREA[:30] + "203002"
    call(base, "/ingest/requests", provider, method="POST", expected=202, payload={
        "request_no": "ITER3-DEG-01",
        "items": [{"line_no": 1, "business_code": deg_code, "description": "严重"}],
    })
    assert batch_result(base, "ITER3-DEG-01", provider)[0] == 200
    ov = call(base, "/overview?mode=all", admin)
    assert ov["valid_count"] >= 5 and len(ov["by_major"]) >= 2
    map_v3 = call(base, "/map?mode=all", admin)
    assert any(p["code"] == "63" and p["total"] >= 5 for p in map_v3["province_summary"])
    st_v3 = call(base, "/statistics?mode=all&group_by=source", admin)
    assert any(d["disaster_type"] == "203" and d["counts"].get("严重", 0) >= 1 for d in st_v3["distributions"])

    call(base, "/outputs", receiver, method="POST", expected=201, payload={
        "request_no": "SNAP-MEDIA-01", "filter": {"mode": "all", "carrier_code": "1"}
    })
    media_batch = call(base, "/outputs/SNAP-MEDIA-01/batches/1", receiver)
    media_ref = media_batch["records"][0]["media_ref"]
    assert media_ref.startswith("/api/v1/records/") and media_ref.endswith("/media")
    with urlopen(Request(base + media_ref, headers={**receiver, "Range": "bytes=0-7"})) as resp:
        assert resp.status == 206 and resp.read() == PNG[:8]

    with urlopen(Request(base + "/api/v1/records/export?mode=all&format=xlsx", headers=admin)) as resp:
        xlsx_bytes = resp.read()
        assert resp.status == 200 and xlsx_bytes[:2] == b"PK"

    rb = call(base, "/dictionaries/rollback", admin, method="POST", payload={"target_version": 1})
    assert rb["active_version"] == 1
    assert call(base, "/dictionaries/current", admin)["version"] == 1

    call(base, "/audit/events", analyst, expected=403)
    audit_denied = call(base, "/audit/events?action=ACCESS_DENIED&result=DENIED", admin)
    assert audit_denied["total"] >= 1
    audit_ingest = call(base, "/audit/events?request_no=ITER3-DEG-01", admin)
    assert audit_ingest["total"] >= 1 and audit_ingest["items"][0]["action"] == "INGEST_SUBMIT"

    bk = call(base, "/backups", admin, method="POST", expected=201, payload={"note": "e2e-iter3"})
    bk_id = bk["backup_id"]
    assert bk["status"] == "SUCCESS" and len(bk["checksum"]) == 64 and bk["media_count"] >= 1
    bk_catalog = call(base, "/backups", admin)
    assert bk_catalog["last_successful_backup"]["backup_id"] == bk_id and bk_catalog["latest_rpo_seconds"] >= 0
    ver = call(base, f"/backups/{bk_id}/verify", admin, method="POST", payload={})
    assert ver["verified"] is True and ver["diff_count"] == 0

    call(base, "/policy", admin, method="PUT", payload={"live_days": 88})
    restored_job = call(base, f"/backups/{bk_id}/restore", admin, method="POST", payload={})
    assert restored_job["verify_result"] == "PASSED" and restored_job["status"] == "COMPLETED"
    admin = login(base, "course-admin", admin_password)
    assert call(base, "/policy", admin)["live_days"] == 60

    snap_path = Path(bk["location"]) / "snapshot.json"
    snap_path.write_text(snap_path.read_text(encoding="utf-8") + "\n", encoding="utf-8")
    ver_bad = call(base, f"/backups/{bk_id}/verify", admin, method="POST", payload={})
    assert ver_bad["verified"] is False and ver_bad["diff_count"] >= 1
    bad_restore_status, bad_restore_body = request(base, f"/backups/{bk_id}/restore", method="POST", data=b"{}",
                                                   headers={**admin, "Content-Type": "application/json"})
    assert bad_restore_status == 409 and bad_restore_body["code"] == "BACKUP_CORRUPTED"
    assert len(call(base, "/restores", admin)) >= 2
    print("A08 第 3 迭代闭环验收：地区5级级联、编解码助手、受灾程度分布、REQUESTER媒体Range、XLSX导出、字典回退、M11审计与M12备份恢复核验", flush=True)


def prepare_mysql_source_fixture(java_exe, jar, root, url, user, password):
    run_mysql_sql(java_exe, jar, root, url, user, password, [
        "DROP TABLE IF EXISTS mshd_disaster_source",
        """
        CREATE TABLE mshd_disaster_source (
            source_id BIGINT PRIMARY KEY,
            business_code VARCHAR(36) NOT NULL,
            description VARCHAR(120),
            indicator_value VARCHAR(80),
            unit VARCHAR(16),
            observed_at VARCHAR(40),
            reported_at VARCHAR(40),
            longitude DECIMAL(10,6),
            latitude DECIMAL(10,6),
            coordinate_source VARCHAR(40)
        ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
        """,
        """
        INSERT INTO mshd_disaster_source(source_id, business_code, indicator_value, unit)
        VALUES (1, '632626200206202105220204001010305001', '35', 'm2')
        """,
    ])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default="java")
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR)
    parser.add_argument("--regions", type=Path, default=DEFAULT_REGIONS)
    parser.add_argument("--db-url", default=None, help="MySQL 8 JDBC URL（默认读取 SPRING_DATASOURCE_URL 或 MSHD_DB_*）")
    parser.add_argument("--db-user", default=None, help="MySQL 8 用户名")
    parser.add_argument("--db-password", default=None, help="MySQL 8 密码")
    parser.add_argument("--no-reset-db", action="store_true", help="启动前不清空目标测试库")
    parser.add_argument("--allow-non-test-db", action="store_true", help="显式允许重置名称不含 test 的目标库")
    opts = parser.parse_args()
    jar = opts.jar.resolve(strict=True)
    regions = opts.regions.resolve(strict=True)
    db_url, db_user, db_password = resolve_mysql_config(opts.db_url, opts.db_user, opts.db_password)

    with tempfile.TemporaryDirectory(prefix="mshd-v2-accept-") as temporary:
        root = Path(temporary)
        if not opts.no_reset_db:
            reset_mysql_schema(opts.java, jar, root, db_url, db_user, db_password,
                               allow_non_test=opts.allow_non_test_db)

        creds = {"MSHD_ADMIN_PASSWORD": secrets.token_urlsafe(24), "MSHD_PROVIDER_KEY": secrets.token_urlsafe(24)}
        raw_source = os.environ.get("MSHD_SOURCE_JDBC_URL", "").strip()
        external_source = bool(raw_source)
        if external_source:
            source_url = raw_source
            source_user = os.environ.get("MSHD_SOURCE_USERNAME", "")
            source_pass = os.environ.get("MSHD_SOURCE_PASSWORD", "")
        else:
            source_url = db_url
            source_user = db_user
            source_pass = db_password
        env = {
            **os.environ,
            **creds,
            "SPRING_DATASOURCE_URL": db_url,
            "SPRING_DATASOURCE_USERNAME": db_user,
            "SPRING_DATASOURCE_PASSWORD": db_password,
            "MSHD_SOURCE_JDBC_URL": source_url,
            "MSHD_SOURCE_USERNAME": source_user,
            "MSHD_SOURCE_PASSWORD": source_pass,
            "MSHD_ARCHIVE_DELAY_MS": "60000",
        }
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            port = reservation.getsockname()[1]
        base = f"http://127.0.0.1:{port}"
        log = root / "service.log"
        with log.open("wb") as stream:
            flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
            process = subprocess.Popen(
                [opts.java, "-jar", str(jar), "--server.address=127.0.0.1", f"--server.port={port}",
                 f"--mshd.regions={regions}",
                 f"--mshd.backup-dir={root / 'backups'}"],
                cwd=root, env=env, stdout=stream, stderr=subprocess.STDOUT, creationflags=flags,
            )
            try:
                wait_service_ready(process, base)
                if not external_source:
                    prepare_mysql_source_fixture(opts.java, jar, root, db_url, db_user, db_password)
                accept_two(base, creds["MSHD_ADMIN_PASSWORD"], creds["MSHD_PROVIDER_KEY"])
            except Exception:
                print(log.read_text(encoding="utf-8", errors="replace")[-13000:])
                raise
            finally:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
                if not external_source:
                    try:
                        run_mysql_sql(opts.java, jar, root, db_url, db_user, db_password,
                                      ["DROP TABLE IF EXISTS mshd_disaster_source"])
                    except RuntimeError:
                        pass


if __name__ == "__main__":
    main()
