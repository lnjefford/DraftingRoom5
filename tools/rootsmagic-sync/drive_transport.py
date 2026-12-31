"""
Shared Google Drive / Local Sync Folder Mailbox Transport for DraftingRoom5 PC Worker.

Supports two modes cleanly using Python standard library only:
1. Local Google Drive for Desktop folder (`--sync-dir "G:\\My Drive\\<ArchiveFolder>"`, which automatically uses `<ArchiveFolder>\\ResearchQueue`).
2. Direct Google Drive REST API v3 (using dr5-drive-config.json created by `worker.py setup-drive`,
   targeting the exact same Google Drive folder selected in the Android app).
"""

from __future__ import annotations

import http.server
import json
import os
import secrets
import threading
import time
import urllib.parse
import urllib.request
import uuid
import webbrowser
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

FOLDER_MIME = "application/vnd.google-apps.folder"
SYNC_ROOT_NAME = "ResearchQueue"


class LocalFolderMailbox:
    """Reads requests/ and writes atomic results/ inside a local Google Drive for Desktop folder."""

    def __init__(self, base_dir: Path):
        p = Path(base_dir).expanduser().resolve()
        if p.name.lower() != SYNC_ROOT_NAME.lower() and not (p / "requests").is_dir():
            p = p / SYNC_ROOT_NAME
        self.root = p
        self.requests_dir = self.root / "requests"
        self.results_dir = self.root / "results"
        self.requests_dir.mkdir(parents=True, exist_ok=True)
        self.results_dir.mkdir(parents=True, exist_ok=True)

    def list_requests(self) -> List[Tuple[str, str]]:
        out = []
        for f in sorted(self.requests_dir.glob("req_*.json")):
            out.append((str(f), f.name))
        return out

    def read_request(self, ref_id: str) -> Dict[str, Any]:
        return json.loads(Path(ref_id).read_text(encoding="utf-8"))

    def write_result(self, filename: str, data: bytes) -> str:
        target = self.results_dir / filename
        tmp = self.results_dir / (filename + ".tmp")
        tmp.write_bytes(data)
        os.replace(tmp, target)
        return str(target)


