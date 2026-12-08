#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""校验版本号在四处保持一致（本地和 CI 都用它）。

单一来源是 gradle.properties 的 APP_VERSION，要求：
  1. CHANGELOG.md 顶部小节 ==  APP_VERSION
  2. README.md 里 `当前版本 **vX.Y.Z**` == APP_VERSION
  3. README.en.md 里 `Current version: **vX.Y.Z**` == APP_VERSION
  4. docs/index.html 里 `<div class="ver">vX.Y.Z</div>` == APP_VERSION
  5. 所有 `?v=` 缓存串 == APP_VERSION（截图缓存不刷新就是这里漏了）
  6. 官网「更新记录」表格首行 == APP_VERSION（漏写线上就还显示旧版本）

任何一条不满足就以非零码退出，CI 会红。
"""
import io
import os
import re
import sys

# Windows 控制台默认 GBK，统一按 UTF-8 输出，避免中文和符号报错
try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def read(rel):
    path = os.path.join(ROOT, rel)
    if not os.path.exists(path):
        return ""
    with io.open(path, encoding="utf-8") as f:
        return f.read()


def main():
    problems = []
    gp = read("gradle.properties")
    m = re.search(r"^APP_VERSION=(\S+)$", gp, re.M)
    if not m:
        sys.exit("gradle.properties 里没有 APP_VERSION")
    version = m.group(1)
    print("APP_VERSION = %s" % version)

    changelog = read("CHANGELOG.md")
    top = re.search(r"^## \[(\d[0-9A-Za-z.\-]*)\]", changelog, re.M)
    if not top:
        problems.append("CHANGELOG.md 找不到版本小节")
    elif top.group(1) != version:
        problems.append("CHANGELOG 顶部是 %s，应为 %s" % (top.group(1), version))

    for rel, pattern, label in [
        ("README.md", r"当前版本 \*\*v([0-9A-Za-z.\-]+)\*\*", "README.md 当前版本"),
        ("README.en.md", r"Current version: \*\*v([0-9A-Za-z.\-]+)\*\*", "README.en.md 当前版本"),
        ("docs/index.html", r'<div class="ver">v([0-9A-Za-z.\-]+)</div>', "官网徽章"),
    ]:
        text = read(rel)
        if not text:
            problems.append("%s 不存在" % rel)
            continue
        m = re.search(pattern, text)
        if not m:
            problems.append("%s 里找不到版本号（正则 %s）" % (label, pattern))
        elif m.group(1) != version:
            problems.append("%s 是 %s，应为 %s" % (label, m.group(1), version))

    for rel in ("README.md", "README.en.md", "docs/index.html"):
        text = read(rel)
        stale = sorted({v for v in re.findall(r"\?v=([0-9A-Za-z.\-]+)", text) if v != version})
        if stale:
            problems.append("%s 里有别的 ?v=：%s" % (rel, ", ".join(stale)))

    # 6. 官网「更新记录」表格必须有当前版本那一行，且排在第一行（新的在最上面）。
    #    之前漏过：bump.py 会自动改徽章/下载链接/?v=，但表格行是手写的，漏了线上就还显示 beta。
    html = read("docs/index.html")
    rows = re.findall(r'<td class="v">([0-9A-Za-z.\-]+)</td>', html)
    if not rows:
        problems.append("官网更新记录表格里找不到任何版本行")
    else:
        if rows[0] != version:
            problems.append("官网更新记录第一行是 %s，应为 %s（新的要在最上面）" % (rows[0], version))
        if version not in rows:
            problems.append("官网更新记录表格里没有 %s 这一行（发布时漏写了）" % version)

    # versionCode 必须单调递增，且 gradle.properties 与 releases.txt 的最后一行一致
    rel_path = os.path.join(ROOT, "releases.txt")
    if os.path.exists(rel_path):
        entries = []
        for line in read("releases.txt").split("\n"):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split()
            if len(parts) != 2 or not parts[1].isdigit():
                problems.append("releases.txt 行格式不对：%r" % line)
                continue
            entries.append((parts[0], int(parts[1])))
        if not entries:
            problems.append("releases.txt 里没有任何版本记录")
        else:
            codes = [c for _, c in entries]
            if any(b <= a for a, b in zip(codes, codes[1:])):
                problems.append("releases.txt 的 versionCode 不是严格递增：%s" % codes)
            last_ver, last_code = entries[-1]
            m = re.search(r"^APP_VERSION_CODE=(\d+)$", gp, re.M)
            gradle_code = int(m.group(1)) if m else -1
            if last_ver != version:
                problems.append("releases.txt 最后一行是 %s，应为 %s" % (last_ver, version))
            if last_code != gradle_code:
                problems.append("releases.txt 最后 code=%d，gradle.properties 是 %d" % (last_code, gradle_code))
    else:
        problems.append("缺少 releases.txt（记录 versionCode 递增用）")

    if problems:
        print("\n不一致：")
        for p in problems:
            print("  [X] " + p)
        sys.exit(1)
    print("OK: 版本号一致（CHANGELOG / README 中英 / 官网 / 所有 ?v=）")


if __name__ == "__main__":
    main()