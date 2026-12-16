# 与上游同步

XH-TV 由三个上游仓库组合而来，仓库中保留了对应的 remote：

| remote | 上游 | 主要贡献 | 对应本仓库位置 |
| --- | --- | --- | --- |
| `upstream-acplus` | `alienwaregf/AC-Plus-TV` | 当前基底：Aerial 系桌面、守护、恢复、更新、壁纸/屏保等 | `app/`、根构建脚本 |
| `upstream-aerial` | `pengchujin/aerial-tv` | 更上游的 Aerial 桌面与大量 UI/设置实现 | 被 `app/` 继承的代码与资源 |
| `upstream-planyourtv` | `heimi51168/planyourtv` | 儿童模式、政策（policy）体系、学习/答题（quiz）、家长端 Web、儿童墙 | `policy/`、`policy-runtime/`、`policy-quiz/`、`policy-web/`，以及 `app/` 中的 `policy/`、`quiz/`、`owner/`、`phone/`、`guard/` 等 |

## 快速检查

```powershell
./scripts/sync-upstreams.ps1              # 全部上游
./scripts/sync-upstreams.ps1 -Upstream planyourtv
```

```bash
./scripts/sync-upstreams.sh
./scripts/sync-upstreams.sh acplus
```

脚本只执行 `git fetch --prune`，然后显示 `HEAD..<upstream>/main` 的新提交（最多 30 条）以及 `HEAD...<upstream>/main` 的变更文件统计，不会修改工作区。

## 同步流程

1. 确保工作区干净：`git status`。
2. 新建同步分支：`git checkout -b sync/<upstream>-<yyMMdd>`。
3. 查看脚本输出，决定合并方式：
   - 整体合并：`git merge --no-commit upstream-acplus/main`
   - 只取某个修复：`git cherry-pick <sha>`
4. 解决冲突时的原则：
   - 品牌统一为 **XH-TV**（应用名、图标、横幅、Web 页面、文案），不要把上游品牌带回来；
   - 默认保持**本地运行**：`CLOUD_ENABLED` 由 `tvApiBase` 决定，为空时远程管理入口隐藏；
   - 不要删除云端壁纸库相关代码（`tvMediaCatalogUrl`/`tvAudioCatalogUrl` 配置的媒体目录、`KidsWallLibraryHost` 等），它们必须仍可启用；
   - `UPDATE_REPO` 保持指向 XH-TV 仓库；
   - 保留 Aerial 的 MIT 署名与许可证声明。
5. 编译验证：
   ```bash
   ./gradlew :app:compileStandardDebugKotlin
   ./gradlew assembleDebug
   ```
6. 提交并在同步分支上合并回 `main`。

## 上游模块的包名

`policy/`、`policy-runtime/`、`policy-quiz/`、`policy-web/` 四个模块直接来自 PlanYourTV，包名仍为 `com.planyourtv.*`；应用本身包名仍为 `com.acplus.tv`。同步这些模块时保持模块内包名不变，只处理冲突与 API 适配（`app/` 侧调用点在 `com.acplus.tv.policy`、`com.acplus.tv.quiz` 等）。
