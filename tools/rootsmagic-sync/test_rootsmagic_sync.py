"""Unit tests for the DraftingRoom5 RootsMagic SQLite Bridge & PC Mailbox Worker."""

from __future__ import annotations

import json
import sqlite3
import tempfile
import unittest
import zipfile
from pathlib import Path

from drive_transport import LocalFolderMailbox
from rm_bridge import RootsMagicBridge, build_bulk_sync_zip, parse_rm_date, rmnocase_collation, sha256_bytes
from worker import process_pending_requests

# Minimal valid 1x1 JPEG bytes
TINY_JPEG = (
    b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00"
    b"\xff\xdb\x00C\x00\x08\x06\x06\x07\x06\x05\x08\x07\x07\x07\t\t\x08\n\x0c"
    b"\x14\r\x0c\x0b\x0b\x0c\x19\x12\x13\x0f\x14\x1d\x1a\x1f\x1e\x1d\x1a\x1c"
    b"\x1c $.' \",#\x1c\x1c(7),01444\x1f'9=82<.342\xff\xc0\x00\x0b\x08\x00\x01"
    b"\x00\x01\x01\x01\x11\x00\xff\xc4\x00\x14\x00\x01\x00\x00\x00\x00\x00\x00"
    b"\x00\x00\x00\x00\x00\x00\x00\x00\x00\t\xff\xda\x00\x08\x01\x01\x00\x00?\x00"
    b"\xd2\xcf \xff\xd9"
)


def create_synthetic_rmtree(db_path: Path, media_dir: Path) -> str:
    photo = media_dir / "Deane.jpg"
    photo.write_bytes(TINY_JPEG)

    conn = sqlite3.connect(db_path)
    conn.create_collation("RMNOCASE", rmnocase_collation)
    conn.executescript(
        """
        CREATE TABLE PersonTable (PersonID INTEGER PRIMARY KEY, Sex INTEGER, Note TEXT);
        CREATE TABLE NameTable (NameID INTEGER PRIMARY KEY, OwnerID INTEGER, Surname TEXT COLLATE RMNOCASE, Given TEXT COLLATE RMNOCASE, Suffix TEXT, Nickname TEXT, IsPrimary INTEGER);
        CREATE TABLE PlaceTable (PlaceID INTEGER PRIMARY KEY, Name TEXT COLLATE RMNOCASE);
        CREATE TABLE FactTypeTable (FactTypeID INTEGER PRIMARY KEY, Name TEXT COLLATE RMNOCASE, GedcomTag TEXT);
        CREATE TABLE EventTable (EventID INTEGER PRIMARY KEY, EventType INTEGER, OwnerType INTEGER, OwnerID INTEGER, Date TEXT, PlaceID INTEGER, Details TEXT, Note TEXT);
        CREATE TABLE FamilyTable (FamilyID INTEGER PRIMARY KEY, FatherID INTEGER, MotherID INTEGER);
        CREATE TABLE ChildTable (RecID INTEGER PRIMARY KEY, ChildID INTEGER, FamilyID INTEGER, ChildOrder INTEGER);
        CREATE TABLE FamilySearchTable (PersonID INTEGER PRIMARY KEY, FSID TEXT);
        CREATE TABLE LinkAncestryTable (LinkID INTEGER PRIMARY KEY, LinkType INTEGER, rmID INTEGER, anID TEXT);
        CREATE TABLE SourceTable (SourceID INTEGER PRIMARY KEY, Name TEXT COLLATE RMNOCASE);
        CREATE TABLE CitationTable (CitationID INTEGER PRIMARY KEY, SourceID INTEGER, CitationName TEXT, Footnote TEXT);
        CREATE TABLE CitationLinkTable (LinkID INTEGER PRIMARY KEY, CitationID INTEGER, OwnerType INTEGER, OwnerID INTEGER);
        CREATE TABLE MultimediaTable (MediaID INTEGER PRIMARY KEY, MediaPath TEXT, MediaFile TEXT, Caption TEXT, Description TEXT);
        CREATE TABLE MediaLinkTable (LinkID INTEGER PRIMARY KEY, MediaID INTEGER, OwnerType INTEGER, OwnerID INTEGER, IsPrimary INTEGER);
        """
    )
    conn.execute("INSERT INTO PersonTable VALUES (1, 0, 'Served in WWII')")
    conn.execute("INSERT INTO PersonTable VALUES (2, 1, '')")
    conn.execute("INSERT INTO NameTable VALUES (1, 1, 'Jefford', 'Richard Deane', 'II', 'Dick', 1)")
    conn.execute("INSERT INTO NameTable VALUES (2, 2, 'Burgener', 'Glendyl', '', '', 1)")
    conn.execute("INSERT INTO PlaceTable VALUES (10, 'Greenfield, Hancock, Indiana')")
    conn.execute("INSERT INTO FactTypeTable VALUES (1, 'Birth', 'BIRT')")
    conn.execute("INSERT INTO FactTypeTable VALUES (2, 'Death', 'DEAT')")
    conn.execute("INSERT INTO FactTypeTable VALUES (300, 'Marriage', 'MARR')")
    conn.execute("INSERT INTO EventTable VALUES (100, 1, 0, 1, 'D.+19180614..+00000000..', 10, '', '')")
    conn.execute("INSERT INTO EventTable VALUES (101, 2, 0, 1, 'D.+19980402..+00000000..', 10, '', '')")
    conn.execute("INSERT INTO FamilyTable VALUES (50, 1, 2)")
    conn.execute("INSERT INTO EventTable VALUES (102, 300, 1, 50, 'D.+19420627..+00000000..', 10, '', '')")
    conn.execute("INSERT INTO FamilySearchTable VALUES (1, 'KWJY-BPD')")
    conn.execute("INSERT INTO LinkAncestryTable VALUES (1, 0, 1, '123456:987654')")
    conn.execute("INSERT INTO SourceTable VALUES (7, '1940 United States Federal Census')")
    conn.execute("INSERT INTO CitationTable VALUES (8, 7, 'Hancock County, IN', '1940 US Census, Hancock County, Indiana, ED 30-5.')")
    conn.execute("INSERT INTO CitationLinkTable VALUES (1, 8, 0, 1)")
    conn.execute("INSERT INTO MultimediaTable VALUES (9, '*\\', 'Deane.jpg', 'Deane Portrait', '1942 portrait')")
    conn.execute("INSERT INTO MediaLinkTable VALUES (1, 9, 0, 1, 1)")
    conn.commit()
    conn.close()
    return sha256_bytes(TINY_JPEG)


