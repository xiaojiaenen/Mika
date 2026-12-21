# AGENTS.md

给在本仓库工作的 AI Agent（Claude Code、Codex 等）的约定。用户使用简体中文，请用中文回复。

## 这是什么

Mika 是一个运行在 Android 手机上的 AI 助理：在后台独立屏幕上操作 App、浏览网页、跑代码、读写手机数据，无需 root。技术栈是 Kotlin + Gradle（`:core` 纯 Kotlin 主循环/工具/提示词/知识，`:app` Android 宿主），另含 `:companions/mika` 电脑端 CLI/Skill。

**本仓库是 fork，不是官方仓库。**
- `origin` = `https://github.com/xiaojiaenen/Mika.git`（用户自己的 fork，代码推这里）
- `upstream` = `https://github.com/wangzan101/Mika.git`（官方上游，只读）
- 许可证 Apache-2.0：保留 `LICENSE` / `NOTICE` 和原版权声明，改动文件标注变更，不得以原作者名义背书。

## 分支约定（重要）

- `main`：保持干净，**只用于跟踪上游**，永远不在这里写自己的代码。
- `dev`：**二开代码写在这个分支**，跟踪 `origin/dev`。
- 需要新功能时从 `dev` 再开子分支，做完合回 `dev`。

**官方更新后同步：**

```sh
cd ~/code/mika
git fetch upstream
git switch main
git merge upstream/main          # 只更新 main
git push origin main
git switch dev
git rebase main                  # 把更新带进二开分支
```

遇到冲突：手动改掉带 `<<<<<<<` 的文件，然后 `git add .` + `git rebase --continue`。
不要改写已经 push 给别人的提交历史；不要向 `upstream` 直接 push。

## 开发前先读

- `docs/dev/README.md`：开发文档目录与阅读顺序
- `docs/dev/architecture.md`：结构（按代码现状写，带类名和路径）
- `docs/dev/roadmap.md`：已完成 / 接下来 / 已知问题
- `.github/CONTRIBUTING.zh-CN.md`：贡献与构建约定

## 构建与测试

需要 JDK 17、Android SDK（`local.properties` 的 `sdk.dir` 或环境变量 `ANDROID_HOME`）；CLI 测试另需 Python 3.10+。

```sh
./gradlew :app:assembleDebug      # 调试包（未预编译，界面慢，仅调试用）
./gradlew :app:assemblePerf       # 流畅度评估包（预编译、不可调试、调试签名）
tools/check.sh                    # CI 全部检查；可只跑 core|cli|app|relay
./gradlew updateReadme            # 重新生成 README 中 generated 段落
```

- 判断流畅度用 `assemblePerf`，不要用 debug 包。
- README 中 `generated` 标记之间的段落由 `./gradlew updateReadme` 生成，**不要手改**，单测会检查是否过期。README.md 是英文原文，译文在 `docs/readme/`。
- 仓库用 `.gitattributes` 固定 LF。金样、提示词、README 按字节比较，换行变了会导致测试失败。
- 仓库级 git 配置已设 `pull.rebase=false`、`fetch.prune=true`，不要随意改掉。

## 二开与安全注意

- 不提交、不打印、不回贴任何令牌、账号密码、手机任务记录；连接令牌只从文件读取。
- 新增 App / 网站用法写 `core/src/main/resources/knowledge/` 下的 `APP.md` / `SITE.md`，格式见 `docs/dev/knowledge-format.md`；通用做法（技能）放 `core/src/main/resources/skills/`。
- 改动请带单元测试；机械性仓库规则由 `RepoRulesTest` 检查，失败信息会说明怎么改。
- 自编译版本的签名与官方不同，**不能直接覆盖官方版**，要先卸载。
- 想回馈上游：从 `dev`（或子分支）向 `wangzan101/Mika:main` 发 PR，并勾选「Allow edits by maintainers」（否则 PR policy 检查失败）。

## 回答风格

- 用中文，简洁、直接。
- 改代码前先看现有实现和相关文档，不臆测接口。
- 做完要实际跑一次验证命令，不要只说「已修复」。
