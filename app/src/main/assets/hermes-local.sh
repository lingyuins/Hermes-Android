#!/usr/bin/env bash
# 小星 Hermes Android · 固定的 Termux 本机运行脚本。
#
# 该文件是应用内置资产，只能通过 RUN_COMMAND 意图以 fixed 操作运行：
#   status | start | stop | doctor | setup
# 它不接受任意命令；首次启动自动从官方签名仓库安装，不修改或删除 ~/.hermes。
#
# 数据目录固定为 $HOME/.hermes-xiaoxing（HERMES_HOME），与应用其它配置隔离。
# API 只绑定回环 127.0.0.1:8642。令牌由应用经 RUN_COMMAND 的 stdin 交付并写入
# $HERMES_HOME/token（0600），不进入命令行参数，也不打印到终端。

set -u

HOME_DIR="${HOME:-/data/data/com.termux/files/home}"
PREFIX_DIR="${PREFIX:-/data/data/com.termux/files/usr}"
HERMES_HOME="${HOME_DIR}/.hermes-xiaoxing"
BIN_DIR="${HERMES_HOME}/bin"
RUN_DIR="${HERMES_HOME}/run"
LOG_DIR="${HERMES_HOME}/logs"
LOG_FILE="${LOG_DIR}/gateway.log"
PID_FILE="${RUN_DIR}/gateway.pid"
ID_FILE="${RUN_DIR}/gateway.id"
TOKEN_FILE="${HERMES_HOME}/token"
SCRIPT_FILE="${BIN_DIR}/hermes-local.sh"
PORT="8642"
BIND="127.0.0.1"
PORT_HEX="21C2"
DOCS_URL="https://hermesagent.com/docs/getting-started/termux"
REPOSITORY="https://hermes-assets.nousresearch.com/releases/termux/canary"
KEY_FINGERPRINT="C572B5FDD1A29CCFA9A912B6840B0848E139156D"
ACTION="${1:-}"
TOKEN=""
LOCK_DIR=""

say() { printf '%s\n' "$*"; }
warn() { printf '%s\n' "$*" >&2; }
die() { warn "小星：$*"; exit 1; }

termux_prefix_ok() { [ -d "$PREFIX_DIR" ] && [ -d "${HOME_DIR}" ]; }
arch_ok() {
    case "$(uname -m 2>/dev/null)" in
        aarch64|arm64|arm64-v8a) return 0 ;;
        *) return 1 ;;
    esac
}

ensure_layout() {
    if [ -L "$HERMES_HOME" ]; then
        die "HERMES_HOME 不能是符号链接，以免把专用数据写入其它目录。"
    fi
    mkdir -p "$BIN_DIR" "$RUN_DIR" "$LOG_DIR" 2>/dev/null \
        || die "无法创建 $HERMES_HOME。请检查 Termux 存储与权限。"
    chmod 700 "$HERMES_HOME" "$BIN_DIR" "$RUN_DIR" "$LOG_DIR" 2>/dev/null || true
}

acquire_lock() {
    [ -n "$LOCK_DIR" ] && return 0
    mkdir "$RUN_DIR/lock" 2>/dev/null \
        || die "另一个小星 Hermes 操作正在进行；请稍后重试。"
    LOCK_DIR="$RUN_DIR/lock"
    trap 'rmdir "$LOCK_DIR" 2>/dev/null || true' EXIT INT TERM
}

find_hermes() {
    if [ -x "$PREFIX_DIR/bin/hermes" ]; then
        printf '%s' "$PREFIX_DIR/bin/hermes"
    elif command -v hermes >/dev/null 2>&1; then
        command -v hermes
    else
        return 1
    fi
}

read_pid() {
    [ -s "$PID_FILE" ] || return 1
    cat "$PID_FILE" 2>/dev/null || return 1
}

read_id() {
    [ -s "$ID_FILE" ] || return 1
    cat "$ID_FILE" 2>/dev/null || return 1
}

