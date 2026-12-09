#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成官网「最近的更新」表格。

背景：这张表以前是手写的，每发一版都要人工加一行，漏过一次（0.9.52 那行没写，
线上还显示 beta）。现在改成：

  1. `scripts/site_highlights.json` 里是**人工卖点**（版本 → 一句话），优先使用
  2. 没有人工文案的版本，自动从 `CHANGELOG.md` 该版本小节的第一条 bullet 生成
  3. 行按 `releases.txt` 的版本顺序倒序（新的在上），最多输出 [LIMIT] 行

只替换 `docs/index.html` 里 `<!-- site-changelog:begin -->` 与
`<!-- site-changelog:end -->` 之间的内容，表头和别的页面内容不动。
"""
import io
import json
import os
import re
import sys

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIMIT = 12

BEGIN = "<!-- site-changelog:begin -->"
END = "<!-- site-changelog:end -->"


def read(rel):
    with io.open(os.path.join(ROOT, rel), encoding="utf-8") as f:
        return f.read()


def write(rel, text):
    with io.open(os.path.join(ROOT, rel), "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def clean(text):
    """去掉 markdown 修饰，压成一行，截断到 ~110 字。"""
    text = re.sub(r"`([^`]*)`", r"\1", text)
    text = re.sub(r"\*\*([^*]*)\*\*", r"\1", text)
    text = re.sub(r"\[([^\]]*)\]\([^)]*\)", r"\1", text)
    text = text.replace("：", "：").strip()
    text = re.sub(r"\s+", " ", text)
    if len(text) > 110:
        text = text[:109].rstrip() + "…"
    return text


def first_bullet(changelog, version):
    """自动文案：优先取版本小节开头的 "> 一句话总结"，没有才退回第一条 bullet。

    写成 bullet 往往是最硬核的实现细节（比如 "NasThumbnails.storeDisk() 原来..."），
    放到官网"最近的更新"里读者看不懂；而每个版本开头的 blockquote 本来就是人写的摘要。
    """
    pattern = re.compile(
        r"^## \[" + re.escape(version) + r"\].*?$(.*?)(?=^## \[|\Z)",
        re.M | re.S,
    )
    m = pattern.search(changelog)
    if not m:
        return ""
    body = m.group(1)
    for line in body.splitlines():
        line = line.strip()
        if line.startswith(">"):
            summary = clean(line.lstrip("> ").strip())
            if summary:
                return summary
        elif line.startswith("- "):
            return clean(line[2:])
        elif line.startswith("### "):
            continue
    return ""


def main():
    highlights = {}
    path = os.path.join(ROOT, "scripts", "site_highlights.json")
    if os.path.exists(path):
        with io.open(path, encoding="utf-8") as f:
            highlights = json.load(f)

    changelog = read("CHANGELOG.md")
    versions = []
    for line in read("releases.txt").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split()
        if len(parts) == 2 and parts[1].isdigit():
            versions.append(parts[0])
    versions.reverse()          # 新的在上

    rows = []
    for ver in versions[:LIMIT]:
        desc = highlights.get(ver) or first_bullet(changelog, ver)
        if not desc:
            continue
        if "-beta" in ver:
            # 版本号已经带 beta，文案里再说一遍"测试版："就重复了
            desc = re.sub(r"^测试版[：:]\s*", "", desc)
            rows.append('    <tr><td class="v">%s</td><td><em>测试版</em> · %s</td></tr>' % (ver, desc))
        else:
            rows.append('    <tr><td class="v">%s</td><td>%s</td></tr>' % (ver, desc))

    html = read("docs/index.html")
    if BEGIN not in html or END not in html:
        sys.exit("docs/index.html 里缺少 %s / %s 标记" % (BEGIN, END))
    head, rest = html.split(BEGIN, 1)
    _, tail = rest.split(END, 1)
    body = "\n" + "\n".join(rows) + "\n  "
    write("docs/index.html", head + BEGIN + body + END + tail)
    print("官网更新表已生成：%d 行（最新 %s）" % (len(rows), versions[0] if versions else "-"))


if __name__ == "__main__":
    main()
