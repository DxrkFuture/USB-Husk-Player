#!/usr/bin/env python3
"""Send a GitHub release/beta notification and APK files to a Telegram channel."""

from __future__ import annotations

import argparse
import hashlib
import html
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

MAX_URL_FILE_BYTES = 20 * 1024 * 1024
MAX_BOT_UPLOAD_BYTES = 50 * 1024 * 1024
MAX_MULTIPART_GROUP_BYTES = 48 * 1024 * 1024
MAX_MEDIA_GROUP_ITEMS = 10


def compute_sha256(file_path: Path) -> str:
    digest = hashlib.sha256()
    with file_path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def collect_apks(apk_dir: Path) -> list[Path]:
    if not apk_dir.is_dir():
        return []
    apks = sorted(apk_dir.glob("*.apk"))
    # Put universal APK first so it leads the album/attachment list.
    apks.sort(key=lambda p: (0 if "universal" in p.name.lower() else 1, p.name.lower()))
    return apks


def select_universal_apk(apks: list[Path]) -> Path | None:
    for apk in apks:
        if "universal" in apk.name.lower():
            return apk
    return None


def format_message(
    *,
    repo_url: str,
    version: str,
    tag: str,
    release_type: str,
    commit_sha: str,
    prev_ref: str,
    apk_sha256: str,
    sha256_len: int,
) -> str:
    hashtag = "#beta" if release_type == "beta" else "#release"
    short_commit = commit_sha[:7]
    commit_url = f"{repo_url}/commit/{urllib.parse.quote(commit_sha)}"
    release_url = f"{repo_url}/releases/tag/{urllib.parse.quote(tag)}"

    lines = [
        f"<b>USB Husk Player v{html.escape(version)}</b>",
        hashtag,
        "",
        f'Коммит: <a href="{html.escape(commit_url, quote=True)}"><code>{html.escape(short_commit)}</code></a>',
    ]

    if apk_sha256:
        short_hash = apk_sha256[:sha256_len] if sha256_len > 0 else apk_sha256
        lines.append(f"sha 256: <code>{html.escape(short_hash)}</code>")

    if prev_ref:
        prev_label = (
            prev_ref[:7]
            if len(prev_ref) == 40 and all(c in "0123456789abcdefABCDEF" for c in prev_ref)
            else prev_ref
        )
        compare_url = f"{repo_url}/compare/{urllib.parse.quote(prev_ref)}...{urllib.parse.quote(tag)}"
        compare_label = f"{prev_label}...{tag}"
        lines.append(
            f'Пуш: <a href="{html.escape(compare_url, quote=True)}">{html.escape(compare_label)}</a>'
        )
    else:
        lines.append(
            f'Пуш: <a href="{html.escape(commit_url, quote=True)}">{html.escape(short_commit)}</a>'
        )

    lines.append(
        f'Релиз: <a href="{html.escape(release_url, quote=True)}">{html.escape(tag)}</a>'
    )
    return "\n".join(lines)


def _post_json(bot_token: str, method: str, payload: dict, timeout: int = 30) -> dict:
    url = f"https://api.telegram.org/bot{bot_token}/{method}"
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    return _execute_telegram_request(req, method, timeout=timeout)


def build_multipart_body(
    fields: dict[str, str],
    files: list[tuple[str, Path]],
) -> tuple[bytes, str]:
    boundary = f"----TelegramBoundary{uuid.uuid4().hex}"
    body = bytearray()
    crlf = b"\r\n"

    for name, value in fields.items():
        body.extend(f"--{boundary}".encode("ascii") + crlf)
        body.extend(f'Content-Disposition: form-data; name="{name}"'.encode("utf-8") + crlf)
        body.extend(crlf)
        body.extend(value.encode("utf-8") + crlf)

    for field_name, file_path in files:
        safe_name = file_path.name.replace('"', "_")
        body.extend(f"--{boundary}".encode("ascii") + crlf)
        body.extend(
            f'Content-Disposition: form-data; name="{field_name}"; filename="{safe_name}"'.encode("utf-8")
            + crlf
        )
        body.extend(b"Content-Type: application/vnd.android.package-archive" + crlf)
        body.extend(crlf)
        body.extend(file_path.read_bytes() + crlf)

    body.extend(f"--{boundary}--".encode("ascii") + crlf)
    content_type = f"multipart/form-data; boundary={boundary}"
    return bytes(body), content_type