load_token() {
    [ -s "$TOKEN_FILE" ] || return 1
    TOKEN="$(cat "$TOKEN_FILE" 2>/dev/null || true)"
    [ -n "$TOKEN" ]
}

pid_alive() {
    [ -n "${1:-}" ] && kill -0 "$1" 2>/dev/null
}

proc_cmdline() {
    tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null || true
}

env_has() {
    tr '\0' '\n' < "/proc/$1/environ" 2>/dev/null | grep -Fqx "$2"
}

# 只把“带小星写入的随机身份标记 + 专用 HERMES_HOME”的进程认定为自有进程。
verify_owned() {
    local pid="${1:-}" id="${2:-}" cmd
    [ -n "$pid" ] && [ -n "$id" ] || return 1
    [ -r "/proc/$pid/environ" ] || return 1
    pid_alive "$pid" || return 1
    env_has "$pid" "XIAOXING_HERMES_GATEWAY_ID=$id" || return 1
    env_has "$pid" "HERMES_HOME=$HERMES_HOME" || return 1
    cmd="$(proc_cmdline "$pid")"
    case "$cmd" in
        *hermes*) ;;
        *) return 1 ;;
    esac
    return 0
}

owned_pids() {
    local id="${1:-}" dir pid
    [ -n "$id" ] || return 1
    for dir in /proc/[0-9]*; do
        [ -d "$dir" ] || continue
        pid="${dir#/proc/}"
        verify_owned "$pid" "$id" && printf '%s\n' "$pid"
    done
    return 0
}

running_pid() {
    local id pid found
    id="$(read_id)" || return 1
    pid="$(read_pid)" || pid=""
    if [ -n "$pid" ] && verify_owned "$pid" "$id"; then
        printf '%s' "$pid"
        return 0
    fi
    found="$(owned_pids "$id" | head -n 1)"
    [ -n "$found" ] || return 1
    printf '%s' "$found"
}

port_listening() {
    # 只认 LISTEN (0A)；仅匹配端口会误判已连接/半关闭的套接字。
    grep -qE "[:]${PORT_HEX}[[:space:]]+[0-9A-Fa-f]+:[0-9A-Fa-f]{4}[[:space:]]+0A[[:space:]]" /proc/net/tcp 2>/dev/null && return 0
    grep -qE "[:]${PORT_HEX}[[:space:]]+[0-9A-Fa-f]+:[0-9A-Fa-f]{4}[[:space:]]+0A[[:space:]]" /proc/net/tcp6 2>/dev/null && return 0
    return 1
}

# 返回 0=200，2=401/403，1=连接失败、超时或其它状态。
# 连接和响应都放进后台子 shell，并用 5 秒看门狗兜底；/dev/tcp 的 connect 本身没有超时参数。
http_status() {
    local path="${1:-/health}" token="${2:-}" line rc conn_pid watchdog_pid
    (
        { exec 3<>"/dev/tcp/${BIND}/${PORT}"; } 2>/dev/null || exit 1
        {
            printf 'GET %s HTTP/1.0\r\nHost: %s:%s\r\n' "$path" "$BIND" "$PORT"
            if [ -n "$token" ]; then
                printf 'Authorization: Bearer %s\r\n' "$token"
            fi
            printf 'Connection: close\r\n\r\n'
        } >&3 || exit 1
        IFS= read -r -t 5 line <&3 || { exec 3<&- 3>&-; exit 1; }
        exec 3<&- 3>&-
        case "$line" in
            *" 200 "*) exit 0 ;;
            *" 401 "*) exit 2 ;;
            *" 403 "*) exit 2 ;;
            *) exit 1 ;;
        esac
    ) &
    conn_pid=$!
    ( sleep 5; kill -TERM "$conn_pid" 2>/dev/null ) >/dev/null 2>&1 &
    watchdog_pid=$!
    wait "$conn_pid"
    rc=$?
    kill -TERM "$watchdog_pid" 2>/dev/null || true
    wait "$watchdog_pid" 2>/dev/null || true
    return "$rc"
}

health_ok() { http_status /health >/dev/null 2>&1; }

