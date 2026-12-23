#!/usr/bin/env bash
# Copyright © 2026 Luiginette contributors
# SPDX-License-Identifier: Apache-2.0
#
# Aligns and signs an unsigned Android release APK (such as the Luiginette-release-apk artifact
# produced by CI) using Android Build-Tools zipalign and apksigner, then verifies the signature.
#
# Usage:
#   LUIGINETTE_KEYSTORE_FILE=/path/to/release.keystore \
#   LUIGINETTE_KEYSTORE_PASSWORD=... \
#   LUIGINETTE_KEY_ALIAS=... \
#   LUIGINETTE_KEY_PASSWORD=... \
#   ./scripts/sign-apk.sh <unsigned-apk> [output-apk]

set -euo pipefail

usage() {
    cat >&2 <<'EOF'
Usage: scripts/sign-apk.sh <unsigned-apk> [output-apk]

Required environment variables:
  LUIGINETTE_KEYSTORE_FILE      Path to the JKS / PKCS#12 keystore file
  LUIGINETTE_KEYSTORE_PASSWORD  Keystore password
  LUIGINETTE_KEY_ALIAS          Key alias inside the keystore
  LUIGINETTE_KEY_PASSWORD       Private key password (defaults to keystore password if unset)

Optional environment variables:
  ANDROID_HOME                  Android SDK root (auto-detected if ANDROID_SDK_ROOT is set)
  ANDROID_BUILD_TOOLS_VERSION   Build-Tools version (defaults to newest installed under $ANDROID_HOME)
EOF
    exit 2
}

fail() {
    echo "error: $*" >&2
    exit 1
}

[[ $# -ge 1 && $# -le 2 ]] || usage
INPUT_APK="$1"
if [[ $# -eq 2 ]]; then
    OUTPUT_APK="$2"
else
    case "$INPUT_APK" in
        *-unsigned.apk) OUTPUT_APK="${INPUT_APK%-unsigned.apk}-signed.apk" ;;
        *.apk) OUTPUT_APK="${INPUT_APK%.apk}-signed.apk" ;;
        *) OUTPUT_APK="${INPUT_APK}-signed.apk" ;;
    esac
fi

[[ -f "$INPUT_APK" ]] || fail "input APK not found: $INPUT_APK"

KEYSTORE="${LUIGINETTE_KEYSTORE_FILE:-}"
KS_PASS="${LUIGINETTE_KEYSTORE_PASSWORD:-}"
KEY_ALIAS="${LUIGINETTE_KEY_ALIAS:-}"
KEY_PASS="${LUIGINETTE_KEY_PASSWORD:-$KS_PASS}"

[[ -n "$KEYSTORE" && -f "$KEYSTORE" ]] || fail "set LUIGINETTE_KEYSTORE_FILE to an existing keystore"
[[ -n "$KS_PASS" ]] || fail "set LUIGINETTE_KEYSTORE_PASSWORD"
[[ -n "$KEY_ALIAS" ]] || fail "set LUIGINETTE_KEY_ALIAS"

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[[ -n "$SDK_ROOT" && -d "$SDK_ROOT/build-tools" ]] || fail "ANDROID_HOME is not set to a valid Android SDK"

if [[ -n "${ANDROID_BUILD_TOOLS_VERSION:-}" ]]; then
    BUILD_TOOLS="$SDK_ROOT/build-tools/$ANDROID_BUILD_TOOLS_VERSION"
else
    BUILD_TOOLS="$(find "$SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
fi
[[ -x "$BUILD_TOOLS/zipalign" && -x "$BUILD_TOOLS/apksigner" ]] || fail "zipalign/apksigner not found in $BUILD_TOOLS"

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT
ALIGNED_APK="$WORK_DIR/aligned.apk"

echo "==> Aligning APK with 16 KiB page alignment"
"$BUILD_TOOLS/zipalign" -f -P 16 4 "$INPUT_APK" "$ALIGNED_APK"

echo "==> Signing APK -> $OUTPUT_APK"
mkdir -p "$(dirname "$OUTPUT_APK")"
LUIGINETTE_EFFECTIVE_KEY_PASSWORD="$KEY_PASS" \
    "$BUILD_TOOLS/apksigner" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:LUIGINETTE_KEYSTORE_PASSWORD \
    --key-pass env:LUIGINETTE_EFFECTIVE_KEY_PASSWORD \
    --out "$OUTPUT_APK" \
    "$ALIGNED_APK"

echo "==> Verifying APK signature"
"$BUILD_TOOLS/apksigner" verify --verbose "$OUTPUT_APK"
