# 发版手册

写给「下次的自己」，也写给想照抄这套流程的别的项目。每发一版照着做一遍即可。

> 约定：`%SRC%` = 可发布的源码目录（**唯一真源**），`%WS%` = 本机工作区（构建、缓存、推送暂存都在这），
> `%VER%` = 版本号（如 `0.9.62`），`%CODE%` = 递增的 versionCode。
> 具体路径因人而异，本手册一律用占位符，不含本机绝对路径。

---

## 0. 三个目录，别混用

| 目录 | 作用 | 规矩 |
|---|---|---|
| `%SRC%` | **唯一真源**，所有手改都在这 | 不在这里构建，避免产物污染 |
| `%WS%\mxlike-build\mxlike` | 构建副本 | 由 `%SRC%` 覆盖同步；**只用来编译** |
| `%WS%\github-publish\<repo>` | 推送暂存 | 由 `%SRC%` 覆盖同步；**只用来推 GitHub** |

为什么要三份：构建会把 `build/`、`.gradle/` 写得到处都是；推送只想要干净的可发布文件。分开之后
「源是什么」永远只有一个答案。

---

## 1. 版本号只有一个来源

`app/gradle.properties`：

```properties
APP_VERSION=%VER%
APP_VERSION_CODE=%CODE%      # 每个版本 +1，不能重复、不能回退
```

`python scripts/bump.py %VER%` 会一次性改掉：`gradle.properties`、`README.md`、`README.en.md`、
`docs/index.html`（含所有 `?v=` 缓存戳）、`releases.txt`，并自动重新生成官网「最近的更新」表。

`python scripts/check_version.py` 校验六项（CHANGELOG 顶部 / 中英 README / 官网徽章 / `?v=` / releases.txt /
官网表格首行）；CI 里也跑这个，**版本号不一致直接红**。

---

## 2. 写 CHANGELOG

新小节插在**最新位置**（beta 之上；正式版转正时把 beta 小节留在下面）：

```markdown
## [%VER%] - YYYY-MM-DD

> 一句话总结（官网表格会优先用这一行，务必写人话，别写实现细节）

### 修复
- 症状 → 原因 → 修法

### 变更
- 从什么变成什么

### 验证
- 单测 N 个 0 失败；真机/模拟器验了哪几条
```

写作要求：写**影响范围**、写「从什么变成什么」、修复项写清「之前为什么会坏」。

---

## 3. 构建

```powershell
$ws = '%WS%'
$env:JAVA_HOME        = "$ws\build-env\jdk"
$env:ANDROID_HOME     = "$ws\build-env\sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = "$ws\build-env\gradle-home"
$env:TEMP = "$ws\build-temp"; $env:TMP = $env:TEMP

# 先把版本文件同步进构建副本
& "$ws\mxlike-build\mxlike\gradlew.bat" -p "$ws\mxlike-build\mxlike" --console=plain `
    "-Pkotlin.compiler.execution.strategy=in-process" `
    app:assembleArm64Release app:assembleX86Release app:testArm64DebugUnitTest app:lintArm64Release
```

**必须全绿**：两个 ABI 的 release、单元测试、lint（`abortOnError=true`）。
产物在 `app/build/outputs/apk/{arm64,x86}/release/`。

---

## 4. 产物校验（两条都必须对）

```powershell
$bt = "$ws\build-env\sdk\build-tools\36.1.0"
& "$bt\aapt2.exe" dump badging <apk> | Select-String "versionCode|versionName|native-code"
& "$bt\apksigner.bat" verify --print-certs <apk>
```

- `versionCode` / `versionName` 必须与 `gradle.properties` 一致
- 签名证书指纹必须与上一版相同（否则老版本无法覆盖升级）

---

## 5. 命名与交付

```
benbenyu-v%VER%-arm64.apk        # 平板/手机主包
benbenyu-v%VER%-x86_64.apk       # 模拟器/Chromebook
```

