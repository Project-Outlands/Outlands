# Outlands

1.12.2 的模组加载器。构建已从旧的 ForgeGradle 方案搬进本仓库自足实现：MCP 流程（反编译、访问转换、cleanup、
重命名）、补丁集、loader 源码、二进制补丁、安装器与启动器整合包，全部由本仓库产出。

英文版见 `README.md`。

## 环境要求

* JDK 25（`java -version`）
* 没有别的了：Gradle 由 wrapper 自行下载，反编译/打补丁的工具链从 maven 取

## 构建

```
./gradlew setup      # 反编译 + 打补丁（首次需要，之后改了补丁也需要）
./gradlew build      # 编译 loader、重混淆、生成二进制补丁、打包
```

产物在 `projects/outlands/build/libs/`：

| 文件 | 说明 |
|---|---|
| `outlands-<版本>.jar` | loader（universal）jar |
| `outlands-<版本>-installer.jar` | Forge 的安装器程序（GUI + `--installClient`/`--installServer`），内含我们的 `install_profile.json`、`version.json` 与 universal jar |
| `outlands-<版本>-sources.jar` | loader 源码（userdev 消费者注入的就是它） |
| `outlands-<版本>-userdev.jar` | 供模组开发环境使用的 userdev 产物 |
| `outlands-<版本>-srg.jar` | 重混淆后的 class（userdev 工具链使用） |
| `outlands-<版本>.zip` / `outlands-<版本>-local.zip` | MultiMC/Prism 实例包 |

`-Prelease` 会让启动器整合包指向已发布的 maven 地址，而不是本地 jar。

### 提交信息

提交的 subject 会在提交创建之前按 `cliff.toml` 校验：`type(scope): description`，type 取 changelog 分组或跳过的那些。
规则在 `.githooks/` 里，`./gradlew installGitHooks` 把 `core.hooksPath` 指过去——IntelliJ 每次 Gradle 同步都会跑它，
所以打开项目就够了。CI 会对钩子看不到的两条路径跑同一套规则：`--no-verify` 的提交，以及 GitHub squash 时当作提交
信息的 PR 标题。

### 版本号

Outlands 使用 SemVer：`X.Y.Z`，首个 SemVer 版本为 `0.13.0`。

* Git tag 带 `v` 前缀，例如 `v0.13.0`。
* Maven 坐标和 R2 元数据使用不带 `v` 的版本，例如 `0.13.0`。
* `main` 只发布新的 major/minor 稳定版。
* 稳定 `X.Y.0` 发布后创建 `release/X.Y` 维护分支。
* 维护分支只发布 patch。
* 预发布使用 `alpha.N`、`beta.N`、`rc.N`，绝不创建维护分支。

本地构建使用最近可达的 `vX.Y.Z` tag 并追加 `-local`，例如 `0.13.0-local`。首个 SemVer tag 存在前回退到
`0.13.0-local`。CI 通过 `-PreleaseVersion=<version>` 传入准确发布版本；发布 `-local` 版本会被拒绝。

在 `0.x` 阶段，minor 可以包含不兼容变更。patch 只用于崩溃、无法游玩和安全修复。

## 开发运行

```
./gradlew runOutlandsClient
./gradlew runOutlandsServer
```

工作目录都是 `projects/outlands/run/`。classpath 就是项目的 runtime classpath（mcp config 的库 + 为客户端 jar 内资源的
`extra` jar），FML 通过 `net.minecraftforge.boot.MainClient` 直接启动，中间没有 launcher，所以没人会去下载原版资源。
`runOutlandsClient` 会先下好：资源索引和它的 1305 个 objects（音效、除 `en_us` 外的 105 种语言、realms 图标）放进
`$GRADLE_USER_HOME/caches/outlands/assets`。它是缓存：只下一次，之后复用，`clean` 不会删，且只有客户端运行依赖它。

| 属性 | 含义 |
|---|---|
| `-PassetDirectory=<dir>` | 直接使用已有的资源目录（比如某个启动器的），不下载 |
| `-PassetsRepo=<url>` | 对象主机，默认 `https://resources.download.minecraft.net/` |
| `-PassetsConnections=<n>` | 并行下载数，默认 8 |

### GL 像素检查

`setup` 后运行 `./gradlew :outlands:glPixelChecks --args=4.6`，在真实的 OpenGL 兼容上下文读回窗口与命名目标的像素。
这项检查单独运行；普通 `test` 和 `build` 不需要 GL 驱动。无显示器的 Linux/Mesa 环境可设置
`SDL_VIDEO_DRIVER=offscreen EGL_PLATFORM=surfaceless LIBGL_ALWAYS_SOFTWARE=1`。用 Mesa 测最低版本时，再设
`MESA_GL_VERSION_OVERRIDE=2.1 MESA_GLSL_VERSION_OVERRIDE=120` 并传 `--args=2.1`。要验证无 sampler objects 的 2.1 路径，
在这次调用加上 `JAVA_TOOL_OPTIONS=-Dorg.lwjgl.opengl.extensionFilter=GL_ARB_sampler_objects`。改为屏蔽
`GL_ARB_depth_buffer_float` 可验证 3D 物品图标的独立深度和模板附件路径：必须提供 32 位深度或明确拒绝该组合。
无法创建上下文或版本不符视为失败，不跳过。

## 仓库结构