report_health() {
    local pid="${1:-}" code
    if health_ok; then
        say "- 健康检查：http://${BIND}:${PORT}/health 返回 200"
    else
        say "- 健康检查：暂未通过；应用会独立复查，请同时查看日志"
    fi
    if load_token; then
        http_status /health/detailed "$TOKEN" >/dev/null 2>&1
        code=$?
        if [ "$code" -eq 2 ]; then
            say "- 令牌检查：运行实例的 API_SERVER_KEY 与保存的令牌不一致"
        elif [ "$code" -eq 0 ]; then
            say "- 令牌检查：API Token 匹配"
        fi
    else
        say "- 令牌检查：本地令牌文件缺失或为空"
    fi
}

terminate_owned() {
    local pid="${1:-}" id="${2:-}" i=0
    verify_owned "$pid" "$id" || return 0
    kill -TERM "$pid" 2>/dev/null || return 0
    while [ "$i" -lt 20 ]; do
        pid_alive "$pid" || return 0
        sleep 0.5
        i=$((i + 1))
    done
    # KILL 前再次校验归属，避免 PID 在等待期间被系统复用给其它进程。
    if ! verify_owned "$pid" "$id"; then
        return 0
    fi
    warn "小星：进程 $pid 未在 10 秒内退出，发送 KILL（仅该已重新验证归属的 PID）。"
    kill -KILL "$pid" 2>/dev/null || true
    i=0
    while [ "$i" -lt 10 ]; do
        pid_alive "$pid" || return 0
        sleep 0.5
        i=$((i + 1))
    done
    return 1
}

stop_owned() {
    local pid="${1:-}" id="${2:-}" p found=0 ok=1
    if [ -n "$pid" ] && verify_owned "$pid" "$id"; then
        found=1
        terminate_owned "$pid" "$id" || ok=0
    else
        for p in $(owned_pids "$id"); do
            verify_owned "$p" "$id" || continue
            found=1
            terminate_owned "$p" "$id" || ok=0
        done
    fi
    [ "$found" -eq 1 ] || return 1
    [ "$ok" -eq 1 ]
}

strip_env_value() {
    local value="${1:-}"
    value="${value#"${value%%[![:space:]]*}"}"
    value="${value%"${value##*[![:space:]]}"}"
    case "$value" in
        \"*\") value="${value#\"}"; value="${value%\"}" ;;
        \'*\') value="${value#\'}"; value="${value%\'}" ;;
    esac
    printf '%s' "$value"
}

# .env 会覆盖进程环境。为避免覆盖用户配置，只检查相关键是否会让本次启动失效。
check_env_file() {
    local file="${HERMES_HOME}/.env" line key value
    [ -f "$file" ] || return 0
    while IFS= read -r line || [ -n "$line" ]; do
        line="${line#"${line%%[![:space:]]*}"}"
        case "$line" in
            ""|\#*) continue ;;
            export\ *) line="${line#export }" ;;
        esac
        key="${line%%=*}"
        value="$(strip_env_value "${line#*=}")"
        case "$key" in
            API_SERVER_KEY)
                if [ "$value" != "$TOKEN" ]; then
                    warn "小星：${file} 已配置不同的 API_SERVER_KEY（或为空）。"
                    warn "为避免覆盖你的配置，脚本不会修改该文件，也不会启动网关。"
                    warn "请手动统一令牌，或删除该行后重试。"
                    return 1
                fi
                ;;
            API_SERVER_ENABLED)
                case "$value" in
                    1|true|TRUE|True|yes|on) ;;
                    *)
                        warn "小星：${file} 中 API_SERVER_ENABLED=${value}，会阻止 API 启动。"
                        warn "请手动改为 true 后重试；脚本不会修改你的 .env。"
                        return 1
                        ;;
                esac
                ;;
            API_SERVER_HOST)
                if [ "$value" != "$BIND" ]; then
                    warn "小星：${file} 中 API_SERVER_HOST=${value}，不是回环地址。"
                    warn "为安全起见，脚本不会以非回环地址启动；请手动修改后重试。"
                    return 1
                fi
                ;;
            API_SERVER_PORT)
                if [ "$value" != "$PORT" ]; then
                    warn "小星：${file} 中 API_SERVER_PORT=${value}，与约定的 ${PORT} 不同。"
                    warn "请手动修改后重试；脚本不会修改你的 .env。"
                    return 1
                fi
                ;;
        esac
    done < "$file"
    return 0
}

