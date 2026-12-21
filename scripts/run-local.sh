#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

HOST="${SERVER_ADDRESS:-127.0.0.1}"
PORT="${SERVER_PORT:-8080}"
JAVA_BIN="${JAVA:-}"
REGIONS="${MSHD_REGIONS:-}"
WORK_DIR="${REPO_ROOT}/app"
DO_BUILD=0

usage() {
  cat <<'EOF'
用法：./scripts/run-local.sh [选项]

选项：
  --host <addr>      监听地址（默认：127.0.0.1）
  --port <port>      监听端口（默认：8080）
  --java <path>      指定 Java 17+ 可执行文件路径
  --regions <path>   指定地区字典文件（.xls 或 .csv）
  --workdir <dir>    指定运行工作目录（默认：app/）
  --build            启动前先运行 ./mvnw -DskipTests package
  -h, --help         显示本帮助信息

必设环境变量（详见 .env.example）：
  MSHD_ADMIN_PASSWORD  至少 12 位
  MSHD_PROVIDER_KEY    至少 16 位，且不得与管理员密码相同
EOF
}

require_value() {
  local opt="$1"
  local val="${2-}"
  if [[ -z "$val" ]]; then
    echo "参数 ${opt} 缺少有效值。" >&2
    usage >&2
    exit 2
  fi
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --host)
      require_value "$1" "${2-}"; HOST="$2"; shift 2 ;;
    --host=*)
      HOST="${1#*=}"; require_value "--host" "$HOST"; shift ;;
    --port)
      require_value "$1" "${2-}"; PORT="$2"; shift 2 ;;
    --port=*)
      PORT="${1#*=}"; require_value "--port" "$PORT"; shift ;;
    --java)
      require_value "$1" "${2-}"; JAVA_BIN="$2"; shift 2 ;;
    --java=*)
      JAVA_BIN="${1#*=}"; require_value "--java" "$JAVA_BIN"; shift ;;
    --regions)
      require_value "$1" "${2-}"; REGIONS="$2"; shift 2 ;;
    --regions=*)
      REGIONS="${1#*=}"; require_value "--regions" "$REGIONS"; shift ;;
    --workdir)
      require_value "$1" "${2-}"; WORK_DIR="$2"; shift 2 ;;
    --workdir=*)
      WORK_DIR="${1#*=}"; require_value "--workdir" "$WORK_DIR"; shift ;;
    --build)
      DO_BUILD=1; shift ;;
    -h|--help)
      usage; exit 0 ;;
    *)
      echo "未知参数：$1" >&2
      usage >&2
      exit 2 ;;
  esac
done

if ! [[ "$PORT" =~ ^[1-9][0-9]*$ ]] || (( 10#$PORT < 1 || 10#$PORT > 65535 )); then
  echo "端口无效：${PORT}（需为无前导零的 1–65535 整数）" >&2
  exit 2
fi

if [[ -z "$HOST" || -z "$WORK_DIR" ]]; then
  echo "--host 与 --workdir 不能为空。" >&2
  exit 2
fi

if [[ -z "${MSHD_ADMIN_PASSWORD:-}" || -z "${MSHD_PROVIDER_KEY:-}" ]]; then
  echo "请先在当前环境设置 MSHD_ADMIN_PASSWORD（至少 12 位）和 MSHD_PROVIDER_KEY（至少 16 位），详见 .env.example。" >&2
  exit 1
fi

if (( ${#MSHD_ADMIN_PASSWORD} < 12 || ${#MSHD_PROVIDER_KEY} < 16 )) || [[ "$MSHD_ADMIN_PASSWORD" == "$MSHD_PROVIDER_KEY" ]]; then
  echo "凭据不满足要求：密码至少 12 位、接入密钥至少 16 位且二者不得相同。" >&2
  exit 1
fi

RESOLVED_JAVA_HOME="${JAVA_HOME:-}"
if [[ -z "$JAVA_BIN" ]]; then
  if [[ -n "$RESOLVED_JAVA_HOME" && -x "${RESOLVED_JAVA_HOME}/bin/java" ]]; then
    JAVA_BIN="${RESOLVED_JAVA_HOME}/bin/java"
  elif command -v java >/dev/null 2>&1; then
    JAVA_BIN="$(command -v java)"
  else
    echo "未找到 Java 17+ 运行时，请通过 --java 或 JAVA_HOME 指定。" >&2
    exit 1
  fi
else
  if [[ ! -x "$JAVA_BIN" ]]; then
    echo "指定的 Java 可执行文件不存在或不可执行：${JAVA_BIN}" >&2
    exit 1
  fi
  JAVA_BIN="$(cd "$(dirname "$JAVA_BIN")" && pwd)/$(basename "$JAVA_BIN")"
  RESOLVED_JAVA_HOME="$(cd "$(dirname "$JAVA_BIN")/.." && pwd)"
fi

if (( DO_BUILD == 1 )); then
  echo "正在打包后端 JAR..."
  if [[ -n "$RESOLVED_JAVA_HOME" ]]; then
    (cd "${REPO_ROOT}/app" && JAVA_HOME="$RESOLVED_JAVA_HOME" PATH="${RESOLVED_JAVA_HOME}/bin:${PATH}" ./mvnw -B -DskipTests package)
  else
    (cd "${REPO_ROOT}/app" && ./mvnw -B -DskipTests package)
  fi
fi

JARS=()
while IFS= read -r candidate; do
  [[ -n "$candidate" ]] && JARS+=("$candidate")
done < <(find "${REPO_ROOT}/app/target" -maxdepth 1 -type f -name 'mshd-core-*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-plain.jar' 2>/dev/null || true)

if (( ${#JARS[@]} == 0 )); then
  echo "未在 ${REPO_ROOT}/app/target 找到可执行 JAR（mshd-core-*.jar）。请先运行 ./app/mvnw package 或附加 --build。" >&2
  exit 1
elif (( ${#JARS[@]} > 1 )); then
  echo "找到多个候选 JAR，请清理 app/target 后重试：${JARS[*]}" >&2
  exit 1
fi
JAR="${JARS[0]}"

if [[ -z "$REGIONS" ]]; then
  FULL_REGIONS="$(cd "${REPO_ROOT}/.." && pwd)/region_code(1).xls"
  FALLBACK_REGIONS="${REPO_ROOT}/app/src/test/resources/test-regions.csv"
  if [[ -f "$FULL_REGIONS" ]]; then
    REGIONS="$FULL_REGIONS"
  elif [[ -f "$FALLBACK_REGIONS" ]]; then
    REGIONS="$FALLBACK_REGIONS"
    echo "提示：未检测到外置全量字典 region_code(1).xls，已回退到内置轻量演示字典：${REGIONS}"
  else
    REGIONS="$FULL_REGIONS"
  fi
fi

if [[ ! -f "$REGIONS" ]]; then
  echo "未找到地区字典文件：${REGIONS}。请通过 --regions 或 MSHD_REGIONS 指定。" >&2
  exit 1
fi

mkdir -p "$WORK_DIR"
WORK_DIR="$(cd "$WORK_DIR" && pwd)"
REGIONS="$(cd "$(dirname "$REGIONS")" && pwd)/$(basename "$REGIONS")"

echo "启动 MSHD 2.0：http://${HOST}:${PORT}/"
echo "使用 Java：${JAVA_BIN}"
echo "地区字典：${REGIONS}"
echo "运行目录：${WORK_DIR}"

cd "$WORK_DIR"
exec "$JAVA_BIN" -jar "$JAR" \
  "--server.address=${HOST}" \
  "--server.port=${PORT}" \
  "--mshd.regions=${REGIONS}"
