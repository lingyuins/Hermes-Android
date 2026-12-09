#!/usr/bin/env bash
# Controlled package-manager/network boundaries; no network or system packages are modified.
set -eu
ROOT="$(cd "$(dirname "$0")/../../../.." && pwd)"
ASSET="$ROOT/app/src/main/assets/hermes-local.sh"
TEST_ROOT="$(mktemp -d)"
trap 'rm -rf "$TEST_ROOT"' EXIT

scenario() (
    export HOME="$TEST_ROOT/$1/home" PREFIX="$TEST_ROOT/$1/prefix"
    mkdir -p "$HOME" "$PREFIX/bin"
    # Load the production functions without dispatching main.
    source <(sed '$d' "$ASSET")
    ensure_layout
    printf '%s' '0123456789abcdef0123456789abcdef' > "$TOKEN_FILE"
    printf '%s' 'preserve private notes' > "$HOME/private-note"
    local mode="$1"
    uname() { printf 'aarch64\n'; }
    running_pid() { return 1; }
    port_listening() { return 1; }
    verify_owned() { return 0; }
    health_ok() { return 0; }
    http_status() { return 0; }
    curl() {
        [ "$mode" != download-failure ] || return 22
        local out=""
        while [ "$#" -gt 0 ]; do
            if [ "$1" = -o ]; then out="$2"; shift; fi
            shift
        done
        printf 'downloaded key' > "$out"
    }
    gpg() {
        printf 'pub:::::::::\n'
        if [ "$mode" = wrong-key ]; then
            printf 'fpr:::::::::AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA:\n'
        else
            printf 'fpr:::::::::%s%s:\n' 'C572B5FDD1A29CCFA9A9' '12B6840B0848E139156D'
        fi
        [ "$mode" != gpg-failure ]
    }
    apt-get() {
        printf '%s\n' "$*" >> "$HERMES_HOME/apt-calls"
        if [ "$mode" = update-failure ] && [ "$1" = update ]; then return 100; fi
        if [ "$mode" = install-failure ] && [ "$1" = install ]; then return 100; fi
        if [ "$1" = install ]; then
            cat > "$PREFIX/bin/hermes" <<'HERMES'
#!/usr/bin/env bash
printf '%s\n' "$*" > "$HERMES_HOME/launched"
printf '%s\n' "$API_SERVER_HOST:$API_SERVER_PORT" > "$HERMES_HOME/bind"
HERMES
            chmod +x "$PREFIX/bin/hermes"
        fi
    }
    case "$mode" in
        existing)
            apt-get install existing
            rm "$HERMES_HOME/apt-calls"
            start_main
            [ ! -e "$HERMES_HOME/apt-calls" ] ;;
        first)
            start_main
            [ "$(wc -l < "$HERMES_HOME/apt-calls")" -eq 2 ]
            grep -q 'signed-by=' "$PREFIX/etc/apt/sources.list.d/hermes-agent.list"
            [ -s "$PREFIX/etc/apt/keyrings/hermes-agent.asc" ] ;;
        invalid-token)
            printf short > "$TOKEN_FILE"
            if (start_main); then exit 1; fi
            [ ! -e "$HERMES_HOME/apt-calls" ]
            [ ! -e "$PID_FILE" ]
            return ;;
        occupied)
            port_listening() { return 0; }
            if (start_main); then exit 1; fi
            [ ! -e "$HERMES_HOME/apt-calls" ]
            [ ! -e "$PID_FILE" ]
            return ;;
        *)
            mkdir -p "$PREFIX/etc/apt/keyrings" "$PREFIX/etc/apt/sources.list.d"
            printf 'old key' > "$PREFIX/etc/apt/keyrings/hermes-agent.asc"
            printf 'old source' > "$PREFIX/etc/apt/sources.list.d/hermes-agent.list"
            if (start_main); then exit 1; fi
            [ ! -e "$PID_FILE" ]
            [ ! -e "$HERMES_HOME/launched" ]
            if [[ "$mode" = download-failure || "$mode" = wrong-key || "$mode" = gpg-failure ]]; then
                [ ! -e "$HERMES_HOME/apt-calls" ]
                [ "$(cat "$PREFIX/etc/apt/keyrings/hermes-agent.asc")" = 'old key' ]
                [ "$(cat "$PREFIX/etc/apt/sources.list.d/hermes-agent.list")" = 'old source' ]
            fi
            return ;;
    esac
    # The detached command must actually have executed, not merely been submitted.
    for ((i=0; i<50; i++)); do
        [ -s "$HERMES_HOME/bind" ] && break
        sleep 0.1
    done
    [ "$(cat "$HERMES_HOME/launched")" = 'gateway run' ]
    [ "$(cat "$HERMES_HOME/bind")" = '127.0.0.1:8642' ]
    [ "$(cat "$HOME/private-note")" = 'preserve private notes' ]
)

for name in first existing download-failure wrong-key gpg-failure update-failure install-failure invalid-token occupied; do
    scenario "$name"
    printf 'PASS %s\n' "$name"
done
