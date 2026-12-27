# ARM64 Native Compiler Binaries (`jniLibs/arm64-v8a/`)

Place the Play-Store-compliant ARM64 Bionic native binaries here before building a release APK with the bundled on-device compiler:

- `libaapt2.so` (ARM64 Bionic `aapt2` executable)
- `libzipalign.so` (ARM64 Bionic `zipalign` executable)
- Any required companion Bionic `.so` shared libraries (e.g., `libc++_shared.so`, `libz.so.1`, etc.) with `SONAME`/`DT_NEEDED` patched via `patchelf` so they resolve from `applicationInfo.nativeLibraryDir`.

Run `scripts/fetch-arm64-native-tools.sh` from the repository root to fetch and prepare these binaries.

## Why `jniLibs/arm64-v8a/`?
On Android 10–16+ (SELinux W^X policy), apps targeting API 29+ **cannot** execute binaries from `filesDir` or `cacheDir`. With `extractNativeLibs="true"` in `AndroidManifest.xml` and `packaging.jniLibs.useLegacyPackaging = true`, Android extracts `lib*.so` files from `jniLibs/arm64-v8a/` into `applicationInfo.nativeLibraryDir` with execute permissions granted by the OS installer—zero `chmod` calls required.
