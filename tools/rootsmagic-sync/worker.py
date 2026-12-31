#!/usr/bin/env python3
"""
DraftingRoom5 PC RootsMagic Bridge & Async Mailbox Worker CLI.

Strictly handles RootsMagic `.rmtree` (Ancestry TreeShare + FamilySearch certified sync,
external IDs, citations, and SHA-256 deduplicated local media) without duplicating the
WikiTree / Library of Congress / Wikipedia / Internet Archive / Gemini research already
performed on the phone.

Commands:
  setup-drive   Authorize Direct Google Drive API once (optional; not needed if using Google Drive for Desktop).
  run-once      Process all pending `ResearchQueue/requests/req_*.json` batches against `.rmtree` and write `.dr5res.zip` to `results/`.
  watch         Continuously poll `ResearchQueue/requests/` for auto-queued batches from DraftingRoom5 and drop results back.
  bulk-sync     Export a complete non-destructive RootsMagic `.dr5sync.zip` delta bundle into `results/` or a local file.
"""

from __future__ import annotations

import argparse
import io
import json
import subprocess
import sys
import time
import zipfile
from pathlib import Path
from typing import Any, Dict, Optional, Set, Tuple

from drive_transport import GoogleDriveApiMailbox, LocalFolderMailbox, run_interactive_drive_setup
from rm_bridge import build_bulk_sync_zip, research_batch_in_rootsmagic


def pack_result_zip_bytes(result_obj: Dict[str, Any], media_pack: Dict[str, Tuple[str, bytes]]) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("result.json", json.dumps(result_obj, ensure_ascii=False, indent=2))
        for _sha, (fname, data) in media_pack.items():
            zf.writestr(f"media/{fname}", data)
    return buf.getvalue()


def _build_mailbox(args: argparse.Namespace):
    if getattr(args, "sync_dir", None):
        return LocalFolderMailbox(Path(args.sync_dir))
    cfg_path = Path(getattr(args, "drive_config", None) or "dr5-drive-config.json")
    if not cfg_path.is_file():
        raise FileNotFoundError(
            f"Drive config not found at {cfg_path}. Pass --sync-dir <ArchiveFolderPath> (Google Drive for Desktop) "
            f"or run `python worker.py setup-drive` first."
        )
    mb = GoogleDriveApiMailbox(cfg_path)
    mb.ensure_ready()
    return mb


