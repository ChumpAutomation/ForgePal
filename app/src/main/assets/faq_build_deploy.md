## [toolchain-setup] 1. Toolchain & Pre-Build Setup

### Q: How does ForgePal package native ARM64 compiler binaries without violating SELinux / W^X?
tags: toolchain, jnilibs, arm64, selinux, aapt2, zipalign
On Android 10–16+, executing binaries from `filesDir` or `cacheDir` is blocked by SELinux W^X policy. ForgePal places ARM64 Bionic `libaapt2.so` and `libzipalign.so` (plus companion shared libraries) in `app/src/main/jniLibs/arm64-v8a/` with `android:extractNativeLibs="true"` and legacy jniLibs packaging enabled. Android extracts them to `applicationInfo.nativeLibraryDir` at install time with execute permissions—zero `chmod` calls required.

```bash
scripts/fetch-arm64-native-tools.sh
ls -lh app/src/main/jniLibs/arm64-v8a/
```

### Q: How do I download or import the SDK, Compose, and compiler JARs with SHA-256 verification?
tags: toolchain, sha256, offline, zip, workmanager, d8
Open **The Forge -> On-Device Toolchain** card and tap **Download Toolchain** to run the resumable `WorkManager` downloader (HTTP `Range` 206 resume with automatic mirror fallback on HTTP 429). Every finalized `.jar` and `.dex.jar` is SHA-256 verified (corrupt `.part` files are deleted immediately on mismatch) and marked strictly read-only (`0444`) for Android 14–16+ Dynamic Code Loading compliance.

If you are offline or on a restricted network, generate a pre-verified bundle on a computer and tap **Import Offline `.zip`**:

```bash
scripts/build-ondevice-toolchain-bundle.sh build/forgepal-toolchain-offline-bundle.zip
```

### Q: How much RAM and storage should I verify before running a multi-agent build?
tags: ram, storage, preflight, memory
The Toolchain card displays your device's ABI (`arm64-v8a`), free disk space, and total RAM. Plan for at least **500 MB free disk space** (for `android.jar`, Compose stubs, compiler DEX bundles, and build intermediates) and **4 GB+ RAM** (6 GB+ recommended for Compose projects). Close heavy background apps before compiling large projects on-device.

## [forge-error-loop] 2. Running The Forge & Error Loop

### Q: How do I assign local GGUF, LAN, or BYO cloud endpoints per agent role?
tags: agents, routing, local, lan, byok, hybrid
Inside **ForgeExecutionSheet**, tap the backend pills for **Architect**, **Builder**, **Auditor**, and **Patcher** to assign:
- **Local GGUF**: Runs strictly on-device via `llama.cpp` (serialized concurrency = 1 for RAM safety).
- **LAN OpenAI-Compatible**: Connects to your own loopback/RFC1918 server (no redirects, DNS validated).
- **BYO Cloud**: Requires **Hybrid Mode** enabled with a configured provider API key; automatically blocked in `LOCAL_ONLY` or air-gapped mode.

### Q: How do I toggle Auto-Fix Compile Errors and review unified diffs?
tags: autofix, retry, diff, patcher, diagnostics
Use the **Run Compile Errors Through Loop** switch to control Stage 4 behavior:
- **Enabled (default):** Compiler `stderr` is parsed into structured `CompilerDiagnostic(file, line, severity, message)` objects and sent to the **Patcher Agent**, which proposes unified diffs up to your selected retry cap (`0..5`).
- **Disabled (or paused):** Compilation halts after returning raw logs and selectable diagnostic cards so you can inspect errors manually, check specific diagnostics, and tap **Send Selected Errors to Patcher Agent**.

Review pending patches in the syntax-colored **Unified Diff** card—swipe right or tap **Accept** to apply atomically, or swipe left / tap **Reject** to skip.

### Q: How do I recover from a stalled run or interrupted checkpoint?
tags: resume, checkpoint, room, stalled
ForgePal persists every Architect manifest, Builder file wave, Audit result, Compile outcome, and Patch in Room (`forge_runs`, `forge_stage_checkpoints`, `forge_patches`). If the app is backgrounded or a build pauses, reopen **The Forge** and tap **Resume** on the run to continue from the last completed checkpoint without regenerating finished files.

## [compile-signing] 3. Compiling & Signing (Debug vs. Release)

