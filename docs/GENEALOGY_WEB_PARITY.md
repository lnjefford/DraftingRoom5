# Genealogy Web Parity & AI Maintenance Guide

This document keeps the read-only family genealogy website (`web/`) in lockstep with the Android genealogy workspace (`app/src/main/java/dev/draftingroom5/genealogy/`).

## Scope & Product Invariants
- **Read-only mirror:** Family members browse the tree, view profiles, ask AI questions about the tree, and read personalized daily stories. Never expose Review proposals, tree editing, adding/deleting relatives, or GEDCOM export/import mutations to family members.
- **Sign-in & allowlist:** Family members sign in with Google (Firebase Auth) and must match an active entry in the owner-managed Firestore `allowlist` collection (`lnjefford@gmail.com` is the bootstrapped owner).
- **Per-member Home identity:** Each signed-in family member picks who they are in the tree (`memberProfiles/{uid}.homePersonId`). Pedigree centering, relationship banners, pedigree origin percentages, AI tree answers, and daily stories are all computed relative to that member's chosen `homePersonId`.
- **Automatic Google Drive sync:** The server polls `DraftingRoom5-Genealogy-Backup.gdz` (the self-contained GEDCOM 7.0 ZIP backup produced by `GenealogyDatabase.syncToExternalBackupTargetsIfNeeded`) every 15 minutes and re-parses atomically whenever `modifiedTime` or `md5Checksum` changes.
- **Visual parity:** Match `GenealogyTheme.kt` (`#0B132B`, `#141E38`, `#1B2848`, `#2D3E66`, `#E8B86D`, `#55DFB7`, `#FF8F90`, `#F5F1E8`, `#A7B5D1`, `DM Serif Display`).

## File Parity Matrix

| Android Source (`app/src/main/java/dev/draftingroom5/genealogy/`) | Web Equivalent (`web/`) | What Must Stay Aligned |
|---|---|---|
| `GenealogyModels.kt` | `web/lib/gedcom.mjs`, `web/src/types.ts` | Date parsing (`parseGedcomDate`), name parts (`parseGedcomNameParts`), `lifespanLabel`, `ageLabel`, `initials`, record fields |
| `GedcomCodec.kt` | `web/lib/gedcom.mjs` | `.gdz` ZIP layout (`gedcom.ged`, `media/*`, `sources/*`), GEDCOM 5.5.1/7.0 tags (`INDI`, `FAM`, `SOUR`, `OBJE`, `NOTE`/`CONT`/`CONC`, events, attributions) |
| `GenealogyGraph.kt` | `web/lib/graph.mjs` | `findRelationship` (blood LCA up to 8 gens + bounded BFS), `bloodRelationLabel`, `normalizeOriginCountry`, `computePedigreeOrigins`, `expandQuestionKeywords`, `looksLikeTreeQuestion` |
| `GenealogyDatabase.kt` | `web/lib/graph.mjs`, `web/lib/driveSync.mjs` | `loadPedigree`, `getPersonDetail`, `searchPeople`, `gatherQuestionContext`, `pickRichStoryCandidate`, `.gdz` archive structure |
| `GenealogyResearchAgent.kt` | `web/lib/ai.mjs` | `buildTreeQuestionPrompt`, `buildDailyStoryPrompt`, Gemini JSON response schemas, offline fallbacks |
| `GenealogyExternalArchives.kt` | `web/lib/graph.mjs` (`externalSearchLinks`) | Pre-filled external archive search URLs |
| `GenealogyTheme.kt` | `web/src/styles.css`, `web/src/components/PortraitAvatar.tsx` | Navy/gold palette, avatar initials fallback & gold rings |
| `GenealogyWorkspace.kt` | `web/src/App.tsx`, `web/src/components/TreeTab.tsx`, `PedigreeDiagram.tsx`, `StoriesTab.tsx`, `SearchOverlay.tsx` | 3-gen curved Bezier pedigree, walk up/down, Today's Story teaser, Stories feed, Search & Ask AI bar |
| `GenealogyPersonScreen.kt` | `web/src/components/PersonProfileView.tsx` | Hero header, expandable Relationship Banner path, Timeline/Family/Notes & Sources/Photos tabs, Archived Source reader modal, External Archives card |

## Validation & Deployment Checklist for AI Maintainers
Whenever a change touches `app/src/main/java/dev/draftingroom5/genealogy/` or `web/`:
1. Update the corresponding `web/` modules per the parity matrix above.
2. Run inside `web/`:
   ```bash
   npm run typecheck
   npm run build
   node --check server.js
   npm test
   npx eslint firestore.rules
   ```
3. If `web/firestore.rules` changed, audit it with `firebase-score-rules` (score >= 4) and release via `gcloud alpha firebase security-rules release`.
4. Deploy updated `web/` to Google Cloud Run (`draftingroom5-genealogy` in project `clever-case-24flp`, region `us-east1`).
