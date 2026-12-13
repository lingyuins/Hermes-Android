#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
bash -n scripts/termux-assets.sh
sh -n app/src/main/assets/termux-hermes.sh
python3 -c 'import ast, pathlib; ast.parse(pathlib.Path("app/src/main/assets/termux-gateway.py").read_text())'
if [[ -n "${TERMUX_TEST_ASSETS:-}" ]]; then
    bash scripts/termux-assets.sh "$TERMUX_TEST_ASSETS"
fi
bash gradlew --stacktrace :app:testDebugUnitTest :app:assembleDebugAndroidTest \
    :app:assembleDebug :app:assembleRelease :app:lintDebug
