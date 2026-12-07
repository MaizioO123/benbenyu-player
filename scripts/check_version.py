#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""校验版本号在四处保持一致（本地和 CI 都用它）。

单一来源是 gradle.properties 的 APP_VERSION，要求：
  1. CHANGELOG.md 顶部小节 ==  APP_VERSION
  2. README.md 里 `当前版本 **vX.Y.Z**` == APP_VERSION
  3. README.en.md 里 `Current version: **vX.Y.Z**` == APP_VERSION
  4. docs/index.html 里 `<div class="ver">vX.Y.Z</div>` == APP_VERSION
  5. 所有 `?v=` 缓存串 == APP_VERSION（截图缓存不刷新就是这里漏了）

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
    top = re.search(r"^## \[([0-9]+\.[0-9]+\.[0-9]+)\]", changelog, re.M)
    if not top:
        problems.append("CHANGELOG.md 找不到版本小节")
    elif top.group(1) != version:
        problems.append("CHANGELOG 顶部是 %s，应为 %s" % (top.group(1), version))

    for rel, pattern, label in [
        ("README.md", r"当前版本 \*\*v([0-9.]+)\*\*", "README.md 当前版本"),
        ("README.en.md", r"Current version: \*\*v([0-9.]+)\*\*", "README.en.md 当前版本"),
        ("docs/index.html", r'<div class="ver">v([0-9.]+)</div>', "官网徽章"),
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
        stale = sorted({v for v in re.findall(r"\?v=([0-9a-z.]+)", text) if v != version})
        if stale:
            problems.append("%s 里有别的 ?v=：%s" % (rel, ", ".join(stale)))

    if problems:
        print("\n不一致：")
        for p in problems:
            print("  [X] " + p)
        sys.exit(1)
    print("OK: 版本号一致（CHANGELOG / README 中英 / 官网 / 所有 ?v=）")


if __name__ == "__main__":
    main()
