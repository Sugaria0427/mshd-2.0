"""Canonical repository verification entry point for MSHD 2.0 (MySQL 8 + Flyway).

Runs JUnit 5 tests + Maven package + isolated MySQL 8 end-to-end acceptance (Iter 1 + Iter 2 + Iter 3).
Optionally runs a local concurrent query benchmark (--perf) for Chapter 7 performance metrics.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import time

REPO_ROOT = Path(__file__).resolve().parent.parent
APP_DIR = REPO_ROOT / "app"
DEFAULT_JAR = APP_DIR / "target" / "mshd-core-2.0.0.jar"
FALLBACK_REGIONS = APP_DIR / "src" / "test" / "resources" / "test-regions.csv"

sys.path.insert(0, str(REPO_ROOT / "scripts"))
from verify_iter1 import (  # noqa: E402
    batch_result,
    post_json,
    request,
    reset_mysql_schema,
    resolve_mysql_config,
    wait_service_ready,
)


def resolve_default_regions() -> Path:
    env_val = os.environ.get("MSHD_REGIONS")
    if env_val:
        return Path(env_val)
    full = REPO_ROOT.parent / "region_code(1).xls"
    if full.is_file():
        return full
    return FALLBACK_REGIONS


DEFAULT_REGIONS = resolve_default_regions()


def resolve_java(explicit: str | None) -> tuple[str, str | None]:
    if explicit:
        p = Path(explicit).resolve()
        return str(p), str(p.parent.parent)
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        cand = Path(java_home) / "bin" / ("java.exe" if os.name == "nt" else "java")
        if cand.is_file():
            return str(cand), str(Path(java_home))
    found = shutil.which("java")
    if found:
        return found, None
    raise RuntimeError("未找到可用的 Java 17+ 运行时，请通过 --java 或 JAVA_HOME 指定")


def run_maven(
    java_home: str | None,
    db_url: str,
    db_user: str,
    db_password: str,
    *,
    allow_non_test: bool = False,
) -> None:
    env = dict(
        os.environ,
        SPRING_DATASOURCE_URL=db_url,
        SPRING_DATASOURCE_USERNAME=db_user,
        SPRING_DATASOURCE_PASSWORD=db_password,
    )
    if java_home:
        env["JAVA_HOME"] = java_home
        env["PATH"] = str(Path(java_home) / "bin") + os.pathsep + env.get("PATH", "")
    mvnw = str(APP_DIR / ("mvnw.cmd" if os.name == "nt" else "mvnw"))
    cmd = [mvnw, "test", "package"]
    if allow_non_test:
        cmd.append("-DargLine=-Dmshd.test.allow-non-test-db=true")
    print("[1/2] 运行 JUnit 5 单元测试、集成测试与 Maven 打包（MySQL 8）...", flush=True)
    subprocess.run(cmd, cwd=APP_DIR, env=env, check=True)


def run_e2e(
    java_exe: str,
    jar: Path,
    regions: Path,
    db_url: str,
    db_user: str,
    db_password: str,
    *,
    allow_non_test: bool = False,
) -> None:
    print("[2/2] 运行 MySQL 8 端到端验收（第 1–3 迭代全链路 + Actuator 健康探针）...", flush=True)
    env = dict(
        os.environ,
        SPRING_DATASOURCE_URL=db_url,
        SPRING_DATASOURCE_USERNAME=db_user,
        SPRING_DATASOURCE_PASSWORD=db_password,
    )
    cmd = [
        sys.executable, str(REPO_ROOT / "scripts" / "verify_iter2.py"),
        "--java", java_exe, "--jar", str(jar), "--regions", str(regions),
    ]
    if allow_non_test:
        cmd.append("--allow-non-test-db")
    subprocess.run(cmd, cwd=REPO_ROOT, env=env, check=True)


def run_perf_baseline(
    java_exe: str,
    jar: Path,
    regions: Path,
    workers: int,
    total_requests: int,
    db_url: str,
    db_user: str,
    db_password: str,
    *,
    allow_non_test: bool = False,
) -> None:
    print(f"[PERF] 启动 MySQL 8 并发基线测试：{workers} 并发线程，总计 {total_requests} 次列表查询...", flush=True)
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    base = f"http://127.0.0.1:{port}"
    creds = {
        "MSHD_ADMIN_PASSWORD": secrets.token_urlsafe(24),
        "MSHD_PROVIDER_KEY": secrets.token_urlsafe(24),
    }
    env = {
        **os.environ,
        **creds,
        "SPRING_DATASOURCE_URL": db_url,
        "SPRING_DATASOURCE_USERNAME": db_user,
        "SPRING_DATASOURCE_PASSWORD": db_password,
    }
    with tempfile.TemporaryDirectory(prefix="mshd-perf-") as tmp:
        root = Path(tmp)
        reset_mysql_schema(java_exe, jar, root, db_url, db_user, db_password, allow_non_test=allow_non_test)
        log = root / "perf-service.log"
        with log.open("wb") as stream:
            flags = subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0
            proc = subprocess.Popen(
                [java_exe, "-jar", str(jar), "--server.address=127.0.0.1", f"--server.port={port}",
                 f"--mshd.regions={regions}", f"--mshd.backup-dir={root / 'backups'}"],
                cwd=tmp, env=env, stdout=stream, stderr=subprocess.STDOUT, creationflags=flags,
            )
            try:
                wait_service_ready(proc, base)

                _, login_resp = post_json(base, "/auth/login", {
                    "username": "course-admin", "password": creds["MSHD_ADMIN_PASSWORD"]
                })
                admin = {"Authorization": "Bearer " + login_resp["data"]["token"]}
                provider = {"X-MSHD-Key": creds["MSHD_PROVIDER_KEY"]}

                # Seed 200 valid records for baseline query
                items = []
                for idx in range(1, 201):
                    sec = f"{idx % 60:02d}"
                    minute = f"{(idx // 60):02d}"
                    code = f"6326262002062021052202{minute}{sec}1010302001"
                    items.append({"line_no": idx, "business_code": code, "description": f"{100 + idx}平方米"})
                post_json(base, "/ingest/requests", {"request_no": "PERF-SEED-01", "items": items}, provider)
                status, _ = batch_result(base, "PERF-SEED-01", provider)
                assert status == 200, f"种子数据导入失败: {status}"

                # Warmup
                for _ in range(10):
                    st, _ = request(base, "/records?mode=live&region_prefix=632626&page=1&size=20", headers=admin)
                    assert st == 200

                def one_query(_: int) -> tuple[int, float]:
                    t0 = time.perf_counter()
                    st, _ = request(base, "/records?mode=live&region_prefix=632626&source_code=101&page=1&size=20",
                                    headers=admin)
                    return st, (time.perf_counter() - t0) * 1000.0

                t_start = time.perf_counter()
                with ThreadPoolExecutor(max_workers=workers) as pool:
                    results = list(pool.map(one_query, range(total_requests)))
                wall = time.perf_counter() - t_start

                ok = [ms for st, ms in results if st == 200]
                ok.sort()
                n = len(ok)
                p50 = ok[int(n * 0.50)] if n else 0
                p95 = ok[min(n - 1, int(n * 0.95))] if n else 0
                p99 = ok[min(n - 1, int(n * 0.99))] if n else 0
                avg = sum(ok) / n if n else 0
                print(
                    f"[PERF] 完成：成功 {n}/{total_requests}（{n * 100.0 / total_requests:.2f}%），"
                    f"总耗时 {wall:.2f}s，QPS {total_requests / wall:.1f}，"
                    f"延迟 ms：min={ok[0]:.2f}, avg={avg:.2f}, p50={p50:.2f}, p95={p95:.2f}, p99={p99:.2f}, max={ok[-1]:.2f}",
                    flush=True,
                )
                assert n == total_requests, "性能基线存在失败请求"
            except Exception:
                print(log.read_text(encoding="utf-8", errors="replace")[-10000:])
                raise
            finally:
                proc.terminate()
                try:
                    proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", default=None, help="Java 17+ 可执行文件路径")
    parser.add_argument("--jar", type=Path, default=DEFAULT_JAR, help="待验收 JAR 路径")
    parser.add_argument("--regions", type=Path, default=DEFAULT_REGIONS, help="地区字典 .xls 路径")
    parser.add_argument("--db-url", default=None, help="MySQL 8 JDBC URL（默认读取 SPRING_DATASOURCE_URL 或 MSHD_DB_*）")
    parser.add_argument("--db-user", default=None, help="MySQL 8 用户名")
    parser.add_argument("--db-password", default=None, help="MySQL 8 密码")
    parser.add_argument("--skip-build", action="store_true", help="跳过 Maven 测试与打包")
    parser.add_argument("--allow-non-test-db", action="store_true", help="显式允许重置名称不含 test 的目标库")
    parser.add_argument("--perf", action="store_true", help="额外执行本机并发查询性能基线测试")
    parser.add_argument("--perf-workers", type=int, default=50, help="性能测试并发线程数（默认 50）")
    parser.add_argument("--perf-requests", type=int, default=500, help="性能测试总请求数（默认 500）")
    args = parser.parse_args()

    java_exe, java_home = resolve_java(args.java)
    db_url, db_user, db_password = resolve_mysql_config(args.db_url, args.db_user, args.db_password)
    print(f"使用 Java: {java_exe}", flush=True)
    print(f"目标 MySQL: {db_url.split('?', 1)[0]} (user={db_user})", flush=True)
    if not args.skip_build:
        run_maven(java_home, db_url, db_user, db_password, allow_non_test=args.allow_non_test_db)
    jar = args.jar.resolve(strict=True)
    regions = args.regions.resolve(strict=True)
    run_e2e(java_exe, jar, regions, db_url, db_user, db_password, allow_non_test=args.allow_non_test_db)
    if args.perf:
        run_perf_baseline(
            java_exe, jar, regions, args.perf_workers, args.perf_requests,
            db_url, db_user, db_password, allow_non_test=args.allow_non_test_db,
        )
    print("全部验证通过。", flush=True)


if __name__ == "__main__":
    main()