class RootsMagicSyncTests(unittest.TestCase):
    def test_parses_rootsmagic_encoded_dates(self):
        self.assertEqual(parse_rm_date("D.+19180614..+00000000.."), "14 JUN 1918")
        self.assertEqual(parse_rm_date("C.+18520000..+00000000.."), "ABT 1852")

    def test_temp_copy_rmnocase_and_bulk_sync_dedup(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            db_path = root / "family.rmtree"
            media_dir = root / "photos"
            media_dir.mkdir()
            expected_sha = create_synthetic_rmtree(db_path, media_dir)

            with RootsMagicBridge(db_path, media_dir=media_dir) as bridge:
                people, families = bridge.extract_all_records()
                self.assertEqual(len(people), 2)
                self.assertEqual(len(families), 1)
                deane = people[0]
                self.assertEqual(deane["birthDate"], "14 JUN 1918")
                self.assertEqual(deane["deathDate"], "2 APR 1998")
                providers = {(l["provider"], l["externalId"]) for l in deane["externalLinks"]}
                self.assertIn(("familysearch", "KWJY-BPD"), providers)
                self.assertIn(("ancestry", "123456:987654"), providers)

            out_zip = root / "out.dr5sync.zip"
            stats = build_bulk_sync_zip(db_path, out_zip, media_dir=media_dir)
            self.assertEqual(stats["people"], 2)
            self.assertEqual(stats["mediaPacked"], 1)
            with zipfile.ZipFile(out_zip) as zf:
                names = zf.namelist()
                self.assertIn("manifest.json", names)
                self.assertIn("records.ndjson", names)
                self.assertTrue(any(n.startswith("media/") for n in names))

            # Passing known_hashes skips re-packing identical photo bytes
            out_zip2 = root / "out2.dr5sync.zip"
            stats2 = build_bulk_sync_zip(db_path, out_zip2, media_dir=media_dir, known_hashes={expected_sha})
            self.assertEqual(stats2["mediaPacked"], 0)
            self.assertEqual(stats2["mediaDeduplicated"], 1)

    def test_mailbox_request_to_result_end_to_end(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            db_path = root / "family.rmtree"
            media_dir = root / "photos"
            media_dir.mkdir()
            expected_sha = create_synthetic_rmtree(db_path, media_dir)

            mailbox = LocalFolderMailbox(root / "SharedDrive")
            req = {
                "schemaVersion": 1,
                "batchId": "b_test_001",
                "knownMediaSha256": [],
                "candidates": [
                    {
                        "personId": "@I1@",
                        "fullName": "Richard Deane Jefford",
                        "givenName": "Richard Deane",
                        "surname": "Jefford",
                        "birthDate": "14 JUN 1918",
                        "birthYear": 1918,
                        "birthPlace": "Greenfield, Indiana",
                        "deathDate": "",
                        "externalLinks": [],
                    }
                ],
            }
            (mailbox.requests_dir / "req_b_test_001.json").write_text(json.dumps(req), encoding="utf-8")

            processed: set[str] = set()
            n = process_pending_requests(
                mailbox=mailbox,
                rmtree_path=db_path,
                media_dir=media_dir,
                processed_batches=processed,
            )
            self.assertEqual(n, 1)
            self.assertEqual(mailbox.root.name, "ResearchQueue")
            res_zip = mailbox.results_dir / "res_b_test_001.dr5res.zip"
            self.assertTrue(res_zip.is_file())
            with zipfile.ZipFile(res_zip) as zf:
                res_obj = json.loads(zf.read("result.json").decode("utf-8"))
                self.assertEqual(res_obj["batchId"], "b_test_001")
                self.assertEqual(len(res_obj["findings"]), 1)
                f0 = res_obj["findings"][0]
                self.assertEqual(f0["proposedChanges"]["deathDate"], "2 APR 1998")
                self.assertEqual(f0["mediaSha256"], expected_sha)


if __name__ == "__main__":
    unittest.main()
