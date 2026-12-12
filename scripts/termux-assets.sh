#!/usr/bin/env bash
# Materialize the exact inputs for an offline APK, outside the tracked source tree.
set -euo pipefail
dest="${1:?Usage: bash scripts/termux-assets.sh OUTPUT_DIRECTORY}/termux"
mkdir -p "$dest"
fetch() {
    local path="$dest/$1" sum="$2" url="$3"
    if [[ -f "$path" ]] && printf '%s  %s\n' "$sum" "$path" | sha256sum -c -; then
        return
    fi
    curl --proto '=https' --proto-redir '=https' -fL --retry 2 -o "$path.part" "$url"
    printf '%s  %s\n' "$sum" "$path.part" | sha256sum -c -
    mv "$path.part" "$path"
}
fetch hermes.deb b1c2341c89587aca39c32e1518d79e8c7520bc6dfa09f7800202b672754fbc2b \
    https://hermes-assets.nousresearch.com/releases/termux/canary/pool/canary.20261204T064749Z-v0.23.6/h/hermes-agent_0.23.6~canary.20261204T064749Z-1_aarch64.deb
fetch bash.deb 26b5b3ab5b0ac0e3b372ac1e7ddd89270519c1eb25b88fe4175485c2de8086b2 \
    https://packages.termux.dev/apt/termux-main/pool/main/b/bash/bash_5.3.20_aarch64.deb
