#!/usr/bin/env bash
set -euo pipefail

# Fetches ARM64 Bionic aapt2 and zipalign binaries plus their complete
# transitive shared-library closure from Termux and prepares them as lib*.so
# inside app/src/main/jniLibs/arm64-v8a/ for Android 10-16+ W^X execution.
#
# Requirements:
#   - curl, patchelf, dpkg-deb, readelf, python3, file
#   - Optional env vars: TERMUX_MIRROR, OUT_DIR

OUT_DIR="${OUT_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/app/src/main/jniLibs/arm64-v8a}"
TERMUX_MIRROR="${TERMUX_MIRROR:-https://packages.termux.dev/apt/termux-main}"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

mkdir -p "$OUT_DIR"

for tool in curl patchelf dpkg-deb readelf python3 file; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: Required tool '$tool' not found on PATH." >&2
    exit 1
  fi
done

echo "[1/4] Downloading Termux ARM64 package index from $TERMUX_MIRROR ..."
curl -fsSL "$TERMUX_MIRROR/dists/stable/main/binary-aarch64/Packages" -o "$WORK_DIR/Packages"

echo "[2/4] Resolving recursive package closure and extracting .deb archives ..."
python3 - "$WORK_DIR" "$TERMUX_MIRROR" "$OUT_DIR" <<'PY'
import os
import re
import shutil
import subprocess
import sys

work_dir, mirror, out_dir = sys.argv[1], sys.argv[2], sys.argv[3]
idx_path = os.path.join(work_dir, "Packages")

# Parse Termux Packages index
pkgs = {}
cur = {}
with open(idx_path, "r", encoding="utf-8", errors="replace") as f:
    for line in f:
        line = line.rstrip("\n")
        if not line:
            if "Package" in cur:
                pkgs[cur["Package"]] = cur
            cur = {}
        elif ": " in line:
            k, v = line.split(": ", 1)
            cur[k] = v
if "Package" in cur:
    pkgs[cur["Package"]] = cur

# Compute recursive Depends starting from aapt2, aapt, libc++
wanted_pkgs = []
seen_pkgs = set()
queue = ["aapt2", "aapt", "libc++"]
while queue:
    p = queue.pop(0)
    if p in seen_pkgs:
        continue
    if p not in pkgs:
        raise RuntimeError(f"Package '{p}' not found in Termux index.")
    seen_pkgs.add(p)
    wanted_pkgs.append(p)
    for dep in pkgs[p].get("Depends", "").split(","):
        dep = dep.strip().split(" ")[0].split("|")[0].strip()
        if dep and dep not in seen_pkgs:
            queue.append(dep)

print("  Packages:", ", ".join(sorted(wanted_pkgs)))
root_dir = os.path.join(work_dir, "root")
os.makedirs(root_dir, exist_ok=True)
for p in sorted(wanted_pkgs):
    rel = pkgs[p]["Filename"]
    deb_path = os.path.join(work_dir, f"{p}.deb")
    print(f"  -> Fetching {p} ({rel})")
    subprocess.check_call(["curl", "-fsSL", "--retry", "3", f"{mirror}/{rel}", "-o", deb_path])
    subprocess.check_call(["dpkg-deb", "-x", deb_path, root_dir])

# Core Android Bionic system libraries provided by the OS (do NOT ignore libz.so.1)
BIONIC_IGNORE_TRACE = {
    "libc.so",
    "libm.so",
    "libdl.so",
    "liblog.so",
    "libandroid.so",
}
BIONIC_ALLOWED_VERIFY = BIONIC_IGNORE_TRACE | {"libz.so"}

usr_bin = os.path.join(root_dir, "data/data/com.termux/files/usr/bin")
usr_lib = os.path.join(root_dir, "data/data/com.termux/files/usr/lib")

def get_needed(path: str) -> list[str]:
    out = subprocess.check_output(["readelf", "-d", path], text=True)
    return re.findall(r"\(NEEDED\)\s+Shared library:\s+\[([^\]]+)\]", out)

def get_rpaths(path: str) -> list[str]:
    out = subprocess.check_output(["readelf", "-d", path], text=True)
    return re.findall(r"\((?:RUNPATH|RPATH)\)\s+Library (?:runpath|rpath):\s+\[([^\]]+)\]", out)

# BFS DT_NEEDED closure starting from bin/aapt2 and bin/zipalign
aapt2_src = os.path.join(usr_bin, "aapt2")
zipalign_src = os.path.join(usr_bin, "zipalign")
if not os.path.isfile(aapt2_src) or not os.path.isfile(zipalign_src):
    raise RuntimeError("Missing aapt2 or zipalign in extracted Termux packages.")

