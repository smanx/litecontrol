#!/usr/bin/env python3
"""Generate AI release notes from commits since the previous official tag.

Runs inside GitHub Actions (ubuntu-latest). Calls GitHub Copilot CLI using the
built-in GITHUB_TOKEN (auth handled via environment variables), and exits with a
non-zero status if the AI summary cannot be produced or fails validation, so the
calling workflow can fall back to GitHub's default --generate-notes.
"""
import argparse
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
VERSION_TAG_RE = re.compile(r"^v?\d+\.\d+\.\d+$")


def reconfigure_stdout():
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def run_git(args, check=True, timeout=30):
    p = subprocess.run(
        ["git", "-C", str(REPO_ROOT)] + args,
        capture_output=True, text=True, encoding="utf-8", errors="replace",
        timeout=timeout,
    )
    if check and p.returncode != 0:
        raise RuntimeError(f"git {' '.join(args)} failed: {p.stderr.strip()[:300]}")
    return p.stdout.strip()


def parse_ver(tag):
    m = re.match(r"^v?(\d+)\.(\d+)\.(\d+)$", tag)
    return tuple(int(x) for x in m.groups()) if m else (0, 0, 0)


def find_context(target_tag):
    # 如果 tag 尚未在本地 git 中存在（例如 manual-<run> 待创建的 tag），以当前 HEAD 为终点
    p = run_git(["rev-parse", "--verify", "--quiet", f"{target_tag}^{{commit}}"], check=False)
    target_ref = target_tag if p else "HEAD"
    target_commit = run_git(["rev-parse", target_ref])

    tags_out = run_git(["tag", "--merged", target_ref, "--sort=-version:refname"], check=False)
    candidates = [t.strip() for t in tags_out.splitlines() if VERSION_TAG_RE.match(t.strip())]
    candidates = [t for t in dict.fromkeys(candidates) if t != target_tag]
    # 按数值版本号降序，找当前提交之前最近的正式版本
    candidates.sort(key=parse_ver, reverse=True)

    prev_tag = None
    for t in candidates:
        try:
            if run_git(["rev-parse", f"{t}^{{commit}}"]) != target_commit:
                prev_tag = t
                break
        except Exception:
            continue

    if prev_tag:
        log_range = f"{prev_tag}..{target_ref}"
    else:
        log_range = f"-n 20 {target_ref}"
    return prev_tag, target_ref, log_range


def collect_commits(log_range):
    args = ["log", "--no-merges", "--pretty=format:%h%x1f%s"] + log_range.split()
    raw = run_git(args)
    items = []
    for line in raw.splitlines():
        if "\x1f" in line:
            _, subject = line.split("\x1f", 1)
            subject = subject.strip()
            if subject:
                items.append(subject)
    return items[:50]


def build_prompt(target_label, prev_tag, commits):
    scope = f"{prev_tag} -> {target_label}" if prev_tag else target_label
    body = "\n".join(f"- {s}" for s in commits)
    return (
        "你是轻控（LiteControl，一款 Android 投屏/远程控制应用）的更新日志撰写助手。\n"
        "请根据下面这段 Git 提交记录，为 GitHub Release 写一段面向用户的更新说明。\n\n"
        "严格要求：\n"
        "1. 输出中文 Markdown，第一行固定写 `## 更新内容`（前面不要任何寒暄、说明或代码块围栏）。\n"
        "2. 正文给出 3~6 条要点，每条以 `- **` 开头，例如 `- **安装包瘦身**：……`；把相近改动合并成一条，"
        "如果独立改动不足 3 项就写 2~3 条即可，不要硬凑或重复。\n"
        "3. 面向普通用户写：说清楚新增了什么、哪里更好用了、修复了什么现象；删掉类名/方法名/文件名"
        "（例如 AppListHelper、CastActivity、split 等代码内部名词），但具体用户有感知的数字（如体积从 888KB 降到 652KB、帧率等）要保留。\n"
        "4. 忽略纯版本号提交标题前缀（如 `LiteControl 3.1.3：`）、纯文档更新（README、docs: 开头且与软件功能无关）、"
        "交互原型 HTML 文件同步和纯代码注释整理；不要把「未提交」「保持未提交」之类开发状态写进去。\n"
        "5. 不要编造提交里没有的功能，不要输出 commit 哈希、git 命令或链接，也不要自己加 Full Changelog 链接（脚本会统一追加）。\n\n"
        f"版本区间：{scope}\n"
        f"提交记录（每条一行）：\n{body}\n"
    )


