#!/usr/bin/env bash
# Build the prebuilt Hermes rootfs archive for one Android ABI.
#
# Usage: scripts/prebuilt-rootfs/build.sh <amd64|arm64> <output.tar.gz>
#
# Contract:
#   - reads the pinned Hermes commit, pnpm lock hash, uv, and Python values from
#     app/src/main/assets/runtime-manifest.json (single source of truth);
#   - builds on linux/amd64 or linux/arm64 via BuildKit/QEMU;
#   - writes a gzip tar of the complete guest rootfs.
#
# The archive contains /opt/hermes (source + .venv), /opt/tools/bin/uv, and the
# pinned standalone Python 3.14 at /opt/tools/python (Hermes' uv.lock is limited
# to Python >=3.14). apt/dpkg run only inside the CI Docker build filesystem,
# never on a device.
set -euo pipefail

die() {
    printf 'error: %s\n' "$*" >&2
    exit 1
}

usage() {
    printf 'usage: %s <amd64|arm64> <output.tar.gz>\n' "${0##*/}" >&2
    exit 2
}

if [[ $# -ne 2 ]]; then
    usage
fi

case "$1" in
    amd64)
        abi='x86_64'
        platform='linux/amd64'
        ;;
    arm64)
        abi='arm64-v8a'
        platform='linux/arm64'
        ;;
    *)
        usage
        ;;
esac

script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
repo_root="$(cd -- "${script_dir}/../.." && pwd)"
manifest="${repo_root}/app/src/main/assets/runtime-manifest.json"
output="$2"

[[ -f "$manifest" ]] || die "runtime manifest not found: $manifest"
[[ "$output" == *.tar.gz ]] || die "output must end with .tar.gz: $output"
command -v docker >/dev/null 2>&1 || die "docker is required"
docker buildx version >/dev/null 2>&1 || die "docker buildx is required"
command -v python3 >/dev/null 2>&1 || die "python3 is required to read the runtime manifest"
command -v gzip >/dev/null 2>&1 || die "gzip is required"
command -v tar >/dev/null 2>&1 || die "tar is required"

