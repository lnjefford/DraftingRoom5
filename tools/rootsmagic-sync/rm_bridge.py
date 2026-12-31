"""
Safe, read-only RootsMagic (.rmtree) SQLite bridge for DraftingRoom5.

Guardrails:
- Always copies the .rmtree database (plus -wal/-shm if present) to a temp path before reading
  so RootsMagic never experiences locks or corruption.
- Registers the custom `RMNOCASE` SQLite collation required by RootsMagic indexes before querying.
- Deduplicates local media via SHA-256 and skips hashes already known to the phone.
- Supports RootsMagic 7, 8, 9, and 10 schemas via PRAGMA table introspection.
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import sqlite3
import tempfile
import time
import zipfile
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Set, Tuple

FS_PID_RE = re.compile(r"\b([A-Z0-9]{4}-[A-Z0-9]{3})\b")
YEAR_RE = re.compile(r"\b(1\d{3}|20\d{2})\b")

FACT_TYPE_TO_TAG = {
    "birth": "BIRT",
    "christening": "CHR",
    "death": "DEAT",
    "burial": "BURI",
    "residence": "RESI",
    "census": "CENS",
    "marriage": "MARR",
    "divorce": "DIV",
    "occupation": "OCCU",
    "education": "EDUC",
    "immigration": "IMMI",
    "emigration": "EMIG",
    "naturalization": "NATU",
}


def rmnocase_collation(a: str, b: str) -> int:
    la = (a or "").lower()
    lb = (b or "").lower()
    if la < lb:
        return -1
    if la > lb:
        return 1
    return 0


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def parse_rm_date(raw: Optional[str]) -> str:
    """Converts RootsMagic encoded dates (e.g. D.+19180614..+00000000..) or plain strings to readable GEDCOM dates."""
    if not raw:
        return ""
    s = str(raw).strip()
    if not s or s == ".":
        return ""
    # RootsMagic internal encoded date: starts with 'D' followed by qualifier and +YYYYMMDD
    if len(s) >= 12 and s[0] in ("D", "R", "Q", "S", "B", "A", "E", "C", "O") and s[1] == ".":
        m = re.search(r"[+-](\d{4})(\d{2})(\d{2})", s)
        if m:
            year, month, day = int(m.group(1)), int(m.group(2)), int(m.group(3))
            if year == 0:
                return ""
            months = ["", "JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"]
            qual = ""
            if s[0] == "A":
                qual = "AFT "
            elif s[0] == "B":
                qual = "BEF "
            elif s[0] in ("C", "E"):
                qual = "ABT "
            if 1 <= month <= 12 and 1 <= day <= 31:
                return f"{qual}{day} {months[month]} {year}"
            if 1 <= month <= 12:
                return f"{qual}{months[month]} {year}"
            return f"{qual}{year}"
    if s.startswith("T"):
        return s[1:].strip()
    return s


def extract_year(date_str: str) -> Optional[int]:
    m = YEAR_RE.search(date_str or "")
    return int(m.group(1)) if m else None


def is_valid_image_bytes(data: bytes) -> bool:
    if not data or len(data) < 12 or len(data) > 12 * 1024 * 1024:
        return False
    # JPEG, PNG, or WEBP magic bytes
    return (
        data.startswith(b"\xff\xd8\xff")
        or data.startswith(b"\x89PNG\r\n\x1a\n")
        or (data.startswith(b"RIFF") and data[8:12] == b"WEBP")
    )


class RootsMagicBridge:
    """Context-managed read-only accessor over a temp-copied RootsMagic .rmtree database."""

    def __init__(self, rmtree_path: Path, media_dir: Optional[Path] = None):
        self.source_path = Path(rmtree_path).expanduser().resolve()
        self.media_dir = Path(media_dir).expanduser().resolve() if media_dir else None
        self._tmp_dir: Optional[tempfile.TemporaryDirectory] = None
        self.conn: Optional[sqlite3.Connection] = None
        self._tables: Set[str] = set()
        self._columns: Dict[str, Set[str]] = {}
        self._media_index: Dict[str, Path] = {}

    def __enter__(self) -> "RootsMagicBridge":
        if not self.source_path.is_file():
            raise FileNotFoundError(f"RootsMagic database not found: {self.source_path}")
        self._tmp_dir = tempfile.TemporaryDirectory(prefix="dr5_rm_")
        tmp_db = Path(self._tmp_dir.name) / self.source_path.name
        shutil.copy2(self.source_path, tmp_db)
        for suffix in ("-wal", "-shm"):
            side = Path(str(self.source_path) + suffix)
            if side.is_file():
                shutil.copy2(side, Path(str(tmp_db) + suffix))

        self.conn = sqlite3.connect(f"file:{tmp_db}?mode=ro", uri=True)
        self.conn.row_factory = sqlite3.Row
        self.conn.create_collation("RMNOCASE", rmnocase_collation)

        cur = self.conn.execute("SELECT name FROM sqlite_master WHERE type='table'")
        self._tables = {row[0] for row in cur.fetchall()}
        for t in self._tables:
            cols = self.conn.execute(f"PRAGMA table_info({t})").fetchall()
            self._columns[t] = {c[1] for c in cols}

        if self.media_dir and self.media_dir.is_dir():
            for root, _, files in os.walk(self.media_dir):
                for fn in files:
                    self._media_index.setdefault(fn.lower(), Path(root) / fn)
        return self

    def __exit__(self, exc_type, exc_val, exc_tb) -> None:
        if self.conn is not None:
            self.conn.close()
            self.conn = None
        if self._tmp_dir is not None:
            self._tmp_dir.cleanup()
            self._tmp_dir = None

    def _has(self, table: str, col: Optional[str] = None) -> bool:
        if table not in self._tables:
            return False
        return True if col is None else (col in self._columns.get(table, set()))

    def _resolve_media_file(self, media_path: str, media_file: str) -> Optional[Path]:
        candidates: List[Path] = []
        raw_path = (media_path or "").strip()
        raw_file = (media_file or "").strip()
        if raw_path and raw_file:
            cleaned = raw_path.replace("*\\", "").replace("*/", "").replace("?", "")
            if self.media_dir and (raw_path.startswith("*") or raw_path.startswith("?")):
                candidates.append(self.media_dir / cleaned / raw_file)
            candidates.append(Path(cleaned) / raw_file)
        if raw_file:
            candidates.append(Path(raw_file))
            if self.media_dir:
                candidates.append(self.media_dir / raw_file)
                hit = self._media_index.get(Path(raw_file).name.lower())
                if hit:
                    candidates.append(hit)
        for c in candidates:
            if c.is_file():
                return c
        return None

    def _load_places(self) -> Dict[int, str]:
        if not self._has("PlaceTable", "PlaceID"):
            return {}
        col = "Name" if self._has("PlaceTable", "Name") else "Normalized"
        if not self._has("PlaceTable", col):
            return {}
        return {
            int(r["PlaceID"]): (r[col] or "").strip()
            for r in self.conn.execute(f"SELECT PlaceID, {col} FROM PlaceTable")
        }

    def _load_fact_types(self) -> Dict[int, Tuple[str, str]]:
        if not self._has("FactTypeTable", "FactTypeID"):
            return {}
        has_ged = self._has("FactTypeTable", "GedcomTag")
        sql = "SELECT FactTypeID, Name" + (", GedcomTag" if has_ged else "") + " FROM FactTypeTable"
        out: Dict[int, Tuple[str, str]] = {}
        for r in self.conn.execute(sql):
            name = (r["Name"] or "Event").strip()
            ged = (r["GedcomTag"] or "").strip().upper() if has_ged else ""
            if not ged:
                ged = FACT_TYPE_TO_TAG.get(name.lower(), "EVEN")
            out[int(r["FactTypeID"])] = (ged, name)
        return out

    def _load_external_links_by_person(self) -> Dict[int, List[Dict[str, str]]]:
        links: Dict[int, List[Dict[str, str]]] = {}

        def add(pid: int, provider: str, ext_id: str, url: str = "") -> None:
            ext_id = (ext_id or "").strip()
            if not ext_id:
                return
            arr = links.setdefault(pid, [])
            if any(x["provider"] == provider and x["externalId"] == ext_id for x in arr):
                return
            arr.append({"provider": provider, "externalId": ext_id, "url": url})

        # RootsMagic 8/9/10 LinkTable (ExtSystem: 1=FamilySearch, 2=Ancestry)
        if self._has("LinkTable", "rmID") and self._has("LinkTable", "extID"):
            has_sys = self._has("LinkTable", "extSystem")
            has_owner = self._has("LinkTable", "OwnerType")
            sql = "SELECT rmID, extID" + (", extSystem" if has_sys else "") + (", OwnerType" if has_owner else "") + " FROM LinkTable"
            for r in self.conn.execute(sql):
                if has_owner and r["OwnerType"] not in (0, None):
                    continue
                pid = int(r["rmID"])
                ext_id = str(r["extID"] or "").strip()
                sys_code = r["extSystem"] if has_sys else None
                if sys_code == 1 or FS_PID_RE.fullmatch(ext_id.upper()):
                    add(pid, "familysearch", ext_id.upper(), f"https://www.familysearch.org/tree/person/details/{ext_id.upper()}")
                elif sys_code == 2:
                    add(pid, "ancestry", ext_id, "")

        # RootsMagic 7/8/9/10 FamilySearchTable
        if self._has("FamilySearchTable", "PersonID") and self._has("FamilySearchTable", "FSID"):
            for r in self.conn.execute("SELECT PersonID, FSID FROM FamilySearchTable WHERE FSID IS NOT NULL"):
                fsid = str(r["FSID"]).strip().upper()
                if fsid:
                    add(int(r["PersonID"]), "familysearch", fsid, f"https://www.familysearch.org/tree/person/details/{fsid}")

        # RootsMagic LinkAncestryTable (RM 7/8/9/10 TreeShare)
        if self._has("LinkAncestryTable", "rmID") and self._has("LinkAncestryTable", "anID"):
            has_tree = self._has("LinkAncestryTable", "LinkType")
            for r in self.conn.execute("SELECT * FROM LinkAncestryTable"):
                if has_tree and r["LinkType"] not in (0, 1, None):
                    continue
                an_id = str(r["anID"] or "").strip()
                if an_id:
                    add(int(r["rmID"]), "ancestry", an_id, "")

        return links

    def extract_all_records(self) -> Tuple[List[Dict[str, Any]], List[Dict[str, Any]]]:
        """Extracts normalized person and family records from the temp-copied .rmtree database."""
        assert self.conn is not None
        places = self._load_places()
        fact_types = self._load_fact_types()
        ext_links = self._load_external_links_by_person()

        # Primary names by OwnerID
        names_by_person: Dict[int, List[sqlite3.Row]] = {}
        if self._has("NameTable", "OwnerID"):
            order = " ORDER BY IsPrimary DESC, NameID ASC" if self._has("NameTable", "IsPrimary") else ""
            for r in self.conn.execute(f"SELECT * FROM NameTable{order}"):
                names_by_person.setdefault(int(r["OwnerID"]), []).append(r)

        # Events by OwnerID (OwnerType=0 -> person, OwnerType=1 -> family)
        person_events: Dict[int, List[Dict[str, Any]]] = {}
        family_events: Dict[int, List[Dict[str, Any]]] = {}
        if self._has("EventTable", "OwnerID"):
            for r in self.conn.execute("SELECT * FROM EventTable"):
                owner_type = r["OwnerType"] if "OwnerType" in r.keys() else 0
                owner_id = int(r["OwnerID"])
                ft_id = int(r["EventType"]) if "EventType" in r.keys() and r["EventType"] is not None else 0
                tag, label = fact_types.get(ft_id, ("EVEN", "Event"))
                date_str = parse_rm_date(r["Date"] if "Date" in r.keys() else "")
                place_id = r["PlaceID"] if "PlaceID" in r.keys() else None
                place = places.get(int(place_id), "") if place_id else ""
                details = (r["Details"] or "").strip() if "Details" in r.keys() else ""
                note = (r["Note"] or "").strip() if "Note" in r.keys() else ""
                ev_id = r["EventID"] if "EventID" in r.keys() else f"{owner_id}:{tag}:{date_str}"
                ev = {
                    "tag": tag,
                    "label": label,
                    "date": date_str,
                    "place": place,
                    "description": details or note,
                    "externalKey": f"rootsmagic:ev:{ev_id}",
                }
                if owner_type == 1:
                    family_events.setdefault(owner_id, []).append(ev)
                else:
                    person_events.setdefault(owner_id, []).append(ev)

        # Sources & Citations linked to people (OwnerType=0)
        sources_by_id: Dict[int, sqlite3.Row] = {}
        if self._has("SourceTable", "SourceID"):
            for r in self.conn.execute("SELECT * FROM SourceTable"):
                sources_by_id[int(r["SourceID"])] = r

        citations_by_person: Dict[int, List[Dict[str, str]]] = {}
        if self._has("CitationTable", "CitationID") and self._has("CitationLinkTable", "CitationID"):
            cits = {int(r["CitationID"]): r for r in self.conn.execute("SELECT * FROM CitationTable")}
            for link in self.conn.execute("SELECT * FROM CitationLinkTable"):
                if "OwnerType" in link.keys() and link["OwnerType"] != 0:
                    continue
                cid = int(link["CitationID"])
                cit = cits.get(cid)
                if not cit:
                    continue
                src = sources_by_id.get(int(cit["SourceID"])) if "SourceID" in cit.keys() and cit["SourceID"] else None
                title = ""
                if src and "Name" in src.keys() and src["Name"]:
                    title = str(src["Name"]).strip()
                elif "CitationName" in cit.keys() and cit["CitationName"]:
                    title = str(cit["CitationName"]).strip()
                cit_text = ""
                for col in ("Footnote", "ActualText", "Comments"):
                    if col in cit.keys() and cit[col]:
                        cit_text = str(cit[col]).strip()
                        break
                if title or cit_text:
                    citations_by_person.setdefault(int(link["OwnerID"]), []).append(
                        {
                            "title": title or cit_text[:80],
                            "citationText": cit_text or title,
                            "provider": "rootsmagic",
                            "pageDetail": str(cit["CitationName"] or "").strip() if "CitationName" in cit.keys() else "",
                        }
                    )

        # Media linked to people (OwnerType=0)
        media_by_id: Dict[int, sqlite3.Row] = {}
        if self._has("MultimediaTable", "MediaID"):
            for r in self.conn.execute("SELECT * FROM MultimediaTable"):
                media_by_id[int(r["MediaID"])] = r

        media_by_person: Dict[int, List[Dict[str, Any]]] = {}
        if self._has("MediaLinkTable", "MediaID"):
            for link in self.conn.execute("SELECT * FROM MediaLinkTable"):
                if "OwnerType" in link.keys() and link["OwnerType"] != 0:
                    continue
                m = media_by_id.get(int(link["MediaID"]))
                if not m:
                    continue
                m_path = str(m["MediaPath"] or "") if "MediaPath" in m.keys() else ""
                m_file = str(m["MediaFile"] or "") if "MediaFile" in m.keys() else ""
                resolved = self._resolve_media_file(m_path, m_file)
                is_primary = bool(link["IsPrimary"]) if "IsPrimary" in link.keys() else False
                caption = str(m["Caption"] or "").strip() if "Caption" in m.keys() else ""
                desc = str(m["Description"] or "").strip() if "Description" in m.keys() else ""
                media_by_person.setdefault(int(link["OwnerID"]), []).append(
                    {
                        "fileName": Path(m_file).name if m_file else "",
                        "resolvedPath": str(resolved) if resolved else "",
                        "title": caption or (Path(m_file).stem if m_file else "RootsMagic Media"),
                        "note": desc,
                        "isPrimary": is_primary,
                    }
                )

        # People
        people: List[Dict[str, Any]] = []
        sex_map = {0: "M", 1: "F", 2: "U"}
        if self._has("PersonTable", "PersonID"):
            for r in self.conn.execute("SELECT * FROM PersonTable"):
                pid = int(r["PersonID"])
                names = names_by_person.get(pid, [])
                primary_name = names[0] if names else None
                given = str(primary_name["Given"] or "").strip() if primary_name and "Given" in primary_name.keys() else ""
                surname = str(primary_name["Surname"] or "").strip() if primary_name and "Surname" in primary_name.keys() else ""
                suffix = str(primary_name["Suffix"] or "").strip() if primary_name and "Suffix" in primary_name.keys() else ""
                aka = str(primary_name["Nickname"] or "").strip() if primary_name and "Nickname" in primary_name.keys() else ""
                if not aka and len(names) > 1:
                    alt_g = str(names[1]["Given"] or "").strip() if "Given" in names[1].keys() else ""
                    alt_s = str(names[1]["Surname"] or "").strip() if "Surname" in names[1].keys() else ""
                    aka = f"{alt_g} {alt_s}".strip()
                full = " ".join(part for part in (given, surname, suffix) if part) or "Unknown"
                sex = sex_map.get(r["Sex"], "U") if "Sex" in r.keys() else "U"

                evs = person_events.get(pid, [])
                birth = next((e for e in evs if e["tag"] == "BIRT"), None)
                death = next((e for e in evs if e["tag"] == "DEAT"), None)
                burial = next((e for e in evs if e["tag"] == "BURI"), None)

                notes: List[str] = []
                if "Note" in r.keys() and r["Note"]:
                    notes.append(str(r["Note"]).strip())

                people.append(
                    {
                        "type": "person",
                        "externalId": str(pid),
                        "gedcomId": f"@I{pid}@",
                        "fullName": full,
                        "givenName": given,
                        "surname": surname,
                        "suffix": suffix,
                        "aka": aka,
                        "sex": sex,
                        "birthDate": birth["date"] if birth else "",
                        "birthYear": extract_year(birth["date"]) if birth else None,
                        "birthPlace": birth["place"] if birth else "",
                        "deathDate": death["date"] if death else "",
                        "deathYear": extract_year(death["date"]) if death else None,
                        "deathPlace": death["place"] if death else "",
                        "burialDate": burial["date"] if burial else "",
                        "burialPlace": burial["place"] if burial else "",
                        "events": evs,
                        "notes": notes,
                        "externalLinks": ext_links.get(pid, []),
                        "citations": citations_by_person.get(pid, []),
                        "media": media_by_person.get(pid, []),
                    }
                )

        # Families
        children_by_fam: Dict[int, List[str]] = {}
        if self._has("ChildTable", "FamilyID") and self._has("ChildTable", "ChildID"):
            order = " ORDER BY ChildOrder ASC" if self._has("ChildTable", "ChildOrder") else ""
            for r in self.conn.execute(f"SELECT FamilyID, ChildID FROM ChildTable{order}"):
                children_by_fam.setdefault(int(r["FamilyID"]), []).append(str(int(r["ChildID"])))

        families: List[Dict[str, Any]] = []
        if self._has("FamilyTable", "FamilyID"):
            for r in self.conn.execute("SELECT * FROM FamilyTable"):
                fid = int(r["FamilyID"])
                husb = str(int(r["FatherID"])) if "FatherID" in r.keys() and r["FatherID"] else None
                wife = str(int(r["MotherID"])) if "MotherID" in r.keys() and r["MotherID"] else None
                fevs = family_events.get(fid, [])
                marr = next((e for e in fevs if e["tag"] == "MARR"), None)
                div = next((e for e in fevs if e["tag"] == "DIV"), None)
                families.append(
                    {
                        "type": "family",
                        "externalId": str(fid),
                        "husbandExternalId": husb,
                        "wifeExternalId": wife,
                        "childExternalIds": children_by_fam.get(fid, []),
                        "marriageDate": marr["date"] if marr else "",
                        "marriagePlace": marr["place"] if marr else "",
                        "divorced": div is not None,
                        "divorceDate": div["date"] if div else "",
                    }
                )

        return people, families

    def match_candidate(
        self,
        candidate: Dict[str, Any],
        rm_people: List[Dict[str, Any]],
    ) -> Optional[Dict[str, Any]]:
        """Finds the best RootsMagic person matching an incoming DraftingRoom5 research candidate."""
        # 1. Exact external link match (FamilySearch PID / Ancestry ID / RootsMagic RIN)
        cand_links = {(l.get("provider", "").lower(), l.get("externalId", "").strip().upper()) for l in candidate.get("externalLinks", [])}
        for rp in rm_people:
            if ("rootsmagic", rp["externalId"].upper()) in cand_links:
                return rp
            for rl in rp.get("externalLinks", []):
                if (rl["provider"].lower(), rl["externalId"].strip().upper()) in cand_links:
                    return rp

        # 2. High-confidence surname + given name + birth year match
        c_sur = (candidate.get("surname") or "").strip().lower()
        c_giv = (candidate.get("givenName") or "").strip().lower().split(" ")[0] if candidate.get("givenName") else ""
        c_by = candidate.get("birthYear")
        if not c_sur or not c_giv:
            return None

        best: Optional[Tuple[int, Dict[str, Any]]] = None
        for rp in rm_people:
            if rp["surname"].lower() != c_sur:
                continue
            r_giv = rp["givenName"].lower().split(" ")[0] if rp["givenName"] else ""
            if r_giv != c_giv:
                continue
            score = 60
            r_by = rp.get("birthYear")
            if c_by and r_by:
                diff = abs(int(c_by) - int(r_by))
                if diff == 0:
                    score += 30
                elif diff <= 2:
                    score += 18
                else:
                    continue
            elif c_by or r_by:
                score += 5
            if candidate.get("birthPlace") and rp.get("birthPlace"):
                if candidate["birthPlace"].split(",")[0].lower() in rp["birthPlace"].lower():
                    score += 10
            if score >= 75 and (best is None or score > best[0]):
                best = (score, rp)
        return best[1] if best else None


def build_bulk_sync_zip(
    rmtree_path: Path,
    output_zip_path: Path,
    media_dir: Optional[Path] = None,
    known_hashes: Optional[Set[str]] = None,
) -> Dict[str, int]:
    """Exports a complete non-destructive `.dr5sync.zip` bundle from RootsMagic with SHA-256 media deduplication."""
    known = set(known_hashes or set())
    media_files_to_pack: Dict[str, Tuple[str, bytes]] = {}

    with RootsMagicBridge(rmtree_path, media_dir=media_dir) as bridge:
        people, families = bridge.extract_all_records()

    deduped_media = 0
    for p in people:
        normalized_media = []
        for m in p.get("media", []):
            resolved = m.get("resolvedPath")
            sha = ""
            if resolved and Path(resolved).is_file():
                raw = Path(resolved).read_bytes()
                if is_valid_image_bytes(raw):
                    sha = sha256_bytes(raw)
                    if sha in known or sha in media_files_to_pack:
                        deduped_media += 1
                    else:
                        ext = Path(resolved).suffix.lower() or ".jpg"
                        media_files_to_pack[sha] = (f"{sha[:16]}{ext}", raw)
            normalized_media.append(
                {
                    "sha256": sha,
                    "fileName": m.get("fileName", ""),
                    "title": m.get("title", ""),
                    "note": m.get("note", ""),
                    "isPrimary": bool(m.get("isPrimary", False)),
                    "sourceUrl": "",
                }
            )
        p["media"] = normalized_media

    batch_id = f"rmsync_{int(time.time())}"
    manifest = {
        "schemaVersion": 1,
        "format": "dr5-sync-bundle",
        "batchId": batch_id,
        "provider": "rootsmagic",
        "producedAtMillis": int(time.time() * 1000),
        "personCount": len(people),
        "familyCount": len(families),
        "mediaCount": len(media_files_to_pack),
    }

    output_zip_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_out = output_zip_path.with_suffix(output_zip_path.suffix + ".tmp")
    with zipfile.ZipFile(tmp_out, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("manifest.json", json.dumps(manifest, indent=2))
        ndjson_lines = [json.dumps(rec, ensure_ascii=False) for rec in people + families]
        zf.writestr("records.ndjson", "\n".join(ndjson_lines))
        for sha, (fname, data) in media_files_to_pack.items():
            zf.writestr(f"media/{fname}", data)
    os.replace(tmp_out, output_zip_path)

    return {
        "people": len(people),
        "families": len(families),
        "mediaPacked": len(media_files_to_pack),
        "mediaDeduplicated": deduped_media,
    }


def research_batch_in_rootsmagic(
    request_payload: Dict[str, Any],
    rmtree_path: Path,
    media_dir: Optional[Path] = None,
) -> Tuple[Dict[str, Any], Dict[str, Tuple[str, bytes]]]:
    """
    Processes a queued candidate batch strictly against a local RootsMagic `.rmtree` database
    (which carries certified Ancestry TreeShare & FamilySearch sync data, citations, external IDs,
    and local media). Does NOT duplicate web/open-archive/Gemini research already run on Android.
    """
    batch_id = request_payload.get("batchId") or f"b_{int(time.time())}"
    candidates = request_payload.get("candidates") or []
    known_hashes: Set[str] = {str(h).lower() for h in (request_payload.get("knownMediaSha256") or [])}

    findings: List[Dict[str, Any]] = []
    media_pack: Dict[str, Tuple[str, bytes]] = {}

    if not rmtree_path or not Path(rmtree_path).is_file():
        raise FileNotFoundError(f"RootsMagic database not found: {rmtree_path}")

    with RootsMagicBridge(Path(rmtree_path), media_dir=media_dir) as bridge:
        rm_people, _ = bridge.extract_all_records()

        for cand in candidates:
            person_id = cand.get("personId", "")
            if not person_id:
                continue
            rm_match = bridge.match_candidate(cand, rm_people)
            if not rm_match:
                continue

            proposed: Dict[str, str] = {}
            for field in ("birthDate", "birthPlace", "deathDate", "deathPlace", "burialDate", "burialPlace", "aka"):
                rm_val = (rm_match.get(field) or "").strip()
                cur_val = (cand.get(field) or "").strip()
                if rm_val and rm_val.lower() != cur_val.lower():
                    proposed[field] = rm_val

            media_sha = ""
            media_fn = ""
            media_title = ""
            for m in rm_match.get("media", []):
                rp = m.get("resolvedPath")
                if rp and Path(rp).is_file():
                    raw = Path(rp).read_bytes()
                    if is_valid_image_bytes(raw):
                        sha = sha256_bytes(raw)
                        ext = Path(rp).suffix.lower() or ".jpg"
                        safe_pid = re.sub(r"[^A-Za-z0-9_-]", "_", person_id)
                        fn = f"{safe_pid}_{sha[:12]}{ext}"
                        if sha not in known_hashes and sha not in media_pack:
                            media_pack[sha] = (fn, raw)
                        media_sha = sha
                        media_fn = fn
                        media_title = m.get("title") or fn
                        break

            existing_links = {
                (str(l.get("provider", "")).lower(), str(l.get("externalId", "")))
                for l in (cand.get("externalLinks") or [])
            }
            rm_links = list(rm_match.get("externalLinks") or [])
            rm_links.append({"provider": "rootsmagic", "externalId": rm_match["externalId"], "url": ""})
            new_links = [
                l for l in rm_links
                if (str(l.get("provider", "")).lower(), str(l.get("externalId", ""))) not in existing_links
            ]

            citations = rm_match.get("citations") or []
            cit_text = "; ".join(c.get("citationText") or c.get("title", "") for c in citations[:3] if (c.get("citationText") or c.get("title")))

            # Only emit a finding when RootsMagic actually brings new fields, new external IDs, citations, or a new photo
            if proposed or (media_sha and media_sha not in known_hashes) or new_links or cit_text:
                reason_bits = [f"Matched RootsMagic profile #{rm_match['externalId']} ({rm_match['fullName']})."]
                if rm_match.get("externalLinks"):
                    linked_str = ", ".join(f"{l['provider']}:{l['externalId']}" for l in rm_match["externalLinks"])
                    reason_bits.append(f"Linked IDs: {linked_str}.")
                if proposed:
                    reason_bits.append("New/refined fields: " + ", ".join(f"{k}={v}" for k, v in proposed.items()) + ".")
                findings.append(
                    {
                        "personId": person_id,
                        "kind": "EVIDENCE",
                        "headline": f"RootsMagic match for {rm_match['fullName']}",
                        "reasoning": " ".join(reason_bits),
                        "confidence": 94,
                        "provider": "rootsmagic",
                        "sourceName": "RootsMagic (Ancestry/FamilySearch)",
                        "sourceUrl": next((l.get("url", "") for l in rm_match.get("externalLinks", []) if l.get("url")), ""),
                        "citationText": cit_text,
                        "proposedChanges": proposed,
                        "externalLinks": rm_links,
                        "mediaSha256": media_sha if media_sha not in known_hashes else "",
                        "mediaFileName": media_fn if media_sha not in known_hashes else "",
                        "mediaTitle": media_title,
                    }
                )

    result_obj = {
        "schemaVersion": 1,
        "format": "dr5-research-result",
        "batchId": batch_id,
        "producedAtMillis": int(time.time() * 1000),
        "workerName": "DraftingRoom5 RootsMagic Bridge",
        "candidateCount": len(candidates),
        "findings": findings,
    }
    return result_obj, media_pack