# 只在命令缺失时安装，不升级已有 Hermes。APT 验证签名和包哈希；禁止降级为无签名安装。
ensure_hermes() {
    find_hermes >/dev/null && return 0
    say "首次使用：正在从 Hermes 官方 Termux 签名仓库下载并安装…"
    say "下载与安装可能耗时数分钟，请保持联网，不要关闭 Termux。"
    command -v apt-get >/dev/null || die "Termux 缺少 apt-get；请先修复基础环境。"
    (
        set -o pipefail
        export DEBIAN_FRONTEND=noninteractive
        if ! command -v curl >/dev/null || ! command -v gpg >/dev/null; then
            apt-get update || exit 1
            apt-get install -y --no-install-recommends -o Dpkg::Options::=--force-confold curl gnupg || exit 1
        fi
        local key fingerprint keyring source
        key="$(mktemp "$RUN_DIR/repository-key.XXXXXX")" || exit 1
        trap 'rm -f "$key"' EXIT
        curl --fail --location --show-error --proto '=https' --proto-redir '=https' \
            --connect-timeout 20 --max-time 180 "$REPOSITORY/key.asc" -o "$key" || exit 1
        fingerprint="$(gpg --batch --with-colons --show-keys "$key" | awk -F: '
            $1 == "pub" { primary = 1; count++; next }
            primary && $1 == "fpr" { print $10; primary = 0 }
            END { if (count != 1) exit 1 }
        ')" || exit 1
        if [ "$fingerprint" != "$KEY_FINGERPRINT" ]; then
            warn "仓库公钥指纹不匹配，已拒绝安装；未关闭签名验证。"
            exit 1
        fi
        keyring="$PREFIX_DIR/etc/apt/keyrings/hermes-agent.asc"
        source="$PREFIX_DIR/etc/apt/sources.list.d/hermes-agent.list"
        mkdir -p "${keyring%/*}" "${source%/*}" || exit 1
        chmod 644 "$key" || exit 1
        mv -f "$key" "$keyring" || exit 1
        printf '%s\n' "deb [signed-by=$keyring] $REPOSITORY hermes-canary main" > "$source" || exit 1
        apt-get update || exit 1
        apt-get install -y --no-install-recommends -o Dpkg::Options::=--force-confold hermes-agent || exit 1
    ) || die "Hermes 下载或安装失败，未启动。请检查上方网络、签名或包管理器错误后重试。"
    find_hermes >/dev/null || die "安装完成但未找到 hermes，未启动。请运行诊断。"
    say "Hermes 安装完成。"
}

print_official_warning() {
    warn "官方说明：Hermes 的 Android/Termux 包当前不能可靠运行（canary 渠道，stable 未发布）。"
    warn "该包仅支持标准 Termux（com.termux、arm64-v8a、标准前缀）。"
    warn "文档：${DOCS_URL}"
}