manifest_values=()
readarray -t manifest_values < <(
    python3 - "$manifest" "$abi" <<'PY'
import json
import sys

sys.stdout.reconfigure(newline="\n")
path, abi = sys.argv[1], sys.argv[2]
with open(path, encoding="utf-8") as handle:
    manifest = json.load(handle)

uv_target = manifest["tools"]["uv"]["targets"][abi]
python_target = manifest["tools"]["python"]["targets"][abi]
values = [
    manifest["hermes"]["repository"],
    manifest["hermes"]["commit"],
    manifest["hermes"]["pmLockSha256"],
    manifest["tools"]["uv"]["version"],
    uv_target["file"],
    uv_target["sha256"],
    manifest["tools"]["python"]["version"],
    python_target["url"],
    python_target["file"],
    python_target["sha256"],
]
for value in values:
    if not isinstance(value, str) or "\n" in value or "\0" in value:
        raise SystemExit("runtime manifest contains an invalid pinned value")
    print(value)
PY
)
[[ ${#manifest_values[@]} -eq 10 ]] || die "cannot read pinned values from $manifest"

hermes_repository="${manifest_values[0]}"
hermes_commit="${manifest_values[1]}"
hermes_pm_lock_sha256="${manifest_values[2]}"
uv_version="${manifest_values[3]}"
uv_asset="${manifest_values[4]}"
uv_sha256="${manifest_values[5]}"
python_version="${manifest_values[6]}"
python_url="${manifest_values[7]}"
python_asset="${manifest_values[8]}"
python_sha256="${manifest_values[9]}"

[[ "$hermes_repository" =~ ^https://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+\.git$ ]] || die "invalid Hermes repository in manifest: $hermes_repository"
[[ "$hermes_commit" =~ ^[0-9a-f]{40}$ ]] || die "invalid Hermes commit in manifest: $hermes_commit"
[[ "$hermes_pm_lock_sha256" =~ ^[0-9a-f]{64}$ ]] || die "invalid pnpm lock hash in manifest: $hermes_pm_lock_sha256"
[[ "$uv_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+([-.][A-Za-z0-9.-]+)?$ ]] || die "invalid uv version in manifest: $uv_version"
[[ "$uv_sha256" =~ ^[0-9a-f]{64}$ ]] || die "invalid uv hash in manifest: $uv_sha256"
[[ "$uv_asset" =~ ^[A-Za-z0-9._-]+\.tar\.gz$ ]] || die "invalid uv asset name in manifest: $uv_asset"
[[ "$python_version" =~ ^3\.14\.[0-9]+(\+[0-9]+)?$ ]] || die "invalid Python version in manifest: $python_version"
[[ "$python_url" =~ ^https://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/releases/download/[A-Za-z0-9._-]+$ ]] || die "invalid Python URL in manifest: $python_url"
[[ "$python_sha256" =~ ^[0-9a-f]{64}$ ]] || die "invalid Python hash in manifest: $python_sha256"
[[ "$python_asset" =~ ^[A-Za-z0-9._+-]+\.tar\.gz$ ]] || die "invalid Python asset name in manifest: $python_asset"

output_dir="$(dirname -- "$output")"
mkdir -p -- "$output_dir"
output_dir="$(cd -- "$output_dir" && pwd)"
output="${output_dir}/$(basename -- "$output")"

tmp_dir=''
tmp_gz=''
cleanup() {
    [[ -z "$tmp_dir" ]] || rm -rf -- "$tmp_dir"
    [[ -z "$tmp_gz" ]] || rm -f -- "$tmp_gz"
}
trap cleanup EXIT

tmp_dir="$(mktemp -d "${TMPDIR:-/tmp}/xiaoxing-rootfs.XXXXXX")"
tmp_tar="${tmp_dir}/rootfs.tar"
tmp_gz="$(mktemp "${output}.XXXXXX")"

build_args=(
    --file "${script_dir}/Dockerfile"
    --platform "$platform"
    --progress=plain
    --provenance=false
    --build-arg "HERMES_REPOSITORY=${hermes_repository}"
    --build-arg "HERMES_COMMIT=${hermes_commit}"
    --build-arg "HERMES_PM_LOCK_SHA256=${hermes_pm_lock_sha256}"
    --build-arg "UV_VERSION=${uv_version}"
    --build-arg "UV_ASSET=${uv_asset}"
    --build-arg "UV_SHA256=${uv_sha256}"
    --build-arg "PYTHON_VERSION=${python_version}"
    --build-arg "PYTHON_URL=${python_url}"
    --build-arg "PYTHON_ASSET=${python_asset}"
    --build-arg "PYTHON_SHA256=${python_sha256}"
    --output "type=tar,dest=${tmp_tar}"
)

# GitHub Actions exposes these to the step; use its native cache only there.
if [[ -n "${ACTIONS_CACHE_URL:-}" && -n "${ACTIONS_RUNTIME_TOKEN:-}" ]]; then
    build_args+=(
        --cache-from "type=gha,scope=prebuilt-rootfs-${abi}"
        --cache-to "type=gha,mode=max,scope=prebuilt-rootfs-${abi}"
    )
fi

docker buildx build "${build_args[@]}" "${script_dir}"

[[ -s "$tmp_tar" ]] || die "build produced no rootfs tar"

gzip -n -c "$tmp_tar" >"$tmp_gz"
gzip -t "$tmp_gz" || die "gzip verification failed for $tmp_gz"
rm -f -- "$tmp_tar"
tmp_tar=''

listing="$(tar -tzf "$tmp_gz")"
for path in usr/bin/bash opt/tools/bin/uv opt/tools/python/bin/python3.14 opt/hermes/pyproject.toml opt/hermes/.venv/bin/hermes; do
    if ! grep -qxF "$path" <<<"$listing" && ! grep -qxF "./$path" <<<"$listing"; then
        die "rootfs archive is missing required path: /$path"
    fi
done
if ! tar -tvzf "$tmp_gz" | grep -E '^l.*[[:space:]](\./)?bin -> usr/bin$' >/dev/null; then
    die "rootfs archive is missing Ubuntu's /bin -> /usr/bin symlink"
fi
for path in usr/bin/bash opt/tools/bin/uv opt/tools/python/bin/python3.14 opt/hermes/.venv/bin/hermes; do
    if ! tar -tvzf "$tmp_gz" | awk -v path="$path" '$1 ~ /^-rwx/ && ($NF == path || $NF == "./" path) { found=1 } END { exit !found }'; then
        die "rootfs archive path is not executable: /$path"
    fi
done
if grep -Eq '^(\./)?home/xiaoxing/.+' <<<"$listing"; then
    die "rootfs archive contains files under /home/xiaoxing"
fi

mv -f -- "$tmp_gz" "$output"
tmp_gz=''

size="$(wc -c <"$output")"
size="${size//[[:space:]]/}"
printf 'built %s (%s bytes)\n' "$output" "$size"
sha256sum "$output"
