#!/usr/bin/env bash
set -euo pipefail

# Builds an offline pre-verified (and optionally pre-DEXed) toolchain .zip bundle
# matching app/src/main/assets/toolchain_manifest.json and prints pinned SHA-256 values.
#
# Usage:
#   scripts/build-ondevice-toolchain-bundle.sh [output-zip-path]
#
# Requirements:
#   - curl, jq, python3 (or zip), sha256sum
#   - Optional: D8_JAR=/path/to/r8.jar to pre-DEX artifacts marked requiresDexBootstrap=true

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MANIFEST="${MANIFEST:-$REPO_ROOT/app/src/main/assets/toolchain_manifest.json}"
OUT_ZIP="${1:-$REPO_ROOT/build/forgepal-toolchain-offline-bundle.zip}"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

for tool in curl jq sha256sum python3; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Required tool '$tool' not found on PATH." >&2
    exit 1
  fi
done

mkdir -p "$WORK_DIR/bundle" "$(dirname "$OUT_ZIP")"

count="$(jq '.artifacts | length' "$MANIFEST")"
echo "Downloading $count artifact(s) defined in $MANIFEST ..."

UPDATED_MANIFEST="$WORK_DIR/toolchain_manifest.pinned.json"
cp "$MANIFEST" "$UPDATED_MANIFEST"

for ((i = 0; i < count; i++)); do
  id="$(jq -r ".artifacts[$i].id" "$MANIFEST")"
  rel="$(jq -r ".artifacts[$i].relativePath" "$MANIFEST")"
  url="$(jq -r ".artifacts[$i].url" "$MANIFEST")"
  mirror="$(jq -r ".artifacts[$i].mirrorUrl // empty" "$MANIFEST")"
  entry="$(jq -r ".artifacts[$i].extractEntryPath // empty" "$MANIFEST")"
  needs_dex="$(jq -r ".artifacts[$i].requiresDexBootstrap" "$MANIFEST")"

  echo "[$((i + 1))/$count] $id -> $rel"
  dl_file="$WORK_DIR/${id}.download"
  if ! curl -fsSL --retry 3 "$url" -o "$dl_file"; then
    if [[ -n "$mirror" ]]; then
      echo "  Primary failed; falling back to mirror: $mirror"
      curl -fsSL --retry 3 "$mirror" -o "$dl_file"
    else
      echo "ERROR: Failed to download $url and no mirrorUrl is configured." >&2
      exit 1
    fi
  fi

  target_file="$WORK_DIR/bundle/$rel"
  mkdir -p "$(dirname "$target_file")"

  if [[ -n "$entry" ]]; then
    python3 - "$dl_file" "$entry" "$target_file" <<'PY'
import sys, zipfile
src, entry, dst = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(src, "r") as zf:
    with zf.open(entry) as zin, open(dst, "wb") as zout:
        zout.write(zin.read())
PY
  else
    cp "$dl_file" "$target_file"
  fi

  if [[ "$needs_dex" == "true" && -n "${D8_JAR:-}" && -f "$D8_JAR" ]]; then
    dex_out="${target_file%.jar}.dex.jar"
    echo "  Pre-DEXing $rel -> $(basename "$dex_out")"
    if ! java -Xmx4g -cp "$D8_JAR" com.android.tools.r8.D8 --min-api 26 --output "$dex_out" "$target_file"; then
      echo "  WARNING: Pre-DEX failed for $id; removing partial output (device will bootstrap or retry)" >&2
      rm -f "$dex_out"
    fi
  fi

  sha="$(sha256sum "$target_file" | awk '{print $1}')"
  size="$(stat -c%s "$target_file")"
  jq ".artifacts[$i].sha256 = \"$sha\" | .artifacts[$i].sizeBytes = $size" "$UPDATED_MANIFEST" > "$UPDATED_MANIFEST.tmp"
  mv "$UPDATED_MANIFEST.tmp" "$UPDATED_MANIFEST"
  echo "  sha256=$sha sizeBytes=$size"
done

cp "$UPDATED_MANIFEST" "$WORK_DIR/bundle/toolchain_manifest.json"

python3 - "$WORK_DIR/bundle" "$OUT_ZIP" <<'PY'
import os, sys, zipfile
root, out_zip = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
    for dirpath, _, filenames in os.walk(root):
        for fn in sorted(filenames):
            full = os.path.join(dirpath, fn)
            arc = os.path.relpath(full, root).replace(os.sep, "/")
            zf.write(full, arc)
PY

if [[ "${WRITE_MANIFEST:-0}" == "1" ]]; then
  cp "$UPDATED_MANIFEST" "$MANIFEST"
  echo "Pinned manifest written to: $MANIFEST"
fi

echo "Offline bundle written to: $OUT_ZIP"
echo "Pinned manifest copy saved at stdout summary below:"
cat "$UPDATED_MANIFEST"