status_main() {
    termux_prefix_ok || die "当前不是标准 Termux 环境；需要 ${PREFIX_DIR} 与 ${HOME_DIR}。"
    say "小星 · Hermes 本机运行状态"
    if arch_ok; then
        say "- 架构：$(uname -m)"
    else
        say "- 架构：$(uname -m)（官方包仅支持 aarch64 / arm64-v8a）"
    fi
    say "- Termux 前缀：${PREFIX_DIR}"
    say "- HERMES_HOME：${HERMES_HOME}"
    if [ -f "$SCRIPT_FILE" ]; then
        say "- 固定脚本：已部署（${SCRIPT_FILE}）"
    else
        say "- 固定脚本：未部署"
    fi

    local hb pid
    if hb="$(find_hermes)"; then
        say "- hermes：${hb}"
    else
        say "- hermes：未安装（点击“下载并启动”将自动安装）"
    fi

    pid="$(running_pid)" || pid=""
    if [ -n "$pid" ]; then
        say "- 网关：运行中（PID ${pid}，归属已校验）"
        report_health "$pid"
        say "- 日志：${LOG_FILE}"
    else
        say "- 网关：未运行，或不属于小星启动/验证的进程"
        if port_listening; then
            say "- 端口 ${BIND}:${PORT}：已被其他进程监听；小星不会结束未知进程"
        else
            say "- 端口 ${BIND}:${PORT}：空闲"
        fi
    fi
    if load_token; then
        say "- 令牌：已保存（不显示内容）"
    else
        say "- 令牌：缺失或为空"
    fi
    say "提示：Android 可能息屏或内存紧张时回收后台进程，无法保证 7×24 稳定运行。"
    say "官方提示：Termux 包当前只有 canary 渠道，官方文档标注不能可靠运行。"
    if ! arch_ok; then print_official_warning; fi
}

start_main() {
    termux_prefix_ok || die "当前不是标准 Termux 环境；需要 ${PREFIX_DIR} 与 ${HOME_DIR}。"
    ensure_layout
    acquire_lock

    arch_ok || die "官方 Hermes Termux 包仅支持 aarch64（arm64-v8a）；当前为 $(uname -m)。"
    print_official_warning

    local hb existing code pid id i ok=0

    load_token || die "缺少 API Token。请先在应用的环境设置中填写至少 16 位令牌，再启动。"
    [ "${#TOKEN}" -ge 16 ] || die "API Token 太短：Hermes 要求至少 16 位，请重新填写。"
    chmod 600 "$TOKEN_FILE" 2>/dev/null || true

    check_env_file || exit 1

    existing="$(running_pid)" || existing=""
    if [ -n "$existing" ]; then
        http_status /health/detailed "$TOKEN" >/dev/null 2>&1
        code=$?
        if [ "$code" -eq 0 ]; then
            say "本机 Hermes 网关已运行（PID ${existing}），API Token 匹配。"
            say "- API：http://${BIND}:${PORT}/v1（仅回环）"
            return 0
        elif [ "$code" -eq 2 ]; then
            say "已运行的网关令牌与当前配置不同，将先停止小星自有进程再以当前令牌启动。"
            id="$(read_id)" || id=""
            stop_owned "$existing" "$id" || die "无法停止旧的小星网关；请查看日志后手动重试。"
            sleep 0.5
        else
            warn "网关进程在运行（PID ${existing}），但健康检查未通过。"
            warn "请查看日志：${LOG_FILE}"
            return 1
        fi
    fi

    if port_listening; then
        die "端口 ${BIND}:${PORT} 已被其他进程占用，且不是小星可验证的网关。小星不会结束未知进程；请先停止占用方或改用其他端口。"
    fi

    ensure_hermes
    hb="$(find_hermes)" || die "未找到已安装的 hermes。"

    id="xiaoxing-$(date +%s)-$$-${RANDOM}${RANDOM}"
    printf '%s' "$id" > "$ID_FILE" || die "无法写入身份文件。"
    chmod 600 "$ID_FILE" 2>/dev/null || true
    : > "$LOG_FILE" || die "无法写入日志文件。"
    chmod 600 "$LOG_FILE" 2>/dev/null || true

    (
        export HERMES_HOME="$HERMES_HOME"
        export XIAOXING_HERMES_GATEWAY_ID="$id"
        export API_SERVER_ENABLED="true"
        export API_SERVER_HOST="$BIND"
        export API_SERVER_PORT="$PORT"
        export API_SERVER_KEY="$TOKEN"
        nohup "$hb" gateway run < /dev/null >> "$LOG_FILE" 2>&1 &
        printf '%s' "$!" > "$PID_FILE"
    )
    chmod 600 "$PID_FILE" 2>/dev/null || true

    pid="$(read_pid)" || pid=""
    i=0
    while [ "$i" -lt 60 ]; do
        if [ -z "$pid" ] || ! verify_owned "$pid" "$id"; then
            local found
            found="$(owned_pids "$id" | head -n 1)"
            if [ -n "$found" ]; then
                pid="$found"
                printf '%s' "$pid" > "$PID_FILE" 2>/dev/null || true
            fi
        fi
        if [ -n "$pid" ] && verify_owned "$pid" "$id"; then
            if health_ok; then
                ok=1
                break
            fi
        elif [ "$i" -ge 6 ] && ! pid_alive "$pid"; then
            break
        fi
        i=$((i + 1))
        sleep 0.5
    done

    if [ "$ok" -eq 1 ]; then
        say "本机 Hermes 网关已启动（PID ${pid}，归属已校验）。"
        say "- API：http://${BIND}:${PORT}/v1（仅回环，应用会独立复查）"
        say "- HERMES_HOME：${HERMES_HOME}"
        say "- 日志：${LOG_FILE}"
        http_status /health/detailed "$TOKEN" >/dev/null 2>&1
        if [ "$?" -eq 2 ]; then
            warn "警告：/health/detailed 拒绝了当前令牌；请检查 ${HERMES_HOME}/.env 是否覆盖了 API_SERVER_KEY。"
        fi
        say "提示：Android 可能息屏或内存紧张时回收后台进程，无法保证 7×24 稳定运行。"
        return 0
    fi

    warn "启动命令已发出，但 30 秒内未通过 /health 检查。进程可能仍在启动，或已失败。"
    warn "日志（末 40 行）：${LOG_FILE}"
    tail -n 40 "$LOG_FILE" >&2 2>/dev/null || true
    return 1
}

