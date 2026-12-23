#!/usr/bin/env python3
"""Extract release version, tag, channel, and markdown notes from CHANGELOG.md."""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

SECTION_RE = re.compile(r"^##\s+\[([^\]]+)\](.*)$")
VERSION_RE = re.compile(r"^v?(\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?)$")


def normalize_tag_to_version(raw: str) -> str:
    s = raw.strip()
    for prefix in ("release-v", "release-", "beta-v", "beta-", "v"):
        if s.startswith(prefix):
            return s[len(prefix):]
    return s


def is_beta_release(version: str, ref_tag: str) -> bool:
    tag_lower = ref_tag.strip().lower()
    ver_lower = version.strip().lower()
    return tag_lower.startswith("beta-") or "beta" in ver_lower


def parse_sections(text: str) -> list[tuple[str, str]]:
    """Return ordered list of (section_key, body_markdown) excluding Unreleased."""
    sections: list[tuple[str, list[str]]] = []
    current_key: str | None = None
    current_lines: list[str] = []

    for line in text.splitlines():
        m = SECTION_RE.match(line.strip())
        if m:
            if current_key is not None:
                sections.append((current_key, current_lines))
            current_key = m.group(1).strip()
            current_lines = []
        elif current_key is not None:
            current_lines.append(line)

    if current_key is not None:
        sections.append((current_key, current_lines))

    result: list[tuple[str, str]] = []
    for key, lines in sections:
        if key.lower() == "unreleased":
            continue
        vm = VERSION_RE.match(key)
        if not vm:
            continue
        version = vm.group(1)
        body = "\n".join(lines).strip()
        if body:
            result.append((version, body))
    return result


def find_matching_section(
    sections: list[tuple[str, str]],
    target_version: str,
    ref_tag: str,
) -> tuple[str, str] | None:
    candidates = [target_version]
    if ref_tag.strip().lower().startswith("beta-"):
        if not target_version.lower().endswith("-beta"):
            candidates.append(f"{target_version}-beta")
        else:
            candidates.append(target_version[:-5])

    for candidate in candidates:
        for version, body in sections:
            if version == candidate:
                return (version, body)
    return None


def main() -> int:
    parser = argparse.ArgumentParser(description="Extract latest or matching release from CHANGELOG.md")
    parser.add_argument("--changelog", default="CHANGELOG.md")
    parser.add_argument("--ref-tag", default="", help="Optional git tag/version to match (e.g. release-v1.2.1 or beta-v1.2.2)")
    parser.add_argument("--out-notes", required=True, help="Path to write extracted release body markdown")
    parser.add_argument("--github-output", default="", help="Optional GITHUB_OUTPUT file to populate")
    args = parser.parse_args()

    changelog_path = Path(args.changelog)
    if not changelog_path.is_file():
        print(f"Changelog not found: {changelog_path}", file=sys.stderr)
        return 1

    sections = parse_sections(changelog_path.read_text(encoding="utf-8"))
    if not sections:
        print("No released version sections found in CHANGELOG.md", file=sys.stderr)
        return 1

    ref_tag = args.ref_tag.strip()
    target_version = normalize_tag_to_version(ref_tag) if ref_tag else ""
    selected: tuple[str, str] | None = None
    if target_version:
        selected = find_matching_section(sections, target_version, ref_tag)
        if selected is None:
            print(
                f"Warning: section [{target_version}] not found in {changelog_path}, falling back to latest [{sections[0][0]}]",
                file=sys.stderr,
            )
            selected = sections[0]
    else:
        selected = sections[0]

    version, body = selected
    beta = is_beta_release(version, ref_tag)
    if ref_tag:
        tag = ref_tag
    else:
        prefix = "beta-v" if beta else "release-v"
        tag = f"{prefix}{version}"

    release_type = "beta" if beta else "release"

    notes_path = Path(args.out_notes)
    notes_path.parent.mkdir(parents=True, exist_ok=True)
    notes_path.write_text(body + "\n", encoding="utf-8")

    if args.github_output:
        with open(args.github_output, "a", encoding="utf-8") as gh_out:
            gh_out.write(f"version={version}\n")
            gh_out.write(f"tag={tag}\n")
            gh_out.write(f"is_beta={'true' if beta else 'false'}\n")
            gh_out.write(f"release_type={release_type}\n")

    print(f"Extracted version={version}, tag={tag}, release_type={release_type}, bytes={len(body.encode('utf-8'))}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
