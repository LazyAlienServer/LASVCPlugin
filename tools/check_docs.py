"""Check inline local Markdown links and heading anchors in the published guides."""

import re
import unicodedata
from functools import lru_cache
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})(.*)$")
HEADING = re.compile(r"^ {0,3}#{1,6}\s+(.+?)\s*$")
LINK = re.compile(r"(?<!\\)\]\(\s*(?:<([^>\n]+)>|((?:[^\s()]+|\([^\s()]*\))+))(?:\s+\"[^\"]*\")?\s*\)")


@lru_cache(maxsize=None)
def prose(path):
    fence = ""
    lines = []
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        match = FENCE.match(line)
        if fence:
            if match and match[1].startswith(fence) and not match[2].strip():
                fence = ""
        elif match:
            fence = match[1]
        else:
            lines.append((number, line))
    return lines


@lru_cache(maxsize=None)
def anchors(path):
    used = set()
    for _, line in prose(path):
        match = HEADING.match(line)
        if not match:
            continue
        text = re.sub(r"\s+#+$", "", match[1])
        text = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", text)
        slug = "".join(
            "-" if ch == " " else ch
            for ch in text.lower()
            if ch in " -_" or unicodedata.category(ch)[0] in "LMN"
        )
        anchor = slug
        suffix = 1
        while anchor in used:
            anchor = f"{slug}-{suffix}"
            suffix += 1
        used.add(anchor)
    return used


def resolve(source, raw_path):
    if not raw_path:
        return source
    path = source.parent
    for part in unquote(raw_path).split("/"):
        if part in ("", "."):
            continue
        if part == "..":
            if path == ROOT:
                return None
            path = path.parent
        elif path.is_dir() and any(entry.name == part for entry in path.iterdir()):
            path /= part
        else:
            return None
    return path


def main():
    errors = 0
    guides = [ROOT / "README.md", *sorted((ROOT / "config").rglob("*.md")),
              *sorted((ROOT / "docs").rglob("*.md"))]
    for source in guides:
        for number, line in prose(source):
            for match in LINK.finditer(line):
                url = match[1] or match[2]
                link = urlsplit(url)
                if link.scheme or link.netloc:
                    continue
                target = resolve(source, link.path)
                if target is None:
                    reason = "missing local path (check case)"
                elif link.fragment and target.suffix.lower() == ".md" and target.is_file() and unquote(link.fragment) not in anchors(target):
                    reason = "missing heading anchor"
                else:
                    continue
                print(f"{source.relative_to(ROOT).as_posix()}:{number}: {reason}: {url}")
                errors += 1
    if not errors:
        print(f"Checked local links in {len(guides)} Markdown files.")
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