def clean_ai_text(text):
    s = (text or "").strip()
    # 去掉模型偶尔包裹整段的代码块围栏
    m = re.match(r"^```(?:markdown|md)?\s*\n(.*)\n```\s*$", s, flags=re.S)
    if m:
        s = m.group(1).strip()
    if len(s) < 25 or "- " not in s:
        return None
    # 排除明显把登录/报错信息当作正文输出的情况
    head = s[:300].lower()
    bad_markers = ["unauthorized", "authentication failed", "not logged in", "failed to authenticate",
                   "rate limit exceeded", "quota exceeded", "http 401", "error:"]
    if any(b in head for b in bad_markers):
        return None
    if len(s) > 4500:
        s = s[:4500].rsplit("\n", 1)[0]
    return s


def call_copilot(prompt):
    exe = shutil.which("copilot")
    if not exe:
        raise RuntimeError("copilot CLI not found in PATH")
    cmd = [exe, "-p", prompt, "-s", "--no-ask-user"]
    if os.name == "nt" and exe.lower().endswith((".cmd", ".bat")):
        cmd = [os.environ.get("COMSPEC", "cmd.exe"), "/c"] + cmd
    p = subprocess.run(
        cmd,
        stdin=subprocess.DEVNULL, capture_output=True,
        text=True, encoding="utf-8", errors="replace",
        timeout=120,
        cwd=str(REPO_ROOT),
    )
    if p.returncode != 0:
        raise RuntimeError(f"copilot exited with {p.returncode}: {p.stderr.strip()[-400:]}")
    return p.stdout


def main():
    reconfigure_stdout()
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag", required=True, help="当前 Release 的 tag（如 3.1.3 或 manual-123）")
    ap.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", "smanx/litecontrol"))
    ap.add_argument("--out", default="release-notes.md")
    ap.add_argument("--mock-response", default=None, help=argparse.SUPPRESS)
    args = ap.parse_args()

    out_path = Path(args.out)
    try:
        prev_tag, target_ref, log_range = find_context(args.tag)
        commits = collect_commits(log_range)
        print(f"Target ref: {target_ref}, prev official tag: {prev_tag}, commits found: {len(commits)}")
        if not commits:
            raise RuntimeError("No commits found between previous tag and target")

        prompt = build_prompt(args.tag, prev_tag, commits)
        print(f"Prompt size: {len(prompt.encode('utf-8'))} bytes")

        raw_ai = args.mock_response if args.mock_response is not None else call_copilot(prompt)
        ai_body = clean_ai_text(raw_ai)
        if not ai_body:
            raise RuntimeError("AI response failed validation (empty / too short / error text)")

        if prev_tag:
            footer = (
                "---\n\n"
                f"[查看与 {prev_tag} 的完整变更记录（Full Changelog）]"
                f"(https://github.com/{args.repo}/compare/{prev_tag}...{args.tag})\n"
            )
        else:
            footer = f"\n---\n\n[查看仓库提交记录](https://github.com/{args.repo}/commits)\n"

        final_md = ai_body.rstrip() + "\n\n" + footer
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_text(final_md, encoding="utf-8")
        print("AI release notes generated successfully:")
        print("----- PREVIEW -----")
        print(final_md)
        print("-------------------")
        return 0
    except subprocess.TimeoutExpired:
        print("Copilot CLI timed out (>120s); will fall back to default notes.", file=sys.stderr)
    except Exception as e:
        print(f"AI release notes failed: {e}; will fall back to default notes.", file=sys.stderr)
    # 失败时不留下半成品文件，确保 workflow 判断准确
    if out_path.exists():
        try:
            out_path.unlink()
        except OSError:
            pass
    return 1


if __name__ == "__main__":
    sys.exit(main())
