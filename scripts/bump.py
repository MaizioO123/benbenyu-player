#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""改版本号 + 同步所有出现版本串的地方（单一来源是 gradle.properties）。

用法：
    python scripts/bump.py 0.9.50            # 版本号 +1（versionCode 自动加 1）
    python scripts/bump.py 1.0.0 --code 100  # 显式指定 versionCode

做的事：
    1. 改 gradle.properties 的 APP_VERSION / APP_VERSION_CODE
    2. README.md / README.en.md 里的 `v<旧版本>` 与 `?v=<旧版本>`
    3. docs/index.html 的徽章版本、`?v=<旧版本>`、表格里的 `<td class="v">旧版本</td>`
    4. 打印每一处改动（文件:行号），改完可以用 scripts/check_version.py 复核

前置：CHANGELOG.md 必须已经有 `## [新版本]` 小节，否则拒绝执行（强制先写更新日志）。
"""
import io
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GP = os.path.join(ROOT, "gradle.properties")
CHANGELOG = os.path.join(ROOT, "CHANGELOG.md")
RELEASES = os.path.join(ROOT, "releases.txt")
TARGETS = ["README.md", "README.en.md", "docs/index.html"]


def read(path):
    with io.open(path, encoding="utf-8") as f:
        return f.read()


def write(path, text):
    with io.open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def current_version():
    m = re.search(r"^APP_VERSION=(\S+)$", read(GP), re.M)
    if not m:
        sys.exit("gradle.properties 里找不到 APP_VERSION")
    return m.group(1)


def current_code():
    m = re.search(r"^APP_VERSION_CODE=(\d+)$", read(GP), re.M)
    return int(m.group(1)) if m else 1


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    if not args:
        sys.exit(__doc__)
    new = args[0]
    if not re.fullmatch(r"\d+\.\d+\.\d+(-[0-9A-Za-z.]+)?", new):
        sys.exit("版本号格式应为 x.y.z 或 x.y.z-betaN，例如 0.9.50 / 0.9.50-beta1")
    code = None
    for a in sys.argv[1:]:
        if a.startswith("--code"):
            code = int(a.split("=", 1)[1]) if "=" in a else None
    old = current_version()
    if new == old:
        sys.exit("新旧版本相同：%s" % old)
    changelog = read(CHANGELOG)
    if "## [%s]" % new not in changelog:
        sys.exit("CHANGELOG.md 里还没有 `## [%s]` 小节，先写更新日志再改版本号" % new)

    code = code if code else current_code() + 1
    changed = []

    # 1) gradle.properties
    gp = read(GP)
    gp2 = re.sub(r"^APP_VERSION=.*$", "APP_VERSION=%s" % new, gp, flags=re.M)
    gp2 = re.sub(r"^APP_VERSION_CODE=.*$", "APP_VERSION_CODE=%d" % code, gp2, flags=re.M)
    write(GP, gp2)
    changed.append("gradle.properties: APP_VERSION %s→%s, APP_VERSION_CODE→%d" % (old, new, code))

    # 2/3) 各文档里的版本串与缓存串
    for rel in TARGETS:
        path = os.path.join(ROOT, rel)
        if not os.path.exists(path):
            continue
        text = read(path)
        before = text
        text = text.replace("?v=%s" % old, "?v=%s" % new)
        text = text.replace("v%s" % old, "v%s" % new)
        text = text.replace('versionName = "%s"' % old, 'versionName = "%s"' % new)
        if text != before:
            write(path, text)
            hits = [i + 1 for i, line in enumerate(text.split("\n"))
                    if new in line and old not in line.replace(new, "")]
            changed.append("%s: %d 处（行 %s）" % (rel, len(hits), ", ".join(map(str, hits[:12]))))

    # 记进 releases.txt：check_version.py 用它校验 versionCode 单调递增
    rel_path = RELEASES
    if os.path.exists(rel_path):
        rel_text = read(rel_path).rstrip("\n")
        rel_text += "\n%s %d\n" % (new, code)
        write(rel_path, rel_text)
        changed.append("releases.txt: 追加 %s %d" % (new, code))

    print("版本号 %s → %s（versionCode %d）" % (old, new, code))
    for c in changed:
        print("  " + c)
    print("\n下一步：python scripts/check_version.py 复核")


def refresh_site_changelog():
    """发版时顺手重新生成官网「最近的更新」表（缺人工文案的版本自动从 CHANGELOG 取第一条）。

    失败只警告，不阻塞发版。
    """
    import subprocess
    import sys
    script = os.path.join(os.path.dirname(os.path.abspath(__file__)), "gen_site_changelog.py")
    if not os.path.exists(script):
        return
    result = subprocess.run(
        [sys.executable, script], capture_output=True, text=True,
        encoding="utf-8", errors="replace",
    )
    if result.returncode == 0:
        print("  " + (result.stdout or "").strip())
    else:
        print("  [warn] 官网更新表生成失败：" + ((result.stderr or result.stdout or "").strip()[:200]))


if __name__ == "__main__":
    main()
    refresh_site_changelog()
