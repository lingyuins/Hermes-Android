#!/system/bin/sh
# Entry point for the relocated Termux package. No root, shell profiles or package manager.
# Keep LF line endings. Android's shell treats a trailing CR as part of the option below.
set -eu
: "${PREFIX:?}" "${HOME:?}" "${HERMES_HOME:?}" "${TMPDIR:?}"
root="$PREFIX/lib/hermes-agent"
usr=data/data/com.termux/files/usr
python="$root/tools/python/$usr"
node="$root/tools/node/$usr"
ffmpeg="$root/tools/ffmpeg/$usr"
export LD_LIBRARY_PATH="$python/lib:$node/lib:$ffmpeg/lib:$root/runtime-libs/lib:$PREFIX/lib"
export HERMES_PYTHON="$root/venv/bin/python"
export HERMES_PYTHON_SRC_ROOT="$root/app"
export HERMES_SITE="$root/venv/lib/python3.14/site-packages"
export HERMES_NODE="$node/bin/node" HERMES_RUNTIME_DIR="$root/tools"
export PYTHONHOME="$python" PYTHONPATH="$root/app:$HERMES_SITE:$root/xiaoxing-sdk"
export PYTHONNOUSERSITE=1 PYTHONUNBUFFERED=1 PYTHONUTF8=1 HERMES_DISABLE_LAZY_INSTALLS=1
export PATH="$PREFIX/bin:$root/venv/bin:$root/tools/npm/bin:$node/bin:$ffmpeg/bin:$root/tools/ripgrep:/system/bin"
export SHELL="$PREFIX/bin/bash"
export SSL_CERT_FILE="$HERMES_SITE/certifi/cacert.pem" REQUESTS_CA_BUNDLE="$HERMES_SITE/certifi/cacert.pem"
if [ "${1-}" = --xiaoxing-check ]; then
    "$SHELL" --noprofile --norc -c 'echo "Bash $BASH_VERSION"'
    exec "$HERMES_PYTHON" -P -c '
import os, site, sys, ssl, sqlite3
site.addsitedir(os.environ["HERMES_SITE"])
import aiohttp, anthropic, docstring_parser, openai
from hermes_cli.main import main
from gateway.platforms.api_server import APIServerAdapter
ssl.create_default_context(cafile=os.environ["SSL_CERT_FILE"])
print("Hermes API Server OK, Python", sys.version.split()[0])'
fi
if [ "${1-}" = gateway ] && [ "${2-}" = run ]; then
    exec "$HERMES_PYTHON" -P "$PREFIX/bin/xiaoxing-gateway.py" "$@"
fi
exec "$HERMES_PYTHON" -P -c 'import os, site, sys; sys.argv[0]="hermes"; site.addsitedir(os.environ["HERMES_SITE"]); from hermes_cli.main import main; sys.exit(main())' "$@"