stop_main() {
    termux_prefix_ok || die "当前不是标准 Termux 环境。"
    ensure_layout
    acquire_lock

    local id pid
    id="$(read_id)" || id=""
    pid="$(read_pid)" || pid=""
    if [ -z "$id" ]; then
        say "没有找到小星网关的身份记录；未结束任何进程。"
        return 0
    fi

    if [ -n "$pid" ] && verify_owned "$pid" "$id"; then
        say "正在停止小星网关（PID ${pid}）…"
    else
        say "PID 文件无效，将按随机身份标记查找小星自有进程…"
    fi

    if stop_owned "$pid" "$id"; then
        rm -f "$PID_FILE" "$ID_FILE" 2>/dev/null || true
        say "已停止小星启动并验证归属的 Hermes 网关。"
        sleep 0.5
        if port_listening; then
            say "注意：端口 ${BIND}:${PORT} 仍被监听，但它不是小星可验证的进程；未结束任何未知进程。"
        fi
    else
        warn "未找到可验证归属的小星网关；未结束任何进程。"
        if port_listening; then
            warn "端口 ${BIND}:${PORT} 仍被其他进程监听；请检查是否为你的另一个 Hermes 实例。"
        fi
        return 1
    fi
}

doctor_main() {
    local critical=0 hb value
    say "小星 · Hermes 本机体检"
    if termux_prefix_ok; then
        say "- Termux 前缀：正常（${PREFIX_DIR}）"
    else
        warn "- Termux 前缀：异常，需要标准 Termux ${PREFIX_DIR}"
        critical=1
    fi
    if arch_ok; then
        say "- 架构：$(uname -m)（受支持）"
    else
        warn "- 架构：$(uname -m)（官方包仅支持 aarch64 / arm64-v8a）"
        critical=1
    fi

    for value in bash grep tr head tail nohup; do
        if command -v "$value" >/dev/null 2>&1; then
            say "- 命令 ${value}：可用"
        else
            warn "- 命令 ${value}：缺失（基础 Termux 环境可能不完整）"
        fi
    done
    for value in curl gpg pkg; do
        if command -v "$value" >/dev/null 2>&1; then
            say "- 可选命令 ${value}：可用"
        else
            say "- 可选命令 ${value}：未安装"
        fi
    done

    if hb="$(find_hermes)"; then
        say "- hermes：${hb}"
        if command -v timeout >/dev/null 2>&1; then
            value="$(timeout 20 "$hb" --version 2>&1 | head -n 1)"
        else
            value="$("$hb" --version 2>&1 | head -n 1)"
        fi
        [ -n "$value" ] && say "  版本：${value}"
    else
        warn "- hermes：未找到。点击“下载并启动”将自动安装官方签名包。"
        critical=1
    fi

    if [ -d "$HERMES_HOME" ]; then
        say "- HERMES_HOME：存在（${HERMES_HOME}）"
    else
        say "- HERMES_HOME：尚未创建；首次 start 会创建"
    fi
    [ -f "$HERMES_HOME/config.yaml" ] && say "- 配置：config.yaml 已存在（不会修改）" || say "- 配置：尚无 config.yaml；请运行 setup"
    [ -f "$HERMES_HOME/.env" ] && say "- 密钥文件：.env 已存在（脚本不会修改；start 仅检查冲突）" || say "- 密钥文件：.env 尚未创建"
    load_token && say "- 令牌：已保存（不显示内容）" || warn "- 令牌：缺失；start 前请在应用设置中填写"

    local pid
    pid="$(running_pid)" || pid=""
    if [ -n "$pid" ]; then
        say "- 网关：运行中（PID ${pid}，归属已校验）"
        report_health "$pid"
    else
        say "- 网关：未运行"
        if port_listening; then
            warn "- 端口 ${BIND}:${PORT}：被其他进程监听；小星不会结束未知进程"
        fi
    fi

    if [ -f "$PREFIX_DIR/etc/apt/sources.list.d/hermes-agent.list" ]; then
        say "- APT 仓库：已配置（canary）"
    else
        say "- APT 仓库：未配置"
    fi
    if [ -f "$PREFIX_DIR/etc/apt/keyrings/hermes-agent.asc" ]; then
        say "- 仓库公钥：已存在"
        say "  预期主指纹：${KEY_FINGERPRINT}"
        say "  gpg --show-keys --with-fingerprint \"$PREFIX_DIR/etc/apt/keyrings/hermes-agent.asc\""
    else
        say "- 仓库公钥：未安装"
    fi

    print_official_warning
    say "提示：后台进程受 Android 电池与内存策略影响，不提供 7×24 持续运行保证。"
    return "$critical"
}