放两处：`%WS%\deliverables\`（本机留档）和 `%WS%\dist\`（上传用）。
**`deliverables` 只留当前版**，旧包删掉，避免下次拿错。

---

## 6. 发布说明 + 安全扫描

写 `release-notes-%VER%.md`：一句话定位 + 改了什么 + 怎么验证 + 安装说明（versionCode 从多少到多少）。

```powershell
python %WS%\scan_public.py --notes %WS%\release-notes-%VER%.md
```

扫描项：真实文件名/目录名、账号密码、内网地址、绝对路径。

**CHANGELOG / 发布说明里不许写真实目录名和片名**，一律写"某部 UHD 片""某个合集""某部番剧"、
"某部 WMV 老番目录"。`scan_public.py` 会读本机的 `private_terms.txt`（NAS 目录名清单，**不进仓库**）
逐条比对，命中就红。**发布说明和仓库文本都过一遍**，
输出必须干净（`扫描完成：可删` 之类）。这条不是形式主义——公开仓库泄露过一次 NAS 凭据。

---

## 7. 推送仓库

```powershell
robocopy %SRC% %WS%\github-publish\<repo> /E /XD build .gradle .idea .kotlin .git keystore __pycache__ `
    /XF *.apk *.log local.properties keystore.properties *.jks *.keystore *.pyc /NFL /NDL /NJH /NJS /NP
python %WS%\push_atomic.py --dry-run          # 先看会改哪些文件
python %WS%\push_atomic.py --message "release: %VER%（一句话）"
```

为什么用 `push_atomic.py` 而不是逐文件 PUT：Contents API 一次只提交一个文件，五六个文件就是
五六个 commit，中间态会让 CI 在"半新半旧"的代码上跑并报红。Git Data API 走
`blobs → tree → commit → ref`，**一次提交、一次 CI**。

> 隔壁项目如果有 `git`，这一步直接 `git add -A && git commit && git push` 即可，效果等价。

---

## 8. 建 Release 并上传资产

```powershell
$gh = 'gh'   # 或完整路径
$body = Get-Content "%WS%\release-notes-%VER%.md" -Raw
@{ tag_name = "v%VER%"; target_commitish = 'main'; name = "v%VER%"; body = $body; draft = $false; prerelease = $false } |
    ConvertTo-Json -Depth 5 | Set-Content "%WS%\rel-payload.json" -Encoding UTF8
$json = & $gh api -X POST repos/<owner>/<repo>/releases --input "%WS%\rel-payload.json"
$id = ($json | ConvertFrom-Json).id
foreach ($f in 'benbenyu-v%VER%-arm64.apk','benbenyu-v%VER%-x86_64.apk') {
    & $gh api -X POST "https://uploads.github.com/repos/<owner>/<repo>/releases/$id/assets?name=$f" `
        -H "Content-Type: application/octet-stream" --input "%WS%\dist\$f"
}
& $gh api "repos/<owner>/<repo>/releases/latest" --jq '.tag_name'
```

`latest` 必须指向新版本（prerelease 不会抢 `latest`，这是 beta 与正式版的区别）。

---

## 9. 发完检查

1. CI 三个 job 全绿：`build` / `lint` / `version-check`
2. 官网已更新：徽章版本、更新表首行 = 新版本（`?v=` 加时间戳强制刷新）
3. Release 里资产数量、大小正确
4. 收尾：删旧包、停 java/模拟器、`push_atomic.py --dry-run` 报告"没有差异"

---

## 10. beta 与正式版

| | beta | 正式版 |
|---|---|---|
| 版本号 | `%VER%-betaN`（如 `0.9.57-beta1`） | `%VER%` |
| Release | `prerelease = true` | `prerelease = false` |
| `latest` | 不动 | 指向它 |
| 转正 | 写正式版 CHANGELOG 小节（在 beta 之上）+ `bump.py %VER%`，代码不动 |

beta 阶段用来让用户先验；正式版只是"同一份代码 + 正式 CHANGELOG + 抬 versionCode"。

---

## 11. 热修与回滚

- **热修**：从当前正式版起一个 `X.Y.Z+1`，只带最小修复；CHANGELOG 写清"修 X.Y.Z 的什么"
- **回滚**：不动 tag（用户可能已下载），发一个更高的 `versionCode` 把行为改回去；
  Release 里说明"本版回滚了 X.Y.Z 的改动"
- **绝不**删除已发布 tag / 重传同名资产——会破坏别人的下载与签名信任链

---

## 12. 给别的项目抄什么

最小可用清单（按顺序）：

1. **版本号单一来源** + `bump`/`check` 两个脚本，CI 里跑 `check`
2. **release 签名**（`keystore.properties` 进 `.gitignore`，缺失时退回 debug 签名）
3. **CHANGELOG + 发布说明**：一个版本一节，摘要写人话
4. **发版前脱敏扫描**（自己写 20 行正则也值）
5. **一次性推送**（`git push` 或 Git Data API），避免中间态触发 CI
6. **CI**：`build` + `lint` + `version-check` 三件套
7. **`latest` 语义**：正式版抢 `latest`，beta 不抢

`push_atomic.py` / `scan_public.py` 可以整份拷走，只改文件顶部三个常量：

```python
OWNER, REPO, BRANCH = "<owner>", "<repo>", "main"
STAGE = r"<推送暂存目录>"
```
