# DSH Rust Native Hook Core

Status: ABI bootstrap spike; not yet a working target-function hook implementation.

## Ownership and boundaries

- Repository: `qingjian0/dsh-gpt`.
- This is a separate research branch based on current `main`; it does not modify PR #66.
- Rust owns the native entry point and will own native hook algorithms, ELF/ARM64 work, rule execution and native diagnostics.
- The existing modern libxposed Java entry remains the minimal module/process loader. It loads `libdsh_native.so`; this does not move Java/ART method interception into Rust.
- AIHook remains a separate repository and is not imported or merged here.

## LSPosed native ABI

The Rust crate mirrors LSPosed's documented C ABI:

- `NativeAPIEntries { version, hook_func, unhook_func }`
- exported `native_init(const NativeAPIEntries*)`
- optional `NativeOnModuleLoaded(const char*, void*)` callback
- APK registration through `META-INF/xposed/native_init.list`

The first slice validates non-null function pointers and stores the API table. It only counts library-load callbacks; it deliberately installs no target hook.

## Build

Host ABI/unit tests:

```sh
cargo test --manifest-path native/dsh-native/Cargo.toml
```

Android ARM64 shared library (Android NDK installed; API 27 matches app minSdk):

```sh
rustup target add aarch64-linux-android
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android27-clang"
cargo build --manifest-path native/dsh-native/Cargo.toml --target aarch64-linux-android --release
mkdir -p app/src/main/jniLibs/arm64-v8a
cp native/dsh-native/target/aarch64-linux-android/release/libdsh_native.so \
  app/src/main/jniLibs/arm64-v8a/
gradle assembleRelease
```

## Acceptance gates

1. Rust unit tests pass.
2. Android ARM64 build emits ELF64 AArch64 `libdsh_native.so`.
3. Release APK contains the library and `META-INF/xposed/native_init.list`.
4. LSPosed loads the library and calls `native_init` in the ChatGPT process.
5. Callback receives library-load events without crashing.
6. Only after those pass: implement and test one isolated reversible native hook, then add registry/unhook lifecycle and ARM64-specific tests.

No Java HookRuntime replacement, ART internals, inline patching or executable-memory writes are included in this bootstrap commit.


## First migrated core component: EventBuffer

`native/dsh-native/src/event_buffer.rs` ports the current Kotlin `EventBuffer` semantics: capacity 10..1000, monotonic sequence allocation, oldest-first eviction, snapshot copies, `com.openai.*` class-load filtering, and signature/error metadata truncation. The Rust unit tests cover capacity boundaries, eviction order, class-load filtering, truncation and concurrent writers. Kotlin remains the active runtime implementation until the Rust bridge is proven equivalent in CI and on-device.
