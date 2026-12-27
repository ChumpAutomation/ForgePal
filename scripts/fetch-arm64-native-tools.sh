#!/usr/bin/env bash
set -euo pipefail

# Fetches ARM64 Bionic aapt2 and zipalign binaries and prepares them as
# libaapt2.so / libzipalign.so inside app/src/main/jniLibs/arm64-v8a/.
#
# Requirements:
#   - curl, tar, xz (or zstd/ar/dpkg-deb depending on upstream .deb), patchelf
#   - Optional env vars: TERMUX_MIRROR, OUT_DIR

OUT_DIR="${OUT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/app/src/main/jniLibs/arm64-v8a}"
TERMUX_MIRROR="${TERMUX_MIRROR:-https://packages.termux.dev/apt/termux-main}"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

mkdir -p "$OUT_DIR"

for tool in curl patchelf dpkg-deb; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Required tool '$tool' not found on PATH." >&2
    exit 1
  fi
done

echo "[1/4] Downloading Termux ARM64 package index from $TERMUX_MIRROR ..."
curl -fsSL "$TERMUX_MIRROR/dists/stable/main/binary-aarch64/Packages" -o "$WORK_DIR/Packages"

resolve_deb_path() {
  local pkg="$1"
  awk -v p="$pkg" '
    $0 == "Package: " p { in_pkg=1; next }
    /^Package: / { in_pkg=0 }
    in_pkg && /^Filename: / { print $2; exit }
  ' "$WORK_DIR/Packages"
}

fetch_and_extract() {
  local pkg="$1"
  local rel
  rel="$(resolve_deb_path "$pkg")"
  if [[ -z "$rel" ]]; then
    echo "ERROR: Could not locate package '$pkg' in Termux index." >&2
    exit 1
  fi
  echo "  -> Fetching $pkg ($rel)"
  curl -fsSL "$TERMUX_MIRROR/$rel" -o "$WORK_DIR/${pkg}.deb"
  dpkg-deb -x "$WORK_DIR/${pkg}.deb" "$WORK_DIR/root"
}

echo "[2/4] Downloading aapt2, zipalign (aapt), and companion Bionic libs ..."
mkdir -p "$WORK_DIR/root"
fetch_and_extract "aapt2"
fetch_and_extract "aapt"
fetch_and_extract "libc++"

PREFIX_ROOT="$WORK_DIR/root/data/data/com.termux/files/usr"

echo "[3/4] Copying binaries as lib*.so and patching RPATH/NEEDED with patchelf ..."
cp "$PREFIX_ROOT/bin/aapt2" "$OUT_DIR/libaapt2.so"
cp "$PREFIX_ROOT/bin/zipalign" "$OUT_DIR/libzipalign.so"
chmod 0755 "$OUT_DIR/libaapt2.so" "$OUT_DIR/libzipalign.so"

# Copy libc++_shared.so if present
if [[ -f "$PREFIX_ROOT/lib/libc++_shared.so" ]]; then
  cp "$PREFIX_ROOT/lib/libc++_shared.so" "$OUT_DIR/libc++_shared.so"
  chmod 0644 "$OUT_DIR/libc++_shared.so"
fi

# Strip hardcoded Termux RUNPATH so Android linker resolves strictly via LD_LIBRARY_PATH / nativeLibraryDir
patchelf --set-rpath '$ORIGIN' "$OUT_DIR/libaapt2.so" || true
patchelf --set-rpath '$ORIGIN' "$OUT_DIR/libzipalign.so" || true

echo "[4/4] Done. Verify dynamic dependencies and place any remaining .so libs in $OUT_DIR:"
ls -lh "$OUT_DIR"
readelf -d "$OUT_DIR/libaapt2.so" 2>/dev/null | grep NEEDED || true
readelf -d "$OUT_DIR/libzipalign.so" 2>/dev/null | grep NEEDED || true
