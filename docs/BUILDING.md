# Building WinNative

## Requirements

| Tool | Version |
| --- | --- |
| Android Studio | Current stable |
| JDK | 17 (not 21 — required by the Android Gradle Plugin) |
| [Git LFS](https://git-lfs.com) | Any |
| Android SDK | compileSdk 36 |
| NDK | `27.3.13750724` — only needed for the native shims and any core built from source |
| CMake | 3.22.1 — same |

## Clone

Submodules and LFS objects are both required. A plain `git clone` produces a tree that will not
build.

```bash
git clone --recursive https://github.com/WinNative-Emu/WinNative.git
cd WinNative
git lfs pull                          # fetches imagefs
git submodule update --init --recursive
git submodule update --init --remote # 拉取子模块远端最新代码
```

## 安装 Android 交叉编译目标
从 https://rustup.rs/ 下载并安装 Rust（会包含 cargo）
确保 cargo 在 PATH 中（安装 rustup 后会自动配置）

```bash
rustup target add aarch64-linux-android
```

## Build

**Android Studio:** open the `WinNative` directory, let Gradle sync, then **Build > Build APK(s)**.

**Command line:**

```bash
./gradlew assembleStandardLegacyDebug
```

On Windows use `.\gradlew.bat`.

## Flavors

Flavors come in two dimensions, so every variant is a `<branding><androidApi>` pair.

The **branding** dimension chooses the application id. The project builds a single standard
package, which is what lets several forks sit side by side.

| Flavor | Application id | Why |
| --- | --- | --- |
| `standard` | `com.winnative.cmod` | Standard package name for side-loading alongside other forks |

The **androidApi** dimension chooses the Android 16 (W^X) strategy:

| Flavor | targetSdk | minSdk | Purpose |
| --- | --- | --- | --- |
| `legacy` (default) | 28 | 26 | The long-standing build; keeps the old JIT memory path and broad device support |
| `modern` | 36 | 29 | Android 16 targetSdk build that preloads the W^X-safe `libredirect-bionic-wx-minimal.so` shim so Wine survives the strict write-xor-execute kernel |

`modern` compiles the open-source W^X shim from `app/src/main/cpp/libredirect-bionic-wx-minimal.c`
(built by the shared CMake tree) and stages it into the imagefs at launch; `legacy` does not include it.

Gradle tasks follow the usual `assemble<Branding><AndroidApi><BuildType>` pattern, and output
lands in `app/build/outputs/apk/<branding><androidApi>/<buildType>/`. The default (`legacy`)
variant is what the CI release pipeline builds, e.g. `assembleStandardLegacyDebug` produces
`app/build/outputs/apk/standardLegacy/debug/standardLegacy.apk`.