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
./gradlew assembleStandardDebug
```

On Windows use `.\gradlew.bat`.

## Flavors

The project builds a single **branding** flavor, which sets the application id.

| Flavor | Application id | Why |
| --- | --- | --- |
| `standard` | `com.winnative.cmod` | Standard package name for side-loading alongside other forks |

The app targets `targetSdk 28` (minSdk 26), both defined in `defaultConfig`.

Gradle tasks follow the usual `assemble<Branding><BuildType>` pattern, and output lands in
`app/build/outputs/apk/<branding>/<buildType>/`. The CI release pipeline builds the `standard`
variant, e.g. `assembleStandardDebug` produces
`app/build/outputs/apk/standard/debug/standard.apk`.