| 路径 | 内容 |
|---|---|
| `projects/mcpbase` | MCP 层：反编译、访问转换、mcpcleanup、补丁应用。产出 `projects/mcpbase/minecraft` 与 `.../patched` 两棵源码树 |
| `projects/outlands` | loader 源码（与打好补丁的 Minecraft 一起编译）、重混淆、二进制补丁、打包、userdev、安装器、启动器整合包 |
| `patches/minecraft` | 修改后的 Minecraft 源码，以可 git apply 的补丁形式维护 |
| `templates` | `LoaderVersion.java`，构建时填入当前版本 |
| `buildSrc` | 构建插件与任务（`top.outlands.gradle.*`） |
| `legacy/fg6` | 旧的 ForgeGradle 6 构建脚本，仅作参考 |

给模组开发者的坐标：`top.outlands:outlands:<版本>`（另有 `userdev`、`installer`、`sources`、`srg`、
`dev-sources`、`devenv`、`mmc` 分类器），来自 `https://maven.outlands.top/releases`。
其中 `mmc` 分类器就是启动器整合包（`outlands-<版本>-mmc.zip`），与 release 里附带的 zip 是同一个文件。

## 维护补丁

Minecraft 源码通过 `patches/minecraft/**.java.patch` 修改。它们是标准的 unified diff，带 `before/` + `after/`
前缀和完整 hunk 头，`git apply -p2`、`patch -p2` 和 IDE 都能直接读。

* `./gradlew :outlands:checkPatches` 校验所有补丁仍然可用
* `:mcpbase:makePatches` 从 `projects/mcpbase/patched` 重新生成补丁集

未打补丁的基线与打完补丁的树并排放，都是 MCP 名、都是生成物（gitignore）、都由 `:mcpbase:clean` 删除：

| 路径 | 内容 |
|---|---|
| `projects/mcpbase/minecraft` | 基线，未打补丁（`:mcpbase:extractBase`） |
| `projects/mcpbase/patched` | 已应用 `patches/minecraft`（`:mcpbase:applyPatches`） |

所以补丁可以直接当 diff 读：`diff -ru projects/mcpbase/minecraft projects/mcpbase/patched`，或者在 IDE 里两目录对比。
`:outlands` 编译的就是 `patched` 那棵。

基线树在 `:mcpbase` 里注册成了一个 source set，供 IDE 索引（`compileMinecraftJava` 被禁用——不参与编译，patched 树
已经由 `:outlands` 编译）；也正是这个 source set 让基线的 import 有 classpath 可以解析。

## 发布（维护者）

> 本地构建会优先用 `mavenLocal()`，CI 不会。凡是从 `top.outlands` fork 取的东西（ForgeDev 插件、mavenizer……）
> 都必须发布到 `maven.outlands.top`，否则会出现“本地能构建、发布构建失败”。想本地复现 CI，可以用 `--init-script`
> 把 `mavenLocal` 从所有仓库里去掉。

发布只能通过 **Release** workflow 的 **Workflow Dispatch** 页面触发，需要仓库 `Write` 及以上权限。
本地没有 `release` 任务，手动 push tag 也不会发布。

### 输入

| 输入 | 含义 |
|---|---|
| `target_branch` | `main` 或已有的 `release/X.Y` 分支 |
| `release_type` | `major`、`minor`、`patch` 或 `prerelease` |
| `prerelease_stage` | `release_type=prerelease` 时选择 `alpha`、`beta` 或 `rc` |
| `prerelease_base` | `release_type=prerelease` 时选择 `major` 或 `minor` |
| `dry_run` | 只校验并打印计划，不构建、不发布；默认 `true` |
| `resume_version` | 继续未完成的发布，例如 `0.13.1` |

workflow 始终从 `main` 运行，把 `target_branch` 解析为精确 commit，校验版本和序号，构建该 commit，发布 Maven，
创建 annotated tag，上传 R2 元数据并创建 GitHub Release。tag 永远不会被自动移动或删除。

### 分支策略

* `main`：稳定 major/minor，以及 upcoming major/minor 的预发布。
* `release/X.Y`：只发布该 `X.Y` 线的 patch。
* 稳定 `X.Y.0` 发布后在 tag commit 上创建 `release/X.Y`。
* 预发布和 patch 不创建分支。
* 官方只主动维护最新稳定线；旧线保持开放，接受社区 PR。

发布新的主线稳定版前，如果维护分支还有修复未进入 `main`，CI 会拒绝发布。维护版本发布后也会自动创建
forward-port PR；所有 forward-port PR 都必须人工 review。

### 更新日志与更新元数据

Release notes 完全由 [git-cliff](https://git-cliff.org) 根据 conventional commit 生成。同一份 Markdown 用于
GitHub Release 正文和 R2 的版本化对象：

```text
https://updates.arcseekers.com/changelog/<version>.md
```

现有 `CHANGELOG.md` 冻结为历史快照，CI 不再更新。update checker 和渠道元数据由 CI 生成并上传 R2，不存放在
本仓库中。

### CI secrets 与 variables

* `OUTLANDS_MAVEN_TOKEN` —— Maven 发布令牌；用户名 `fg` 不是秘密。
* `MDK_DISPATCH_TOKEN` —— 只访问 `Project-Outlands/MDK-Unimined` 的 fine-grained PAT，发布最后一步使用。
* `AWS_ACCESS_KEY_ID` —— R2 S3 Access Key。
* `AWS_SECRET_ACCESS_KEY` —— R2 S3 Secret Key。
* `AWS_ENDPOINT_URL` —— R2 S3 endpoint URL。

R2 bucket 名称为 `outlands-manifest`。

### 发布失败后继续

如果发布在 Maven 发布或 tag 创建之后失败，使用相同的 workflow，并把 `resume_version` 设置为不带 `v` 的
SemVer 版本。workflow 是幂等的：已有产物和 tag 只校验、不移动，已完成步骤会跳过。不要通过删除 tag 来重试发布。