bfs = [aapt2_src, zipalign_src]
visited_real = set()
needed_to_real: dict[str, str] = {}
missing: set[str] = set()

while bfs:
    cur_path = bfs.pop(0)
    real_path = os.path.realpath(cur_path)
    if real_path in visited_real:
        continue
    visited_real.add(real_path)
    for lib in get_needed(real_path):
        if lib in BIONIC_IGNORE_TRACE:
            continue
        cand = os.path.join(usr_lib, lib)
        if os.path.exists(cand):
            real_cand = os.path.realpath(cand)
            needed_to_real[lib] = real_cand
            bfs.append(real_cand)
        else:
            missing.add(lib)

if missing:
    raise RuntimeError(f"Unresolved non-system DT_NEEDED libraries: {sorted(missing)}")

print(f"[3/4] Copying {2 + len(needed_to_real)} ELFs to {out_dir} and patching SONAME/DT_NEEDED/RUNPATH ...")

# Remove stale *.so files while preserving README.md
for entry in os.listdir(out_dir):
    if entry.endswith(".so"):
        os.remove(os.path.join(out_dir, entry))

shutil.copy2(aapt2_src, os.path.join(out_dir, "libaapt2.so"))
shutil.copy2(zipalign_src, os.path.join(out_dir, "libzipalign.so"))
os.chmod(os.path.join(out_dir, "libaapt2.so"), 0o755)
os.chmod(os.path.join(out_dir, "libzipalign.so"), 0o755)

renames: dict[str, str] = {}
for needed_name, real_src in sorted(needed_to_real.items()):
    if needed_name.endswith(".so"):
        dst_name = needed_name
    elif ".so." in needed_name:
        prefix = needed_name.split(".so.", 1)[0]
        dst_name = f"{prefix}_termux.so"
        renames[needed_name] = dst_name
    else:
        raise RuntimeError(f"Unexpected shared library name format: {needed_name}")
    dst_path = os.path.join(out_dir, dst_name)
    shutil.copy2(real_src, dst_path)
    os.chmod(dst_path, 0o644)
    if needed_name in renames:
        print(f"  -> Renamed {needed_name} -> {dst_name} (setting SONAME)")
        subprocess.check_call(["patchelf", "--set-soname", dst_name, dst_path])

all_so = sorted(f for f in os.listdir(out_dir) if f.endswith(".so"))
for fn in all_so:
    path = os.path.join(out_dir, fn)
    current_needed = set(get_needed(path))
    replace_args = []
    for old_name, new_name in sorted(renames.items()):
        if old_name in current_needed:
            replace_args.extend(["--replace-needed", old_name, new_name])
    if replace_args:
        subprocess.check_call(["patchelf", *replace_args, path])
    subprocess.check_call(["patchelf", "--set-rpath", "$ORIGIN", path])

print("[4/4] Verifying packaged ELF closure ...")
errors = []

for entry in sorted(os.listdir(out_dir)):
    if entry == "README.md":
        continue
    if not re.fullmatch(r"lib.*\.so", entry):
        errors.append(f"Unexpected non-lib*.so file in {out_dir}: {entry}")

for exe in ("libaapt2.so", "libzipalign.so"):
    exe_path = os.path.join(out_dir, exe)
    file_out = subprocess.check_output(["file", exe_path], text=True).strip()
    if "ELF 64-bit LSB" not in file_out or "ARM aarch64" not in file_out:
        errors.append(f"{exe} is not ELF 64-bit LSB ARM aarch64: {file_out}")
    interp_out = subprocess.check_output(["readelf", "-l", exe_path], text=True)
    if "/system/bin/linker64" not in interp_out:
        errors.append(f"{exe} missing /system/bin/linker64 interpreter")

so_set = set(all_so)
for fn in all_so:
    path = os.path.join(out_dir, fn)
    for rp in get_rpaths(path):
        if "com.termux" in rp:
            errors.append(f"{fn} retains Termux RUNPATH/RPATH: {rp}")
    for lib in get_needed(path):
        if lib not in BIONIC_ALLOWED_VERIFY and lib not in so_set:
            errors.append(f"{fn} has unresolved DT_NEEDED: {lib}")

if errors:
    for err in errors:
        print(f"ERROR: {err}", file=sys.stderr)
    sys.exit(1)

total_bytes = sum(os.path.getsize(os.path.join(out_dir, fn)) for fn in all_so)
print(f"VERIFIED: {len(all_so)} ELF files staged ({total_bytes / (1024 * 1024):.2f} MB), 0 unresolved deps, 0 Termux RPATHs.")
PY