class GoogleDriveApiMailbox:
    """Direct Google Drive REST API v3 client using stdlib urllib (zero pip dependencies)."""

    def __init__(self, config_path: Path):
        self.config_path = Path(config_path).expanduser().resolve()
        self.cfg = json.loads(self.config_path.read_text(encoding="utf-8"))
        self.requests_folder_id: Optional[str] = None
        self.results_folder_id: Optional[str] = None

    def _save_cfg(self) -> None:
        self.config_path.write_text(json.dumps(self.cfg, indent=2), encoding="utf-8")

    def _token(self) -> str:
        now_ms = int(time.time() * 1000)
        tok = self.cfg.get("accessToken") or ""
        exp = int(self.cfg.get("accessTokenExpiresAtMillis") or 0)
        if tok and exp > now_ms + 60_000:
            return tok
        body = urllib.parse.urlencode(
            {
                "grant_type": "refresh_token",
                "client_id": self.cfg["clientId"],
                "client_secret": self.cfg.get("clientSecret", ""),
                "refresh_token": self.cfg["refreshToken"],
            }
        ).encode("utf-8")
        req = urllib.request.Request(
            "https://oauth2.googleapis.com/token",
            data=body,
            headers={"Content-Type": "application/x-www-form-urlencoded"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=20) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        self.cfg["accessToken"] = data["access_token"]
        self.cfg["accessTokenExpiresAtMillis"] = now_ms + int(data.get("expires_in", 3500)) * 1000
        self._save_cfg()
        return self.cfg["accessToken"]

    def _api(self, url: str, method: str = "GET", data: Optional[bytes] = None, content_type: Optional[str] = None) -> bytes:
        headers = {"Authorization": f"Bearer {self._token()}"}
        if content_type:
            headers["Content-Type"] = content_type
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        with urllib.request.urlopen(req, timeout=45) as resp:
            return resp.read()

    def _find_or_create_folder(self, name: str, parent_id: Optional[str]) -> str:
        escaped = name.replace("'", "\\'")
        q = f"mimeType = '{FOLDER_MIME}' and trashed = false and name = '{escaped}'"
        if parent_id:
            q += f" and '{parent_id}' in parents"
        url = "https://www.googleapis.com/drive/v3/files?" + urllib.parse.urlencode({"q": q, "fields": "files(id,name)", "pageSize": "5"})
        res = json.loads(self._api(url).decode("utf-8"))
        files = res.get("files") or []
        if files:
            return files[0]["id"]
        meta: Dict[str, Any] = {"name": name, "mimeType": FOLDER_MIME}
        if parent_id:
            meta["parents"] = [parent_id]
        created = json.loads(
            self._api(
                "https://www.googleapis.com/drive/v3/files?fields=id",
                method="POST",
                data=json.dumps(meta).encode("utf-8"),
                content_type="application/json; charset=UTF-8",
            ).decode("utf-8")
        )
        return created["id"]

    def ensure_ready(self) -> None:
        parent_id = (self.cfg.get("folderId") or "").strip() or None
        folder_name = (self.cfg.get("folderName") or "").strip()
        if not parent_id and folder_name:
            parent_id = self._find_or_create_folder(folder_name, None)
            self.cfg["folderId"] = parent_id
            self._save_cfg()
        sync_root = self._find_or_create_folder(SYNC_ROOT_NAME, parent_id)
        self.requests_folder_id = self._find_or_create_folder("requests", sync_root)
        self.results_folder_id = self._find_or_create_folder("results", sync_root)

    def list_requests(self) -> List[Tuple[str, str]]:
        if not self.requests_folder_id:
            self.ensure_ready()
        q = f"'{self.requests_folder_id}' in parents and trashed = false and mimeType != '{FOLDER_MIME}'"
        url = "https://www.googleapis.com/drive/v3/files?" + urllib.parse.urlencode(
            {"q": q, "fields": "files(id,name)", "pageSize": "50", "orderBy": "createdTime"}
        )
        res = json.loads(self._api(url).decode("utf-8"))
        return [
            (f["id"], f["name"])
            for f in (res.get("files") or [])
            if f["name"].startswith("req_") and f["name"].endswith(".json")
        ]

    def read_request(self, ref_id: str) -> Dict[str, Any]:
        raw = self._api(f"https://www.googleapis.com/drive/v3/files/{urllib.parse.quote(ref_id)}?alt=media")
        return json.loads(raw.decode("utf-8"))

    def write_result(self, filename: str, data: bytes) -> str:
        if not self.results_folder_id:
            self.ensure_ready()
        boundary = f"dr5_{uuid.uuid4().hex}"
        meta = json.dumps({"name": filename, "parents": [self.results_folder_id]}).encode("utf-8")
        mime = "application/zip" if filename.endswith(".zip") else "application/json"
        body = (
            f"--{boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".encode("utf-8")
            + meta
            + f"\r\n--{boundary}\r\nContent-Type: {mime}\r\n\r\n".encode("utf-8")
            + data
            + f"\r\n--{boundary}--\r\n".encode("utf-8")
        )
        resp = json.loads(
            self._api(
                "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id",
                method="POST",
                data=body,
                content_type=f"multipart/related; boundary={boundary}",
            ).decode("utf-8")
        )
        return resp["id"]


def run_interactive_drive_setup(
    client_id: str,
    client_secret: str,
    folder_id: str,
    folder_name: str,
    output_config_path: Path,
) -> Path:
    """Runs loopback browser OAuth flow and writes `dr5-drive-config.json` usable by both PC and Android."""
    state = secrets.token_urlsafe(16)
    auth_result: Dict[str, Optional[str]] = {"code": None, "error": None}
    done_event = threading.Event()

    class CallbackHandler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            parsed = urllib.parse.urlparse(self.path)
            qs = urllib.parse.parse_qs(parsed.query)
            if qs.get("state", [None])[0] != state:
                auth_result["error"] = "State mismatch"
            elif "error" in qs:
                auth_result["error"] = qs["error"][0]
            else:
                auth_result["code"] = qs.get("code", [None])[0]
            self.send_response(200)
            self.send_header("Content-Type", "text/html")
            self.end_headers()
            self.wfile.write(b"<h2>DraftingRoom5 Google Drive connected. You may close this tab.</h2>")
            done_event.set()

        def log_message(self, format, *args):
            return

    server = http.server.HTTPServer(("127.0.0.1", 0), CallbackHandler)
    port = server.server_address[1]
    redirect_uri = f"http://127.0.0.1:{port}/callback"
    t = threading.Thread(target=server.serve_forever, daemon=True)
    t.start()

    auth_url = "https://accounts.google.com/o/oauth2/v2/auth?" + urllib.parse.urlencode(
        {
            "client_id": client_id,
            "redirect_uri": redirect_uri,
            "response_type": "code",
            "scope": "https://www.googleapis.com/auth/drive",
            "access_type": "offline",
            "prompt": "consent",
            "state": state,
        }
    )
    print(f"Opening browser for Google Drive authorization...\n{auth_url}")
    webbrowser.open(auth_url)
    done_event.wait(timeout=180)
    server.shutdown()

    if auth_result["error"] or not auth_result["code"]:
        raise RuntimeError(f"Google OAuth failed: {auth_result['error'] or 'timed out'}")

    token_body = urllib.parse.urlencode(
        {
            "code": auth_result["code"],
            "client_id": client_id,
            "client_secret": client_secret,
            "redirect_uri": redirect_uri,
            "grant_type": "authorization_code",
        }
    ).encode("utf-8")
    req = urllib.request.Request(
        "https://oauth2.googleapis.com/token",
        data=token_body,
        headers={"Content-Type": "application/x-www-form-urlencoded"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        tok = json.loads(resp.read().decode("utf-8"))

    # Clean folder ID if user pasted a full Drive folder URL
    clean_folder_id = folder_id.strip()
    if "/folders/" in clean_folder_id:
        clean_folder_id = clean_folder_id.split("/folders/")[1].split("?")[0].split("/")[0]

    cfg = {
        "clientId": client_id.strip(),
        "clientSecret": client_secret.strip(),
        "refreshToken": tok.get("refresh_token", ""),
        "accessToken": tok.get("access_token", ""),
        "accessTokenExpiresAtMillis": int(time.time() * 1000) + int(tok.get("expires_in", 3500)) * 1000,
        "folderId": clean_folder_id,
        "folderName": folder_name.strip(),
    }
    output_config_path.parent.mkdir(parents=True, exist_ok=True)
    output_config_path.write_text(json.dumps(cfg, indent=2), encoding="utf-8")
    return output_config_path
