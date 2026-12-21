"""Standard-library deployment smoke checker for MSHD 2.0 HTTP(S) gateways."""

from __future__ import annotations

import argparse
from datetime import datetime, timedelta, timezone
import json
import math
import os
from pathlib import Path
import secrets
import sys
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

SAMPLE_CODE = "632626200206202105220204001010302001"
MAX_RESPONSE_BYTES = 1024 * 1024


class _DeterministicSmokeError(RuntimeError):
    """Non-transient failure that should abort health polling immediately."""


class _RejectRedirects(HTTPRedirectHandler):
    """Fail fast on redirects so smoke checks only target the explicit entry URL."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise _DeterministicSmokeError(f"部署入口发生非预期重定向 ({code}): {req.full_url} -> {newurl}")


def _validate_base_url(base_url: str, timeout: float) -> str:
    parts = urlsplit(base_url)
    if (
        parts.scheme not in {"http", "https"}
        or not parts.hostname
        or parts.username is not None
        or parts.password is not None
        or parts.path not in {"", "/"}
        or parts.query
        or parts.fragment
        or not math.isfinite(timeout)
        or timeout <= 0
    ):
        raise ValueError("--base-url 必须是无凭据的 HTTP(S) 根 URL，--timeout 必须为有限正数")
    return base_url.rstrip("/")


def load_env_file(path: Path) -> dict[str, str]:
    """Parse simple KEY=VALUE lines without invoking a shell (safe for '$' and '()')."""
    if not path.is_file():
        raise FileNotFoundError(f"未找到 --env-file 指定的文件：{path}")
    values: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export "):
            line = line[len("export "):].lstrip()
        if "=" not in line:
            continue
        key, val = line.split("=", 1)
        key = key.strip()
        val = val.strip()
        if not key:
            continue
        if len(val) >= 2 and val[0] == val[-1] and val[0] in {"'", '"'}:
            val = val[1:-1]
        values[key] = val
    return values


class DeploymentSmoke:
    def __init__(self, base_url: str, timeout: float = 60.0, *, use_env_proxy: bool = False) -> None:
        self.base_url = _validate_base_url(base_url, timeout)
        self.timeout = timeout
        handlers = [_RejectRedirects()] if use_env_proxy else [ProxyHandler({}), _RejectRedirects()]
        self.opener = build_opener(*handlers)

    def request(
        self,
        path: str,
        *,
        method: str = "GET",
        payload: dict[str, object] | None = None,
        headers: dict[str, str] | None = None,
        per_req_timeout: float = 10.0,
    ) -> tuple[int, dict[str, str], bytes]:
        parts = urlsplit(path)
        if not path.startswith("/") or parts.netloc or parts.scheme or parts.fragment:
            raise _DeterministicSmokeError(f"必须使用同源绝对路径：{path}")
        req_headers = dict(headers or {})
        body = None
        if payload is not None:
            req_headers["Content-Type"] = "application/json"
            body = json.dumps(payload, ensure_ascii=False, allow_nan=False).encode("utf-8")
        req = Request(self.base_url + path, data=body, headers=req_headers, method=method)
        try:
            with self.opener.open(req, timeout=min(self.timeout, per_req_timeout)) as resp:
                if urlsplit(resp.url).netloc != urlsplit(self.base_url).netloc:
                    raise _DeterministicSmokeError(f"响应跳转至其他主机：{resp.url}")
                hdrs = {k.lower(): v for k, v in resp.headers.items()}
                return resp.status, hdrs, resp.read(MAX_RESPONSE_BYTES)
        except HTTPError as err:
            with err:
                hdrs = {k.lower(): v for k, v in err.headers.items()}
                return err.code, hdrs, err.read(MAX_RESPONSE_BYTES)

    def json_call(
        self,
        path: str,
        *,
        method: str = "GET",
        payload: dict[str, object] | None = None,
        headers: dict[str, str] | None = None,
    ) -> tuple[int, dict[str, str], dict[str, object]]:
        status, hdrs, raw = self.request(path, method=method, payload=payload, headers=headers)
        try:
            data = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            raise RuntimeError(f"{path} 返回了非 JSON 响应 (HTTP {status})") from exc
        if not isinstance(data, dict):
            raise RuntimeError(f"{path} 响应体必须是 JSON 对象 (HTTP {status})")
        return status, hdrs, data

    def wait_for_health(self) -> None:
        deadline = time.monotonic() + self.timeout
        last_error = ""
        while True:
            try:
                status, hdrs, obj = self.json_call("/api/v1/health")
                if status == 200 and obj.get("code") == "OK":
                    if not obj.get("request_id"):
                        raise _DeterministicSmokeError("/api/v1/health 缺少非空 request_id")
                    cache_ctl = hdrs.get("cache-control", "")
                    if "no-store" not in cache_ctl.lower():
                        raise _DeterministicSmokeError(f"/api/v1/health 缺少 Cache-Control: no-store（实际：{cache_ctl!r}）")
                    print(f"[PASS] /api/v1/health -> 200 OK (request_id={obj['request_id']})", flush=True)
                    return
                last_error = f"HTTP {status} code={obj.get('code')!r}"
            except _DeterministicSmokeError:
                raise
            except (URLError, TimeoutError, OSError, RuntimeError) as exc:
                last_error = str(exc)
            if time.monotonic() >= deadline:
                raise TimeoutError(f"等待 {self.base_url}/api/v1/health 就绪超时：{last_error}")
            time.sleep(0.5)

    def check_actuator(self) -> None:
        status, _, raw = self.request("/actuator/health")
        if status == 404:
            print("[INFO] /actuator/health -> 404（待 V1 #3 接入 Spring Boot Actuator，当前跳过）", flush=True)
            return
        if status != 200:
            raise RuntimeError(f"/actuator/health 返回异常 HTTP {status}: {raw.decode('utf-8', errors='replace')[:200]}")
        try:
            obj = json.loads(raw.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as exc:
            raise RuntimeError("/actuator/health 返回 HTTP 200 但响应不是合法 JSON") from exc
        if not isinstance(obj, dict) or obj.get("status") != "UP":
            raise RuntimeError(f"/actuator/health 状态异常：{obj}")
        print("[PASS] /actuator/health -> 200 UP", flush=True)

    def check_homepage(self, *, require_security_headers: bool) -> None:
        status, hdrs, raw = self.request("/")
        if status != 200:
            raise RuntimeError(f"首页 / 返回异常 HTTP {status}")
        lower = raw.lstrip().lower()
        if not (lower.startswith(b"<!doctype html") or b"<html" in lower[:512]):
            raise RuntimeError("首页 / 未返回 HTML 页面")
        if require_security_headers:
            expected_headers = {
                "x-content-type-options": "nosniff",
                "x-frame-options": "sameorigin",
                "referrer-policy": "strict-origin-when-cross-origin",
            }
            for name, expected in expected_headers.items():
                actual = hdrs.get(name, "").strip().lower()
                if actual != expected:
                    raise RuntimeError(f"首页 / 缺少或错误的安全头 {name}（预期 {expected!r}，实际 {actual!r}）")
            print("[PASS] / -> 200 HTML（含全部网关安全响应头）", flush=True)
        else:
            print("[PASS] / -> 200 HTML", flush=True)

    def check_anonymous_rejected(self) -> None:
        status, _, obj = self.json_call("/api/v1/records")
        if status != 401 or obj.get("code") != "UNAUTHORIZED":
            raise RuntimeError(f"匿名访问 /api/v1/records 预期 401 UNAUTHORIZED，实际 HTTP {status}: {obj}")
        print("[PASS] 匿名访问 /api/v1/records -> 401 UNAUTHORIZED", flush=True)

    def check_authenticated(
        self,
        username: str,
        password: str,
        *,
        expect_full_regions: bool,
        smoke_ingest: bool,
        provider_key: str,
    ) -> None:
        status, _, login_obj = self.json_call(
            "/api/v1/auth/login",
            method="POST",
            payload={"username": username, "password": password},
        )
        if status != 200 or login_obj.get("code") != "OK":
            raise RuntimeError(f"管理员登录失败 (HTTP {status}): {login_obj.get('message')}")
        data = login_obj.get("data")
        if not isinstance(data, dict) or not data.get("token"):
            raise RuntimeError("登录响应缺少 token")
        admin = {"Authorization": "Bearer " + str(data["token"])}
        print(f"[PASS] POST /api/v1/auth/login -> 200 (role={data.get('role')})", flush=True)

        status, _, overview = self.json_call("/api/v1/overview", headers=admin)
        if status != 200 or overview.get("code") != "OK":
            raise RuntimeError(f"/api/v1/overview 失败 (HTTP {status}): {overview}")
        print("[PASS] GET /api/v1/overview -> 200 OK", flush=True)

        status, _, inspected = self.json_call(
            "/api/v1/codec/inspect",
            method="POST",
            payload={"business_code": SAMPLE_CODE, "description": "100平方米"},
            headers=admin,
        )
        if status != 200 or inspected.get("code") != "OK":
            raise RuntimeError(f"/api/v1/codec/inspect 失败 (HTTP {status}): {inspected}")
        inspected_data = inspected.get("data")
        inspected_text = json.dumps(inspected_data, ensure_ascii=False)
        if not isinstance(inspected_data, dict) or inspected_data.get("status") != "有效" or "青海" not in inspected_text or "果洛新村" not in inspected_text:
            raise RuntimeError(f"样例编码解码未包含预期地名或状态非有效：{inspected_text[:300]}")
        print("[PASS] POST /api/v1/codec/inspect -> 有效，解码包含 青海 / 果洛新村", flush=True)

        if expect_full_regions:
            status, _, regions = self.json_call("/api/v1/regions/children?parent=", headers=admin)
            if status != 200 or not isinstance(regions.get("data"), list) or len(regions["data"]) < 29:
                count = len(regions.get("data")) if isinstance(regions.get("data"), list) else -1
                raise RuntimeError(f"全量字典核验失败：预期省级节点 >= 29，实际 {count} (HTTP {status})")
            print(f"[PASS] 全量行政区字典核验 -> 省级节点 {len(regions['data'])} 个", flush=True)

        if smoke_ingest:
            if not provider_key:
                raise RuntimeError("--smoke-ingest 需要通过 --provider-key、MSHD_PROVIDER_KEY 或 --env-file 提供接入密钥")
            provider = {"X-MSHD-Key": provider_key}
            now_dt = datetime.now(timezone(timedelta(hours=8)))
            # Backdate quake time by 60s to avoid hard-rejection under small client/server clock skew.
            quake_dt = now_dt - timedelta(seconds=60)
            req_no = f"SMOKE-{now_dt:%Y%m%d%H%M%S}-{secrets.token_hex(3)}"
            code = SAMPLE_CODE[:12] + quake_dt.strftime("%Y%m%d%H%M%S") + SAMPLE_CODE[26:]
            status, _, submit = self.json_call(
                "/api/v1/ingest/requests",
                method="POST",
                payload={
                    "request_no": req_no,
                    "items": [{"line_no": 1, "business_code": code, "description": "12平方米"}],
                },
                headers=provider,
            )
            if status not in (200, 202):
                raise RuntimeError(f"冒烟接入提交失败 (HTTP {status}): {submit}")
            deadline = time.monotonic() + 30.0
            while True:
                st, _, res = self.json_call(f"/api/v1/ingest/requests/{req_no}", headers=provider)
                if st == 200:
                    break
                if st != 202 or time.monotonic() >= deadline:
                    raise RuntimeError(f"冒烟批次 {req_no} 未成功完成 (HTTP {st}): {res}")
                time.sleep(0.25)
            query = urlencode({"mode": "all", "region_prefix": code[:12], "page": 1, "size": 50})
            st, _, recs = self.json_call(f"/api/v1/records?{query}", headers=admin)
            records = (recs.get("data") or {}).get("records") if isinstance(recs.get("data"), dict) else []
            if st != 200 or not any(isinstance(r, dict) and r.get("business_code") == code for r in records):
                raise RuntimeError(f"冒烟接入后未在 /api/v1/records 读回 {code}")
            st, _, audit = self.json_call(
                "/api/v1/audit/events?" + urlencode({"request_no": req_no, "page": 1, "size": 20}),
                headers=admin,
            )
            audit_rows = (audit.get("data") or {}).get("items") if isinstance(audit.get("data"), dict) else None
            if st != 200 or audit_rows is None or len(audit_rows) < 1:
                raise RuntimeError(f"冒烟接入未在 /api/v1/audit/events 找到留痕 {req_no}: {audit}")
            print(f"[PASS] 接入 -> 解码查询 -> 审计留痕闭环 ({req_no})", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://127.0.0.1:18080", help="待检查部署入口根 URL")
    parser.add_argument("--timeout", type=float, default=60.0, help="等待服务就绪超时秒数")
    parser.add_argument("--env-file", type=Path, default=None, help="纯文本解析 .env 凭据文件（避免 shell source 转义问题）")
    parser.add_argument("--admin-user", default=None, help="引导管理员用户名（默认读 MSHD_ADMIN_USERNAME 或 course-admin）")
    parser.add_argument("--admin-password", default=None, help="引导管理员密码（优先于环境变量和 --env-file）")
    parser.add_argument("--provider-key", default=None, help="数据提供方接入密钥（优先于环境变量和 --env-file）")
    parser.add_argument("--expect-full-regions", action="store_true", help="校验全量 58.9 万字典已挂载生效")
    parser.add_argument("--smoke-ingest", action="store_true", help="仅限测试库/CI：执行一次真实写入并核对查询与审计留痕")
    parser.add_argument("--skip-security-headers", action="store_true", help="直连后端（无网关）时跳过网关响应头检查")
    parser.add_argument("--use-env-proxy", action="store_true", help="默认直连绕过 HTTP_PROXY；指定此项才继承环境代理")
    args = parser.parse_args()

    file_env = load_env_file(args.env_file) if args.env_file is not None else {}

    def resolve(cli_val: str | None, key: str, default: str = "") -> str:
        if cli_val is not None:
            return cli_val
        env_val = os.environ.get(key)
        if env_val:
            return env_val
        return file_env.get(key) or default

    admin_user = resolve(args.admin_user, "MSHD_ADMIN_USERNAME", "course-admin")
    admin_password = resolve(args.admin_password, "MSHD_ADMIN_PASSWORD")
    provider_key = resolve(args.provider_key, "MSHD_PROVIDER_KEY")

    checker = DeploymentSmoke(args.base_url, timeout=args.timeout, use_env_proxy=args.use_env_proxy)
    checker.wait_for_health()
    checker.check_actuator()
    checker.check_homepage(require_security_headers=not args.skip_security_headers)
    checker.check_anonymous_rejected()

    if admin_password:
        checker.check_authenticated(
            admin_user,
            admin_password,
            expect_full_regions=args.expect_full_regions,
            smoke_ingest=args.smoke_ingest,
            provider_key=provider_key,
        )
    elif args.expect_full_regions or args.smoke_ingest:
        raise RuntimeError("--expect-full-regions / --smoke-ingest 需要提供 --admin-password、MSHD_ADMIN_PASSWORD 或 --env-file")
    else:
        print("[INFO] 未提供 MSHD_ADMIN_PASSWORD，已跳过登录后检查项", flush=True)

    print("部署冒烟检查全部通过。", flush=True)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"[FAIL] {exc}", file=sys.stderr, flush=True)
        raise SystemExit(1)
