# 发版手册

这份文件写给「下次的自己」。每发一个版本照着做一遍即可，不需要重新摸索。

---

## 0. 先记住三件事

1. **这台机器上没有 git**（Windows 侧）。代码通过 **GitHub REST API** 上传，不要去找 `git.exe`。
2. **构建环境在** `C:\Users\starc\Documents\deepseek-harness\default-workspace\build-env\`
   （JDK 17 / Android SDK 35 / Gradle 缓存 / 模拟器），不要再往 `%TEMP%` 里放。
3. **签名密钥不进仓库**：本地 `mxlike/keystore/benbenyu.jks` + `mxlike/keystore.properties`，
   两者都在 `.gitignore` 里。别人 clone 下来没有它们时，Gradle 自动退回默认 debug 签名。

---

## 1. 改版本号

`mxlike/app/build.gradle.kts`：

```kotlin
versionCode = 52          // 每个版本 +1，不能重复
versionName = "0.9.23"    // 次版本号代表功能批次
```

---

## 2. 写更新日志

打开 `CHANGELOG.md`，把 `## [Unreleased]` 里的内容挪到新的版本小节：

```markdown
## [0.9.24] - 2026-12-06

### 新增
- ...
### 修复
- 症状 → 原因 → 修法
```

三条写作要求：写影响范围、写「从什么变成什么」、修复项写清「为什么之前会坏」。

---

## 3. 编译与检查

```powershell
# 1) 同步源码到工作区构建副本（沙箱只允许写工作区），并编译 arm64 包
pwsh -File C:\Users\starc\Documents\deepseek-harness\default-workspace\build-ws.ps1

# 2) lint（abortOnError=true，必须过）
$ws = 'C:\Users\starc\Documents\deepseek-harness\default-workspace'
$env:JAVA_HOME = "$ws\build-env\jdk"
$env:ANDROID_HOME = "$ws\build-env\sdk"; $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:GRADLE_USER_HOME = "$ws\build-env\gradle-home"
$env:TEMP = "$ws\build-temp"; $env:TMP = "$ws\build-temp"
& "$ws\mxlike-build\mxlike\gradlew.bat" -p "$ws\mxlike-build\mxlike" --console=plain `
    "-Pkotlin.compiler.execution.strategy=in-process" app:lintDebug
```

产物：`mxlike-build\mxlike\app\build\outputs\apk\debug\app-debug.apk`

核对两件事（两条都必须对）：

```powershell
# 版本号 / ABI（发版必须是 arm64-v8a only）
& "$ws\build-env\sdk\build-tools\35.0.0\aapt2.exe" dump badging <apk> | Select-String "versionName|native-code"

# 签名证书（应始终是 6a3606…dd2，否则老版本无法覆盖升级）
& "$ws\build-env\sdk\build-tools\35.0.0\apksigner.bat" verify --print-certs <apk>
```

两个 ABI 各出一个包（`app:assembleArm64Debug` / `app:assembleX86Debug`）：
`mxlike-handoff\dist\benbenyu-vX.Y.Z-arm64.apk` 与 `...-x86_64.apk`，再各复制一份到
`default-workspace\deliverables\` 下同名副本；旧包移进 `dist\archive\`。

---

## 4. 上传代码到 GitHub

仓库：`MaizioO123/benbenyu-player`（public，默认分支 `main`）。

### 4.1 先准备一份"可发布副本"

不要直接推整个工作目录——里面可能有构建产物、key、临时文件。

```powershell
$ws = 'C:\Users\starc\Documents\deepseek-harness\default-workspace'
$stage = "$ws\github-publish\benbenyu-player"
robocopy 'C:\Users\starc\Documents\mxlike-handoff\mxlike' $stage /E `
    /XD build .gradle .git .kotlin keystore /XF *.apk *.log local.properties keystore.properties `
    /NFL /NDL /NJH /NJS /NP
