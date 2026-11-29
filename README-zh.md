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

CalVer：`YYYY.MM.DD`，用 UTC，**不带任何其它信息**——没有 commit 距离、没有 dirty 标记、没有 CI 运行号。
因此同一天构建多次会得到相同的文件名，互相覆盖。

只有**发布**才带序号：当天第一次是 `2026.10.23`，之后是 `2026.10.23-2`、`2026.10.23-3`……后缀只在发布时决定，
本地构建永远没有。想复现某个已发布版本，用 `-PcalverDate=2026.10.23 -PcalverSuffix=-2`。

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

> **顺序很重要**：直接改 `patched/` 后必须先跑 `:mcpbase:makePatches` 回写补丁，再编译/测试。
> `applyPatches` 会从补丁重新铺一遍 `patched/`，没回写的改动会被静默冲掉。

## 测试

| 任务 | 内容 | 需要图形环境 |
|---|---|---|
| `./gradlew test` | 696 个单元/组件测试：注册表、状态 id、存档格式、网络包、biome、渲染辅助 | 否¹ |
| `./gradlew integrationTest` | 启动**真实服务端**（无窗口）：生成区块 → 存档到 `region/*.mca` → 重开并回读，断言方块/biome/区块格式/`level.dat` 版本标记 | 否 |

¹ `WideBlockEventTest` 会开一个 1×1 窗口；没有视频设备时它 `Assume` 跳过（CI 走这条路）。

两者都用 JUnit XML 上报，`integrationTest` 在 CI 里是独立 job（`.github/workflows/BuildTest.yml`），
失败不影响 `build` 的其它产物，日志里直接指向哪一环断了。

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

发布由 CI（`Release.yml`）构建并上传，**任何情况下都不从本地上传**。`./gradlew release` 只是“按下按钮”：它不会改动
仓库，也不会发布本地构建。

### 一次性准备

在**你自己的** GitHub 账号上创建一个 fine-grained personal access token：

* Repository access：只勾 `Project-Outlands/Outlands`
* Permissions：`Actions: Read and write`（别的不需要）

把它放在仓库之外：

```
echo 'releaseToken=github_pat_...' >> ~/.gradle/gradle.properties
# Windows: %USERPROFILE%\.gradle\gradle.properties
```

也可以临时用 `-PreleaseToken=...` 或环境变量 `OUTLANDS_RELEASE_TOKEN`（环境变量更容易进 shell 历史，推荐用 properties）。

### 命令

```
./gradlew release                                 # 校验 → 算版本 → 派发 CI → 等结果
./gradlew release -PdryRun                        # 只校验并打印将要发布的版本
./gradlew release -PnoWait                        # 派发后立刻返回（打印 run 地址）
./gradlew release -PreleaseVersion=2026.10.23-2   # 补完一次中途失败的发布
./gradlew releaseVersion                          # 只打印当前发布将使用的版本
```

派发前，`release` 必须满足：当前在 `main`、工作区干净、`HEAD` 与 `origin/main` 完全一致。落后和未推送会被分开
报告，且**不会**替你执行 `git pull`。

CI 会再校验同样的条件（提交必须仍是 `HEAD`，版本必须仍是“下一个可用”），然后构建、上传 maven，**最后才打 tag**
并创建 GitHub release。这个顺序保证失败的发布不会消耗版本号。

### 更新日志

release notes 与 `CHANGELOG.md` 的条目来自“上一个发布 tag 到 `HEAD`”之间的提交，由 [git-cliff](https://git-cliff.org)
按 [`cliff.toml`](cliff.toml) 生成，因此可以在任意 checkout 里复现：

```
git cliff 2026.10.23..HEAD --tag <版本>            # 该版本的 release notes
```

区间永远是显式传入的。同一天的 `-2` 发布在 SemVer 里是 *pre-release*（`2026.10.23-2` 排在 `2026.10.23` 之后），
任何“按 SemVer 取最近两个 tag”的做法都会把它排到当天无后缀 tag 的后面，那个发布就没有日志可写——之前用的
action 正是这么丢的。分节按 conventional commit 前缀：`feat` → Features、`fix` → Bug Fixes、`perf` → Performance、
`refactor` → Refactor、`test` → Testing、`chore` → Miscellaneous Tasks，其余（包括没有前缀的提交）→ Other；
`docs`/`style`/`build`/`ci` 丢弃，破坏性变更用 `[**breaking**]` 标出。

### CI secrets

两个：

* `OUTLANDS_MAVEN_TOKEN` —— maven 发布令牌。用户名 `fg` 不是秘密，直接写在 workflow 里。
* `MDK_DISPATCH_TOKEN` —— 只够得着 `Project-Outlands/MDK-Unimined` 的 fine-grained PAT（`Contents: read and write`）。
  `Release.yml` 最后一步用它发 `repository_dispatch`（`outlands-release`）：那个仓库据此更新 kit 的 loader pin、
  打 `mdk/<version>` tag，再由它自己的 CI 打包发布 kit。没配或权限不对只会让最后那一步失败，发布会早已验证通过。

### 发布失败怎么办

| 失败位置 | 留下了什么 | 处理 |
|---|---|---|
| 构建/测试 | 什么都没留，无 tag | 修好后 `./gradlew release`（同一个版本号） |
| maven 上传 | 无 tag；部分上传会在其它步骤之前被识别出来 | 修好原因重跑；若已部分上传，先从 maven 删掉该版本 |
| tag / GitHub release / CHANGELOG | 产物已在 maven，tag 可能已存在 | `./gradlew release -PreleaseVersion=<版本>` |

tag 不会自动回退：它记录的是“哪个提交产出了这个版本”，而删 tag 也删不掉 maven 上的东西。想重跑已有 tag 的发布，
不改 tag，直接用 resume。

### 逃生口

手动推 tag 依然可以触发发布，版本从 tag 名读取：

```
git tag 2026.10.23 && git push origin 2026.10.23
```

这条路径绕过了版本计算，请确认那个号确实没人用过。