setup_main() {
    termux_prefix_ok || die "当前不是标准 Termux 环境；需要 ${PREFIX_DIR} 与 ${HOME_DIR}。"
    ensure_layout
    acquire_lock
    print_official_warning
    arch_ok || die "官方包仅支持 aarch64（arm64-v8a）；当前为 $(uname -m)。"
    ensure_hermes
    local hb
    hb="$(find_hermes)" || die "未找到已安装的 hermes。"
    rmdir "$LOCK_DIR" || die "无法释放安装锁。"
    LOCK_DIR=""
    trap - EXIT INT TERM
    export HERMES_HOME="$HERMES_HOME"
    say "即将运行 Hermes 官方交互式配置：$hb setup"
    say "- 配置与数据写入专用目录：${HERMES_HOME}"
    say "- 不会使用或修改 ~/.hermes；不会删除已有会话、记忆、技能"
    say "- 按官方提示配置模型提供商，完成后回到小星点击“下载并启动”"
    say ""
    exec "$hb" setup
}

main() {
    termux_prefix_ok || die "未检测到标准 Termux 前缀 ${PREFIX_DIR}。"
    case "$ACTION" in
        status) status_main ;;
        start) start_main ;;
        stop) stop_main ;;
        doctor) doctor_main ;;
        setup) setup_main ;;
        "") die "缺少操作。仅支持 status、start、stop、doctor、setup。" ;;
        *) die "不支持的操作。仅支持 status、start、stop、doctor、setup。" ;;
    esac
}

main "$@"