def _post_multipart(
    bot_token: str,
    method: str,
    fields: dict[str, str],
    files: list[tuple[str, Path]],
    timeout: int = 120,
) -> dict:
    url = f"https://api.telegram.org/bot{bot_token}/{method}"
    body, content_type = build_multipart_body(fields, files)
    req = urllib.request.Request(
        url,
        data=body,
        headers={"Content-Type": content_type, "Content-Length": str(len(body))},
        method="POST",
    )
    return _execute_telegram_request(req, method, timeout=timeout)


def _execute_telegram_request(req: urllib.request.Request, method: str, timeout: int) -> dict:
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
    except urllib.error.HTTPError as exc:
        err_body = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"Telegram {method} HTTP {exc.code}: {err_body}") from None
    except urllib.error.URLError as exc:
        raise RuntimeError(f"Telegram {method} network error: {exc.reason}") from None

    parsed = json.loads(raw)
    if not parsed.get("ok"):
        raise RuntimeError(f"Telegram {method} rejected request: {parsed}")
    return parsed


def send_text_message(
    bot_token: str,
    chat_id: str,
    text: str,
) -> int:
    resp = _post_json(
        bot_token,
        "sendMessage",
        {
            "chat_id": chat_id,
            "text": text,
            "parse_mode": "HTML",
            "link_preview_options": {"is_disabled": True},
        },
    )
    return int(resp["result"]["message_id"])


def send_single_document(
    bot_token: str,
    chat_id: str,
    apk: Path,
    caption: str | None = None,
    reply_to_message_id: int | None = None,
) -> None:
    fields: dict[str, str] = {"chat_id": chat_id}
    if caption is not None:
        fields["caption"] = caption
        fields["parse_mode"] = "HTML"
    if reply_to_message_id is not None:
        fields["reply_parameters"] = json.dumps({"message_id": reply_to_message_id})

    _post_multipart(bot_token, "sendDocument", fields, [("document", apk)])


def send_media_group_by_url(
    bot_token: str,
    chat_id: str,
    apks: list[Path],
    repo_url: str,
    tag: str,
    caption: str,
) -> None:
    encoded_tag = urllib.parse.quote(tag)
    media = []
    for idx, apk in enumerate(apks):
        asset_url = f"{repo_url}/releases/download/{encoded_tag}/{urllib.parse.quote(apk.name)}"
        item: dict[str, str] = {"type": "document", "media": asset_url}
        if idx == 0:
            item["caption"] = caption
            item["parse_mode"] = "HTML"
        media.append(item)

    _post_json(
        bot_token,
        "sendMediaGroup",
        {"chat_id": chat_id, "media": media},
        timeout=120,
    )


def send_media_group_multipart(
    bot_token: str,
    chat_id: str,
    apks: list[Path],
    caption: str,
) -> None:
    media = []
    files: list[tuple[str, Path]] = []
    for idx, apk in enumerate(apks):
        attach_key = f"file{idx}"
        item: dict[str, str] = {"type": "document", "media": f"attach://{attach_key}"}
        if idx == 0:
            item["caption"] = caption
            item["parse_mode"] = "HTML"
        media.append(item)
        files.append((attach_key, apk))

    _post_multipart(
        bot_token,
        "sendMediaGroup",
        {"chat_id": chat_id, "media": json.dumps(media)},
        files,
        timeout=180,
    )