```

- **不要把 `keystore/`、`keystore.properties`、`local.properties` 带进去**
- 文档里的 NAS 地址/账号/密码必须换成占位符再上传（用 `Select-String` 自查一遍）
- 上传前顺手 `Get-ChildItem -Recurse -File | Select-String "<真实密码片段>|<密码>|192\.168\."` 确认零命中

### 4.2 一次性推成一个 commit（**必须**）

**不要**用 Contents API 逐个文件 PUT：一个文件一次提交，五六个文件就是五六次 push，
中间那几次仓库是不自洽的（例如 `BrowserScreen.kt` 已经调用新签名，而 `NasThumbnails.kt`
还是旧的），CI 正好在中间态触发就会红，你会收到 `run failed: Build APK` 的失败邮件。
0.9.28 / 0.9.30 两次红就是这么来的。

用 Git Data API 一次推完：

```powershell
$ws  = 'C:\Users\starc\Documents\deepseek-harness\default-workspace'
$py  = 'C:\Users\starc\.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe'
& $py "$ws\push_atomic.py" --dry-run        # 先看要改哪些文件
& $py "$ws\push_atomic.py"                  # 提交信息自动用 versionName + 文件列表
```

它做的事：对比本地 stage 与远端每个 blob 的 SHA → 新建 blobs → 一次 tree → 一个 commit →
更新 `refs/heads/main`。结果：**一次提交、一次 CI**。

工作流里也加了 `concurrency`（`build-${{ github.ref }}` + `cancel-in-progress`），
同一分支连续推送时只保留最后一次构建，不会再刷出一堆排队任务。

### 4.2.1 单个文件的小修（可以直接用 Contents API）

Python（用 DSH 自带的解释器）+ `gh auth token`：

```python
import base64, json, os, subprocess, urllib.request, urllib.parse

OWNER, REPO, BRANCH = "MaizioO123", "benbenyu-player", "main"
STAGE = r"C:\Users\starc\Documents\deepseek-harness\default-workspace\github-publish\benbenyu-player"
token = subprocess.check_output(["gh", "auth", "token"], text=True).strip()

def api(method, path, payload=None):
    req = urllib.request.Request(
        "https://api.github.com" + path,
        data=json.dumps(payload).encode() if payload is not None else None,
        method=method,
    )
    req.add_header("Authorization", "Bearer " + token)
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req, timeout=120) as r:
        return json.loads(r.read().decode() or "{}")

for rel in ["app/build.gradle.kts", "CHANGELOG.md"]:      # 改成这次要更新的文件
    content = base64.b64encode(open(os.path.join(STAGE, rel), "rb").read()).decode()
    path = urllib.parse.quote(rel)
    try:
        cur = api("GET", f"/repos/{OWNER}/{REPO}/contents/{path}?ref={BRANCH}")
        sha = cur["sha"]
    except Exception:
        sha = None
    payload = {"message": f"更新 {rel}", "content": content, "branch": BRANCH}
    if sha:
        payload["sha"] = sha
    api("PUT", f"/repos/{OWNER}/{REPO}/contents/{path}", payload)
    print("ok", rel)
