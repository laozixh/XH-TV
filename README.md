# XH-TV

XH-TV 是一款独立的 Android TV 桌面（Launcher）：以 **AC-Plus-TV**（Aerial 系电视桌面）为基底，移植了 **PlanYourTV** 的完整儿童模式与家长管控能力，并保留原有的桌面、壁纸、屏保、更新与守护功能。

本应用默认**完全本地运行**：不绑定任何云端后端，不连接任何上游官方服务。远程管理与云端壁纸库能力仍然保留，只在构建时通过参数显式配置后才会启用。

## 功能

- **桌面与系统**：应用网格、文件夹、壁纸/航拍影片、屏保、输入源、快捷设置、更新检查、守护/恢复（HomeGuardService）、家长端本地 Web 页面。
- **儿童模式**（移植自 PlanYourTV）：
  - 儿童模式设置（密码/PIN、允许的应用、允许的来源播放器、屏蔽其他应用、暂停/恢复）
  - 时间规则与每日使用时长限制、到点锁定、锁屏界面（KidsLockScreen / KidsSetupSheet）
  - 儿童模式下的家长门禁、退出与暂停流程
  - 家长中心（PolicyParentCenter）、政策规则、学习/答题（quiz）与儿童墙（kidswall）
- **更新**：从 GitHub Releases 检查更新（`version.txt`、`notes.json`、按 flavor 发布的 APK），支持静默安装能力检测与下载安装。
- **品牌**：应用名、图标、横幅、Web 页面与文案均为 XH-TV；不包含上游品牌与官方宣传素材。

## 环境要求

- JDK 17（`JAVA_HOME`）
- Android SDK：platform `android-36`、build-tools `35.0.0` / `36.0.0`、platform-tools
- 通过 `ANDROID_HOME` 或 `local.properties` 中的 `sdk.dir` 指定 SDK 路径
- Gradle Wrapper 8.14.3（仓库自带）

## 构建

```bash
# Debug APK（standard flavor）
./gradlew assembleDebug
# 产物：app/build/outputs/apk/standard/debug/app-standard-debug.apk

# Release APK（需要 local/signing.properties 中的发布签名；缺失时回退到本机 debug 签名）
./gradlew assembleRelease
```

其他 flavor：

```bash
./gradlew assembleGuardDebug     # guard flavor：不声明 HOME intent-filter，通过无障碍服务接管桌面
./gradlew assembleStandardRelease
```

版本号由构建时间自动生成：`versionName = yy.MMddHHmm`，`versionCode = 自 2026-01-01 起的分钟数`（Asia/Shanghai）。

### 可选构建参数（云服务 / 远程管理 / 云端壁纸库）

默认不传入任何参数时：`CLOUD_ENABLED=false`，远程管理入口隐藏，不安装 HTTP/MQTT 适配器；儿童模式与学习功能完全本地可用。

如需启用云端能力，可在构建时传入（与 PlanYourTV 相同的属性名）：

```bash
./gradlew assembleDebug \
  -PtvApiBase=https://your.host \
  -PtvMediaCatalogUrl=https://your.host/api/media/catalog \
  -PtvMediaCatalogPortraitUrl=https://your.host/api/media/catalog/portrait \
  -PtvAudioCatalogUrl=https://your.host/api/audio/catalog \
  -PtvQbPort=8091 \
  -PtvMqttUrl=tcp://your.host:1883 \
  -PtvMqttTopicPrefix=your-prefix \
  -PtvMqttClientPrefix=tv-app- \
  -PtvOfficialBuild=false \
  -PtvAppRecordNumber=
```

- `tvApiBase` 非空时 `CLOUD_ENABLED=true`，安装远程管理/云端政策适配器。
- 云端壁纸库（媒体/音频目录）在配置了 `tvMediaCatalogUrl` 等目录地址后即可使用，即使不启用远程管理后端。
- 默认已配置官方媒体目录（`https://media.planyourtv.me/media/policy-videos/manifest.json` 与 `.../policy-audio/manifest.json`），可用 `-PtvMediaCatalogUrl=` 等参数覆盖或置空关闭。

### 更新源

`app/src/main/java/com/acplus/tv/update/Updates.kt` 中的 `UPDATE_REPO` 当前为 `laozixh/XH-TV`。在 Releases 中上传：

- `version.txt`（最新版本名）
- `notes.json`（更新说明）
- 按 flavor 命名的 APK（`standard` / `guard`）

## 仓库结构

```
app/                 TV 应用（package com.acplus.tv；桌面、儿童模式接入、守护、更新等）
policy/              政策/规则库（移植自 PlanYourTV）
policy-runtime/      政策运行时（家长端、设备端共用）
policy-quiz/         学习/答题引擎
policy-web/          家长端 Web 页面与儿童墙前端资源
scripts/             上游同步脚本
docs/                项目文档（上游同步说明）
gradle/              Gradle Wrapper
```

## 与上游同步

本仓库保留了三个上游 remote，便于持续跟进上游修复与新功能：

| remote | 上游仓库 | 用途 |
| --- | --- | --- |
| `upstream-acplus` | `alienwaregf/AC-Plus-TV` | 当前基底（桌面、守护、更新等） |
| `upstream-aerial` | `pengchujin/aerial-tv` | 更上游的 Aerial 桌面基线 |
| `upstream-planyourtv` | `heimi51168/planyourtv` | 儿童模式、政策、学习（quiz）、家长端模块 |

运行同步脚本查看各上游的新提交与变更文件：

```powershell
# Windows PowerShell
./scripts/sync-upstreams.ps1
```

```bash
# Git Bash / Linux / macOS
./scripts/sync-upstreams.sh
```

脚本只做 `git fetch` 并列出 `HEAD..<upstream>/main` 的提交与 `--stat`，不会自动修改工作区。具体合并/移植流程见 [docs/UPSTREAM-SYNC.md](docs/UPSTREAM-SYNC.md)。

## 许可证与致谢

- 本仓库代码按根目录 [LICENSE](LICENSE) 中的 MIT 许可证提供。
- 字体许可见 [FONT-LICENSE-OFL.txt](FONT-LICENSE-OFL.txt)。
- 致谢上游开源项目：[Aerial](https://github.com/pengchujin/aerial-tv)（pengchujin）、[AC-Plus-TV](https://github.com/alienwaregf/AC-Plus-TV)（alienwaregf）、[PlanYourTV](https://github.com/heimi51168/planyourtv)（heimi51168）及其贡献者。
- XH-TV 是独立项目，不是任何上游项目的官方版本，也不代表其官方立场。