def deliver_release_to_telegram(
    *,
    bot_token: str,
    chat_id: str,
    text: str,
    apks: list[Path],
    repo_url: str,
    tag: str,
) -> None:
    uploadable = [apk for apk in apks if apk.stat().st_size <= MAX_BOT_UPLOAD_BYTES]
    oversized = [apk for apk in apks if apk.stat().st_size > MAX_BOT_UPLOAD_BYTES]
    for apk in oversized:
        size_mb = apk.stat().st_size / (1024 * 1024)
        print(f"::warning::Skipping {apk.name} ({size_mb:.1f} MB > 50 MB Telegram Bot API limit).")

    if not uploadable:
        send_text_message(bot_token, chat_id, text)
        return

    if len(uploadable) == 1:
        send_single_document(bot_token, chat_id, uploadable[0], caption=text)
        return

    if len(uploadable) <= MAX_MEDIA_GROUP_ITEMS:
        all_under_url_limit = all(apk.stat().st_size <= MAX_URL_FILE_BYTES for apk in uploadable)
        if all_under_url_limit:
            try:
                send_media_group_by_url(bot_token, chat_id, uploadable, repo_url, tag, text)
                return
            except RuntimeError as exc:
                print(f"sendMediaGroup by GitHub URL failed ({exc}); falling back to direct upload.")

        total_bytes = sum(apk.stat().st_size for apk in uploadable)
        if total_bytes <= MAX_MULTIPART_GROUP_BYTES:
            try:
                send_media_group_multipart(bot_token, chat_id, uploadable, text)
                return
            except RuntimeError as exc:
                print(f"sendMediaGroup multipart failed ({exc}); falling back to individual uploads.")

    # Fallback: send announcement first, then reply with each APK individually so each stays <= 50 MB.
    msg_id = send_text_message(bot_token, chat_id, text)
    for apk in uploadable:
        send_single_document(bot_token, chat_id, apk, reply_to_message_id=msg_id)


def main() -> int:
    parser = argparse.ArgumentParser(description="Send release notification and APKs to Telegram")
    parser.add_argument("--repo", required=True, help="owner/repo (e.g. DxrkFuture/USB-Husk-Player)")
    parser.add_argument("--server-url", default="https://github.com")
    parser.add_argument("--version", required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--release-type", choices=("release", "beta"), required=True)
    parser.add_argument("--commit-sha", required=True)
    parser.add_argument("--prev-ref", default="")
    parser.add_argument("--apk-dir", default="")
    parser.add_argument("--sha256-len", type=int, default=16)
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    repo_url = f"{args.server_url.rstrip('/')}/{args.repo.strip('/')}"
    apks = collect_apks(Path(args.apk_dir)) if args.apk_dir else []
    universal_apk = select_universal_apk(apks)
    apk_sha256 = compute_sha256(universal_apk) if universal_apk else ""

    text = format_message(
        repo_url=repo_url,
        version=args.version,
        tag=args.tag,
        release_type=args.release_type,
        commit_sha=args.commit_sha,
        prev_ref=args.prev_ref.strip(),
        apk_sha256=apk_sha256,
        sha256_len=args.sha256_len,
    )

    if args.dry_run:
        print(text)
        print(f"--- Universal APK: {universal_apk.name if universal_apk else 'none'} ---")
        print(f"--- APKs to attach ({len(apks)}): {[p.name for p in apks]} ---")
        return 0

    bot_token = os.environ.get("TELEGRAM_BOT_TOKEN", "").strip()
    chat_id = os.environ.get("TELEGRAM_CHAT_ID", "").strip()
    if not bot_token or not chat_id:
        print("::warning::TELEGRAM_BOT_TOKEN or TELEGRAM_CHAT_ID is not set — skipping Telegram notification.")
        return 0

    deliver_release_to_telegram(
        bot_token=bot_token,
        chat_id=chat_id,
        text=text,
        apks=apks,
        repo_url=repo_url,
        tag=args.tag,
    )
    print(f"Sent Telegram notification for {args.tag} ({args.release_type}) with {len(apks)} APK(s).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
