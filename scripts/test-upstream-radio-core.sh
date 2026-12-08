#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="$ROOT/build/protocol-tests"
mkdir -p "$BUILD"
c++ -std=c++20 -O2 \
  -I"$ROOT/app/src/main/cpp/upstream" \
  "$ROOT/app/src/main/cpp/upstream/core/companion.cpp" \
  "$ROOT/tests/native/extmem_host.cpp" \
  "$ROOT/tests/native/test_radio.cpp" \
  -o "$BUILD/test_radio"
"$BUILD/test_radio"