### Q: How does the isolated `:compiler` 5-stage APK pipeline work?
tags: compiler, process, pipeline, d8, aapt2, oom
All compilation runs inside `android:process=":compiler"` (`android:largeHeap="true"`), keeping memory spikes away from the UI process:
1. `libaapt2.so compile` & `link` (`res/` + `AndroidManifest.xml` -> `base.apk` + `R.java`)
2. Read-only `DexClassLoader` (`kotlinc` + Compose compiler plugin + `ecj` -> `.class`)
3. In-APK `com.android.tools.r8.D8` -> `classes*.dex`
4. `ApkZipPackager` (preserving `STORED` `resources.arsc`) + `libzipalign.so -p -f 4`
5. In-process `ApkSigner` (v1/v2/v3) + `ApkVerifier`

If `:compiler` is OOM-killed mid-build, the UI immediately receives a clean failure message advising memory cleanup or escalation to a BYO Remote Cloud Sandbox.

### Q: How do I switch from the auto-generated debug keystore to a persistent release `.jks`/`.p12` keystore?
tags: signing, debug, release, keystore, jks, pkcs12
By default, **Debug Auto-Sign** uses a locally generated RSA-2048 X.509v3 `debug.p12` keystore (`alias: androiddebugkey`, password `android`). To sign release builds, switch the signing picker in **ForgeExecutionSheet** to **Release Keystore** and import your `.p12` or `.jks` file with its store password, alias, and key password. Passwords are encrypted via Android Keystore (`AES-256-GCM`) and never logged.

### Q: How can I manually verify `zipalign` and APK signature schemes (v2/v3)?
tags: zipalign, apksigner, verify, v2, v3
After exporting or pulling the built APK to a workstation with Android Build-Tools installed, run:

```bash
zipalign -c -v 4 app-release.apk
apksigner verify --verbose --print-certs app-release.apk
```

Confirm `Verification succesful` from `zipalign` and `Verified using v2 scheme (APK Signature Scheme v2): true` (and `v3: true`) from `apksigner`.

## [sideload-install] 4. Local Sideload & Install Testing

### Q: How do I grant unknown-sources install permission via `REQUEST_INSTALL_PACKAGES`?
tags: sideload, install, fileprovider, permission
When you tap **Install APK** after a successful build, ForgePal checks `PackageManager.canRequestPackageInstalls()`. If disabled, Android opens the **Install unknown apps** settings toggle for ForgePal. Enable it once and return to ForgePal; future installs launch Android's package installer directly via a scoped `FileProvider` `content://` URI (`FLAG_GRANT_READ_URI_PERMISSION`).

### Q: How do I fix `INSTALL_PARSE_FAILED` or signature-mismatch (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`) errors?
tags: install, error, parse, mismatch, resources
- **`INSTALL_FAILED_UPDATE_INCOMPATIBLE`:** An app with the same `applicationId` is already installed with a different signing certificate (for example, switching between `debug.p12` and a release `.jks`). Uninstall the previous test build first, then install again.
- **`INSTALL_PARSE_FAILED_NO_CERTIFICATES`:** Confirm Stage 5 (`ApkSigner`) completed and re-verify with `apksigner verify`.
- **Android 11–16+ `resources.arsc` error:** ForgePal's `ApkZipPackager` keeps `resources.arsc` uncompressed (`ZipEntry.STORED`) and runs `zipalign -p -f 4`; confirm your exported APK passes `zipalign -c -v 4`.

## [play-distribution] 5. Google Play / External Distribution

### Q: When should I export the Gradle `.zip` scaffold instead of using the on-device compiler?
tags: export, zip, gradle, ksp, room, hilt, aab, play
The on-device compiler is built for fast standalone Kotlin/Compose APK iteration without Gradle daemon overhead. Export the clean **Gradle `.zip`** whenever your project needs:
- Annotation processors / compiler plugins like **KSP**, **Room**, **Hilt**, or **Dagger**
- Native C/C++ **NDK** builds
- **Android App Bundle (`.aab`)** packaging for Google Play App Signing

```bash
unzip MyProject.zip -d MyProject
cd MyProject
./gradlew :app:bundleRelease
```

