#!/usr/bin/env bash
# Copyright © 2026 Luiginette contributors
# SPDX-License-Identifier: Apache-2.0
#
# Fetches a shallow, non-recursive checkout of the upstream Marionette reference repository into
# reference/marionette/ (git-ignored). Nested C submodules (openssl, libsrtp, libssh2, libvncserver)
# are intentionally skipped.

set -euo pipefail

UPSTREAM_URL="${MARIONETTE_URL:-https://github.com/TuringSoftware/Marionette.git}"
PINNED_COMMIT="854290c3f68b9f6e46e73fc097eb10842d10f0ac" # v1.0.1-1
TARGET_REF="${1:-${MARIONETTE_REF:-$PINNED_COMMIT}}"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST_DIR="$ROOT_DIR/reference/marionette"

mkdir -p "$DEST_DIR"

if [[ ! -d "$DEST_DIR/.git" ]]; then
    git -C "$DEST_DIR" init --quiet
    git -C "$DEST_DIR" remote add origin "$UPSTREAM_URL"
else
    git -C "$DEST_DIR" remote set-url origin "$UPSTREAM_URL"
fi

echo "Fetching $UPSTREAM_URL @ $TARGET_REF (shallow, no submodules)..."
git -C "$DEST_DIR" fetch --depth 1 --no-recurse-submodules origin "$TARGET_REF"
git -C "$DEST_DIR" checkout --detach --quiet FETCH_HEAD

echo "Reference ready at $DEST_DIR:"
git -C "$DEST_DIR" show -s --format="  %H (%ci) %s" HEAD