```

注意：

- **空仓库**不能用 `POST /git/refs` 起头，会 409 `Git Repository is empty`；先 PUT 一个文件建立首个提交
- 想压缩历史：用同一个 tree 建一个无父 commit，再 `PATCH /git/refs/heads/main`（带 `force`）
- 改 `.github/workflows/*` 需要 token 带 `workflow` scope；没有就先 `gh auth refresh -h github.com -s workflow`

### 4.3 如果以后装了 Git for Windows

那就可以用常规流程：`git add -A && git commit -m "..." && git push`，其余步骤不变。

---

## 5. 发布 Release

```powershell
$ws  = 'C:\Users\starc\Documents\deepseek-harness\default-workspace'
$apk = "$ws\deliverables\benbenyu-v0.9.24-arm64.apk"

gh release create v0.9.24 "$apk#笨笨鱼player v0.9.24（arm64）" `
    -R MaizioO123/benbenyu-player `
    --target main `
    --title "v0.9.24 — 一句话主题" `
    --notes-file "$ws\github-publish\benbenyu-player\CHANGELOG-notes-0.9.24.md"
```

- `--notes-file` 用**从 CHANGELOG 里摘出来的这一版内容**，不要整份贴上去
- 说明正文可以套 `RELEASING.md` 里的模板（见下），末尾补一行指向 CHANGELOG 的绝对链接
- 资产名统一 `benbenyu-vX.Y.Z-arm64.apk`

Release 说明模板：

```markdown
一句话概括这个版本。

## 新增
- ...

## 修复
- 症状 → 原因 → 修法

## 安装
下载 `benbenyu-vX.Y.Z-arm64.apk`，覆盖安装即可（与之前版本同一签名）。仅 arm64。

---
完整变更见 [CHANGELOG.md](https://github.com/MaizioO123/benbenyu-player/blob/main/CHANGELOG.md)。
```

---

## 6. Pages 站点

`docs/index.html` 为入口（配 `docs/.nojekyll`），GitHub Pages 源设为 **main /docs**，
推送到 main 会自动触发 `pages-build-deployment`，约 30 秒后生效：
<https://maizioo123.github.io/benbenyu-player/>

改截图：`docs/images/home.jpg`、`player.jpg`、`settings.jpg`（建议 720px 宽、JPEG q≈4，单张 30–70 KB）。
拍图方式见第 8 节。

---

## 7. CI

`.github/workflows/build.yml`：push 到 main 自动 `assembleDebug` 并上传 artifact（保留 90 天）。

- 只改 `*.md` / `docs/**` / `LICENSE` 时跳过（`paths-ignore`）
- 手动跑：`gh workflow run build.yml -R MaizioO123/benbenyu-player`
- 看结果：`gh run list -R MaizioO123/benbenyu-player --limit 3`

---

## 8. 本机特殊坑（都踩过）

### 沙箱只能写工作区

Gradle 守护进程在 `Documents\mxlike-handoff\mxlike` 里建 `.gradle\8.9\fileHashes\...lock` 会
`AccessDeniedException`，Kotlin 编译器写 `%TEMP%` 也一样。所以：

- 源码固定同步到 `default-workspace\mxlike-build\mxlike` 再编译
- `TEMP/TMP` 指到 `default-workspace\build-temp`
- 加 `-Pkotlin.compiler.execution.strategy=in-process`

### 模拟器起不来

解压出来的 emulator 带 **Low 完整性标签**，Low 进程写不了用户 Temp，netsimd 报
`os error 5`、adb 永远 offline。修：

```powershell
icacls "$ws\build-env\sdk\emulator" /setintegritylevel "(OI)(CI)M" /T /C /Q
icacls "$ws\build-env\sdk\system-images" /setintegritylevel "(OI)(CI)M" /T /C /Q
icacls "$ws\emulator-home" /setintegritylevel "(OI)(CI)M" /T /C /Q
```

启动参数：`-avd mxlike -no-window -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 2048 -cores 2`，
API 35 大约 60 秒 `sys.boot_completed=1`。

### 媒体库不认新推的文件

`MEDIA_SCANNER_SCAN_FILE` 广播在新系统上已失效，用：

```powershell
adb push 视频 /sdcard/Movies/
adb shell content call --uri content://media --method scan_volume --arg external_primary
```

### 截图

- 应用数据要清干净（`adb shell pm clear com.mxlike.player`），只留一段测试视频，避免把私人片名拍进去
- 播放页截图：先点一下画面唤出控制条，**200ms 内**抓图，否则 3 秒后自动隐藏
- 拍完用 `ffmpeg -i in.png -vf scale=720:-1 -q:v 4 out.jpg` 压一遍再上传

### 模拟器验证能力边界

- swiftshader 播不了 10bit HEVC（黑屏有声），这类只能真机验
- 音量/亮度数值在模拟器里看不出来（背光不进截图）

---

## 9. 发版检查清单

```markdown
- [ ] versionCode +1、versionName 已改
- [ ] CHANGELOG 已写（Unreleased → 新版本小节 + 日期）
- [ ] assembleDebug 通过、lintDebug 通过
- [ ] APK 版本号 / arm64 only / 证书 SHA-256 = 6a3606…dd2
- [ ] dist 与 deliverables 各放一份，旧包进 dist\archive
- [ ] 发布副本已排除 keystore / keystore.properties / local.properties / build
- [ ] 文档里 NAS 地址、账号、密码已脱敏（自查零命中）
- [ ] 代码已推到 main，CI 绿
- [ ] Release 已建，APK 资产已挂，说明指向 CHANGELOG
- [ ] Pages 站点能打开、截图正常显示
```

---

## 隐私检查（每次发版必须做）

发布说明里不要出现用户的真实文件名、目录名、账号或内网地址，一律用占位（xxx.mp4、某部片子）。发版前先跑一次扫描：

```n
python scan_public.py --notes release-notes-X.Y.Z.md

```n
有命中就不要发。