### Q: How do I publish an `.aab` to Google Play Internal / Closed Testing and keep Termux working?
tags: play store, internal testing, closed testing, termux, fallback
1. Open **Google Play Console** -> create your app -> opt in to **Play App Signing**.
2. Upload your signed `app-release.aab` (built from the exported `.zip` on desktop Android Studio, CI/GitHub Actions, or your BYO sandbox) to **Internal testing** first to validate install, permissions, and crash reports.
3. Promote to **Closed testing** for tester feedback before production rollout.
4. For external on-device Gradle fallback, ForgePal preserves the **Termux Local** transport and **Gradle `.zip`** export so existing Termux or desktop workflows keep working seamlessly.

## [byo-cloud-sandbox] 6. Optional Self-Hosted Remote Cloud Sandbox (BYO)

### Q: How do I connect my own remote Gradle build server (BYO Sandbox)?
tags: byo, sandbox, cloud, pairing, url, token, gradle
ForgePal ships with **no pre-configured or shared remote build server**—it stays 100% on-device unless you supply your own. Open **Settings -> BYO Remote Cloud Sandbox** (or tap **BYO Sandbox** in The Forge) and enter:
- **Server URL:** HTTPS endpoint (e.g., `https://your-sandbox.example.com`) — HTTP is permitted only on loopback/RFC1918 LAN when you enable **Allow HTTP on LAN / localhost**.
- **API Token:** Bearer token stored encrypted via Android Keystore.
- Or tap **Paste Pairing JSON** with:

```json
{"serverUrl":"https://your-sandbox.example.com","apiToken":"your-generated-token"}
```

Tap **Test** to verify `/health` before saving. Remember that public HTTPS sandbox calls require **Hybrid Mode** to be enabled (blocked in `LOCAL_ONLY` mode).

### Q: What REST & SSE API contract should my self-hosted sandbox server implement?
tags: api, rest, sse, sync, artifact, self-hosted
Any minimal Docker/Cloud Run/home-lab container exposing these bearer-authenticated endpoints works with ForgePal's BYO client:
- `GET /health` -> `{"status":"ok","androidSdkVersion":36,"cacheWarmed":true}`
- `POST /v1/sandbox/bootstrap` -> two-phase idempotent compiler/signer sync (`Idempotency-Key: <bundleVersion>:<bundleSha256>`, `X-ForgePal-Bootstrap-Phase: check|upload`, `X-ForgePal-Compiler-Version`, `X-ForgePal-Signer-Version`, `X-ForgePal-Bundle-Version`, `X-ForgePal-Bundle-Sha256`, `X-ForgePal-Signing-Policy: EPHEMERAL_DEBUG_ONLY`); `check` sends JSON including `allowPersistentReleaseKeys:false` and expects `{"status":"up_to_date"|"upload_required"|"missing"|"stale","compilerVersion":"...","signerVersion":"...","bundleVersion":"...","bundleSha256":"...","signingPolicy":"EPHEMERAL_DEBUG_ONLY"}` (or HTTP `409` to request upload); `upload` sends raw `application/zip` (not multipart) containing `bootstrap_manifest.json` + local verified artifacts (`includedInBundle` flags) and must echo exact `compilerVersion`, `signerVersion`, `bundleVersion`, `bundleSha256`, and `signingPolicy:"EPHEMERAL_DEBUG_ONLY"` (HTTP `422` on mismatch triggers clean rollback). Release signing keys (`.jks`/`.keystore`/`.p12`/`.pem`) and workspace secrets (`local.properties`/`.env`) are never uploaded.
- `POST /api/v1/projects/{workspaceId}/sync` -> accepts `{"files":[{"path":"...","sha256":"...","encoding":"utf-8|base64","content":"..."}]}` (signing key files, symlinks, `.env`, and `local.properties` excluded automatically)
- `POST /api/v1/projects/{workspaceId}/builds` -> accepts `{"buildType":"DEBUG","signingPolicy":"EPHEMERAL_DEBUG_ONLY"}`, returns `{"buildId":"..."}`
- `GET /api/v1/builds/{buildId}/events` -> `text/event-stream` SSE emitting `id:` + `data: {"seq":1,"progressPercent":35,"message":"...","done":false,"success":false}` (ForgePal reconnects with `Last-Event-ID` and deduplicates by `seq`)
- `GET /api/v1/builds/{buildId}/artifact` -> streams the signed APK/AAB supporting HTTP `Range` (`206 Partial Content`) resume. All endpoints must be served directly without `301/302/307/308` redirects.
