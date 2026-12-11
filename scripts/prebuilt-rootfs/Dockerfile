# Prebuilt Ubuntu 24.04 guest rootfs for the in-app PRoot runtime.
#
# The image filesystem itself is the artifact: scripts/prebuilt-rootfs/build.sh
# exports it as a gzip tar with `docker buildx --output type=tar`. Everything
# installed here must stay usable from a different absolute mount point, so do
# not create users, write to /home/xiaoxing, or leave package-manager caches.
#
# ubuntu:24.04 multi-arch index digest (linux/amd64 + linux/arm64), pinned so a
# moving tag cannot silently change the guest ABI/runtime underneath the pins.
FROM ubuntu:24.04@sha256:168a88cc61bdd95c8f871e3903d4e0a525e340c2b28a70dadd6d1503ecc7c391

ARG HERMES_REPOSITORY
ARG HERMES_COMMIT
ARG HERMES_PM_LOCK_SHA256
ARG UV_VERSION
ARG UV_ASSET
ARG UV_SHA256
ARG PYTHON_VERSION
ARG PYTHON_URL
ARG PYTHON_ASSET
ARG PYTHON_SHA256

SHELL ["/bin/bash", "-euo", "pipefail", "-c"]

ENV DEBIAN_FRONTEND=noninteractive \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8 \
    TZ=UTC \
    HOME=/root \
    PATH=/opt/tools/bin:/opt/tools/python/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    PIP_NO_CACHE_DIR=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    UV_CACHE_DIR=/tmp/uv-cache \
    UV_LINK_MODE=copy \
    UV_NO_PROGRESS=1 \
    UV_PYTHON_DOWNLOADS=never

# Runtime tools plus the build tooling needed for any source wheels.
# Python 3.12 is Ubuntu 24.04's system Python (kept for apt-provided tooling);
# Hermes itself uses the app-pinned standalone CPython 3.14 installed below.
# The base image digest fixes the Ubuntu release; apt archive versions rotate,
# so pinning individual package versions here would make the build brittle.
# hadolint ignore=DL3008
RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        build-essential \
        ca-certificates \
        curl \
        git \
        libffi-dev \
        libssl-dev \
        pkg-config \
        python3.12 \
        python3.12-dev \
        python3.12-venv \
        xz-utils \
    && rm -rf /var/lib/apt/lists/*

# Pinned uv release, verified against the manifest hash before extraction.
RUN curl --proto '=https' --tlsv1.2 -fsSL --retry 5 --retry-delay 2 \
        "https://github.com/astral-sh/uv/releases/download/${UV_VERSION}/${UV_ASSET}" \
        -o /tmp/uv.tar.gz \
    && echo "${UV_SHA256}  /tmp/uv.tar.gz" | sha256sum -c - \
    && mkdir -p /opt/tools/bin \
    && tar -xzf /tmp/uv.tar.gz -C /tmp \
    && uv_dir="$(find /tmp -maxdepth 1 -mindepth 1 -type d -name 'uv-*' -print -quit)" \
    && test -n "${uv_dir}" \
    && install -m 0755 "${uv_dir}/uv" /opt/tools/bin/uv \
    && install -m 0755 "${uv_dir}/uvx" /opt/tools/bin/uvx \
    && rm -rf /tmp/uv.tar.gz "${uv_dir}" \
    && test "$(uv --version | cut -d' ' -f2)" = "${UV_VERSION}"

# Pinned Hermes source plus its locked virtualenv. Hermes' uv.lock targets
# Python >=3.14, so the app-pinned standalone CPython lives in /opt/tools/python
# and the venv is created against it. The fetch is depth-1 so the archive does
# not carry the repository's full object database.
RUN curl --proto '=https' --tlsv1.2 -fsSL --retry 5 --retry-delay 2 \
        "${PYTHON_URL}/${PYTHON_ASSET}" \
        -o /tmp/python.tar.gz \
    && echo "${PYTHON_SHA256}  /tmp/python.tar.gz" | sha256sum -c - \
    && mkdir -p /opt/tools/python \
    && tar -xzf /tmp/python.tar.gz -C /opt/tools/python --strip-components=1 \
    && rm -f /tmp/python.tar.gz \
    && test -x /opt/tools/python/bin/python3 \
    && test "$(/opt/tools/python/bin/python3 -c 'import sys; print("%d.%d.%d" % sys.version_info[:3])')" = "${PYTHON_VERSION%%+*}"

WORKDIR /opt/hermes
RUN git init -q . \
    && git remote add origin "${HERMES_REPOSITORY}" \
    && git fetch -q --depth 1 origin "${HERMES_COMMIT}" \
    && git checkout -q --detach FETCH_HEAD \
    && test "$(git rev-parse HEAD)" = "${HERMES_COMMIT}" \
    && echo "${HERMES_PM_LOCK_SHA256}  pnpm-lock.yaml" | sha256sum -c - \
    && uv lock --check \
    && uv sync --locked --frozen --python /opt/tools/python/bin/python3 \
    && test -x .venv/bin/hermes \
    && test "$(git rev-parse HEAD)" = "${HERMES_COMMIT}" \
    && echo "${HERMES_PM_LOCK_SHA256}  pnpm-lock.yaml" | sha256sum -c -

# Remove build-only packages, apt/dpkg logs, caches, and shell history. The
# export is the flattened filesystem, so purged files do not reach the tar.
RUN apt-get purge -y --auto-remove \
        build-essential \
        libffi-dev \
        libssl-dev \
        pkg-config \
        python3.12-dev \
    && apt-get clean \
    && rm -rf /var/lib/apt/lists/* /var/cache/apt/archives/* /var/log/apt /var/log/dpkg.log /var/log/alternatives.log \
    && find /tmp -mindepth 1 -maxdepth 1 -exec rm -rf {} + \
    && rm -rf /root/.cache /root/.config /root/.local /root/.npm /root/.gitconfig /root/.python_history /root/.bash_history \
    && mkdir -p /home/xiaoxing \
    && chmod 0700 /home/xiaoxing \
    && test -x /opt/tools/bin/uv \
    && test -x /opt/hermes/.venv/bin/hermes \
    && test -z "$(find /home/xiaoxing -mindepth 1 -print -quit)"

# The application binds its private home over /home/xiaoxing and supplies the
# guest environment; these defaults only keep interactive/manual use coherent.
ENV HOME=/home/xiaoxing \
    UV_CACHE_DIR=/home/xiaoxing/.cache/uv

WORKDIR /opt/hermes
CMD ["/bin/bash"]
