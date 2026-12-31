# DraftingRoom5 RootsMagic PC Bridge (`tools/rootsmagic-sync`)

Zero-dependency Python 3 desktop bridge that connects **RootsMagic Essentials** (which holds certified API access to both **Ancestry TreeShare** and **FamilySearch**) to the **DraftingRoom5** Android app through your existing Google Drive Archive folder.

> **Zero Duplicate Research:** The DraftingRoom5 Android app already runs on-device searches across WikiTree, Library of Congress / Chronicling America, Wikipedia, Internet Archive, and Gemini + Google Search grounding. This PC tool focuses **strictly** on your local RootsMagic `.rmtree` database (Ancestry TreeShare + FamilySearch synced facts, external IDs, citations, and local media).

## How the Async Drive Mailbox Works
1. **Phone auto-queues candidates:** DraftingRoom5 writes priority batches into `<YourArchiveFolder>/ResearchQueue/requests/req_<batchId>.json` (including your `knownMediaSha256` list so photos are never duplicated).
2. **PC processes RootsMagic:** This script safely copies your `.rmtree` (plus `-wal`/`-shm`) to a temp path, registers the custom `RMNOCASE` collation, extracts matching Ancestry/FamilySearch IDs, vitals, citations, and deduplicated photos, and writes `<YourArchiveFolder>/ResearchQueue/results/res_<batchId>.dr5res.zip`.
3. **Phone validates, stages in Review, & purges:** DraftingRoom5 downloads the result, checks timeline plausibility and protects your manually edited `locked_fields`, stages findings in the **Review** tab as **Evidence to Apply**, and purges the processed request + result files from `ResearchQueue/` only after SQLite commit succeeds.

## Quick Start (Google Drive for Desktop — Recommended)
Point `--sync-dir` at the exact same Archive folder you selected in DraftingRoom5 (**Genealogy → Settings → Archive Folder**):

```bash
# Process pending batches once:
python tools/rootsmagic-sync/worker.py run-once \
  --rmtree "C:\Users\You\Documents\FamilyTree.rmtree" \
  --media-dir "C:\Users\You\Documents\RootsMagicMedia" \
  --sync-dir "G:\My Drive\GenealogyArchive"

# Or watch continuously in the background:
python tools/rootsmagic-sync/worker.py watch \
  --rmtree "C:\Users\You\Documents\FamilyTree.rmtree" \
  --media-dir "C:\Users\You\Documents\RootsMagicMedia" \
  --sync-dir "G:\My Drive\GenealogyArchive" \
  --interval 60
```

## Full Non-Destructive Bulk Sync (`.dr5sync.zip`)
Export your entire RootsMagic tree (with SHA-256 media deduplication and Ancestry/FamilySearch IDs) into a non-destructive delta bundle that never overwrites manually edited fields or user-uploaded photos:

```bash
python tools/rootsmagic-sync/worker.py bulk-sync \
  --rmtree "C:\Users\You\Documents\FamilyTree.rmtree" \
  --media-dir "C:\Users\You\Documents\RootsMagicMedia" \
  --sync-dir "G:\My Drive\GenealogyArchive"
```

You can also merge a `.dr5sync.zip` manually in **Genealogy → Settings → Merge RootsMagic bundle (.dr5sync.zip)**.

## Optional: Direct Google Drive API (Without Google Drive for Desktop)
```bash
python tools/rootsmagic-sync/worker.py setup-drive \
  --client-id "<YOUR_OAUTH_DESKTOP_CLIENT_ID>" \
  --folder-name "GenealogyArchive"
```
Copy the generated `dr5-drive-config.json` (ignored by git) to your phone and import it via **Genealogy → Settings → Connect Direct Drive (JSON)**.

## Running Unit Tests
```bash
python3 -m unittest discover -s tools/rootsmagic-sync -p "test_*.py" -v
```