def process_pending_requests(
    mailbox: Any,
    rmtree_path: Path,
    media_dir: Optional[Path],
    processed_batches: Set[str],
) -> int:
    requests = mailbox.list_requests()
    count = 0
    for ref_id, name in requests:
        batch_key = name.removeprefix("req_").removesuffix(".json")
        if batch_key in processed_batches:
            continue
        print(f"[DraftingRoom5 RootsMagic] Picking up {name}...")
        req_payload = mailbox.read_request(ref_id)
        batch_id = req_payload.get("batchId") or batch_key
        result_obj, media_pack = research_batch_in_rootsmagic(
            request_payload=req_payload,
            rmtree_path=rmtree_path,
            media_dir=media_dir,
        )
        zip_bytes = pack_result_zip_bytes(result_obj, media_pack)
        out_name = f"res_{batch_id}.dr5res.zip"
        mailbox.write_result(out_name, zip_bytes)
        processed_batches.add(batch_key)
        count += 1
        print(
            f"[DraftingRoom5 RootsMagic] Wrote {out_name}: {len(result_obj['findings'])} finding(s), "
            f"{len(media_pack)} deduplicated image(s)."
        )
    return count


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(
        description="DraftingRoom5 PC RootsMagic Bridge (Ancestry TreeShare & FamilySearch sync)"
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_setup = sub.add_parser("setup-drive", help="Optional interactive Direct Google Drive OAuth setup")
    p_setup.add_argument("--client-id", required=True, help="Google Cloud OAuth Desktop Client ID")
    p_setup.add_argument("--client-secret", default="", help="Google Cloud OAuth Client Secret")
    p_setup.add_argument("--folder-id", default="", help="Google Drive Folder ID or URL (same Archive folder selected in app)")
    p_setup.add_argument("--folder-name", default="", help="Google Drive Folder Name (if Folder ID is omitted)")
    p_setup.add_argument("--output", default="dr5-drive-config.json", help="Output path for config JSON")

    for cmd in ("run-once", "watch"):
        p = sub.add_parser(cmd, help="Process RootsMagic lookup batches from ResearchQueue/requests/ -> results/")
        p.add_argument("--rmtree", required=True, help="Path to RootsMagic .rmtree file (safely copied to temp before read)")
        p.add_argument("--media-dir", help="Path to RootsMagic local media folder")
        p.add_argument("--sync-dir", help="Path to your Google Drive for Desktop Archive folder (recommended)")
        p.add_argument("--drive-config", default="dr5-drive-config.json", help="Path to dr5-drive-config.json (Direct Drive API)")
        if cmd == "watch":
            p.add_argument("--interval", type=int, default=60, help="Polling interval in seconds (default: 60)")

    p_bulk = sub.add_parser("bulk-sync", help="Export full non-destructive RootsMagic .dr5sync.zip delta bundle")
    p_bulk.add_argument("--rmtree", required=True, help="Path to RootsMagic .rmtree file")
    p_bulk.add_argument("--media-dir", help="Path to RootsMagic local media folder")
    p_bulk.add_argument("--output", default="rootsmagic-sync.dr5sync.zip", help="Output .dr5sync.zip path")
    p_bulk.add_argument("--sync-dir", help="Also copy directly into <ArchiveFolder>/ResearchQueue/results/")
    p_bulk.add_argument("--drive-config", help="Also upload directly into Google Drive ResearchQueue/results/")
    p_bulk.add_argument("--adb-push", action="store_true", help="Push bundle to Android /sdcard/Download/ via adb")

    args = parser.parse_args(argv)

    if args.command == "setup-drive":
        out = run_interactive_drive_setup(
            client_id=args.client_id,
            client_secret=args.client_secret,
            folder_id=args.folder_id,
            folder_name=args.folder_name,
            output_config_path=Path(args.output),
        )
        print(f"Saved {out}. Copy this file to your phone and tap 'Connect Direct Drive (JSON)' in Genealogy -> Settings.")
        return 0

    if args.command == "bulk-sync":
        out_path = Path(args.output).expanduser().resolve()
        stats = build_bulk_sync_zip(
            rmtree_path=Path(args.rmtree),
            output_zip_path=out_path,
            media_dir=Path(args.media_dir) if args.media_dir else None,
        )
        print(f"Built {out_path}: {stats}")
        if args.sync_dir or args.drive_config:
            mb = _build_mailbox(args)
            mb.write_result(f"sync_{int(time.time())}.dr5sync.zip", out_path.read_bytes())
            print("Uploaded bulk sync bundle into ResearchQueue/results/.")
        if args.adb_push:
            subprocess.run(["adb", "push", str(out_path), f"/sdcard/Download/{out_path.name}"], check=True)
            print(f"Pushed to Android /sdcard/Download/{out_path.name}.")
        return 0

    mailbox = _build_mailbox(args)
    rmtree = Path(args.rmtree)
    media_dir = Path(args.media_dir) if args.media_dir else None
    processed: Set[str] = set()

    if args.command == "run-once":
        n = process_pending_requests(mailbox, rmtree, media_dir, processed)
        print(f"Done. Processed {n} request batch(es).")
        return 0

    print(f"[DraftingRoom5 RootsMagic] Watching ResearchQueue every {args.interval}s (Ctrl+C to stop)...")
    try:
        while True:
            try:
                process_pending_requests(mailbox, rmtree, media_dir, processed)
            except Exception as err:
                print(f"[DraftingRoom5 RootsMagic] Poll warning: {err}", file=sys.stderr)
            time.sleep(max(10, args.interval))
    except KeyboardInterrupt:
        print("\nStopped.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
