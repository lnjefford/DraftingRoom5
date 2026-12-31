import fs from 'node:fs/promises';
import path from 'node:path';
import { GoogleAuth } from 'google-auth-library';
import { parseGdzOrGedBuffer } from './gedcom.mjs';

const LOCAL_CACHE_FILE = path.join('/tmp', 'draftingroom5-genealogy-latest.gdz');
const DRIVE_API_BASE = 'https://www.googleapis.com/drive/v3/files';

export const DEFAULT_DRIVE_FILE_ID = process.env.DRIVE_FILE_ID || '1hE5S9v9e6sDDb14iKZjNmJiYQ-KzJ6kH';

export class GenealogySyncManager {
  constructor({ onStatusUpdated } = {}) {
    this.store = null;
    this.onStatusUpdated = onStatusUpdated || (async () => {});
    this.syncInFlight = null;
    this.status = {
      syncState: 'idle',
      driveFileId: DEFAULT_DRIVE_FILE_ID,
      driveFileName: 'DraftingRoom5-Genealogy-Backup.gdz',
      driveModifiedTime: '',
      driveMd5Checksum: '',
      lastSyncAtMillis: 0,
      lastSyncError: '',
      sourceKind: 'none',
    };
    this.auth = new GoogleAuth({
      scopes: ['https://www.googleapis.com/auth/drive.readonly'],
    });
  }

  getStore() {
    return this.store;
  }

  getStatus() {
    const stats = this.store?.stats || {
      personCount: 0,
      familyCount: 0,
      noteCount: 0,
      mediaCount: 0,
      sourceCount: 0,
      extractedMediaFiles: 0,
      extractedSourceFiles: 0,
    };
    return {
      ...this.status,
      ...stats,
      loaded: Boolean(this.store && this.store.stats.personCount > 0),
    };
  }

  async loadFromLocalCacheIfPresent() {
    try {
      const buf = await fs.readFile(LOCAL_CACHE_FILE);
      if (buf.length > 0) {
        const parsed = parseGdzOrGedBuffer(buf);
        this.store = parsed;
        this.status.sourceKind = 'cache';
        return true;
      }
    } catch {
      // No local cache yet
    }
    return false;
  }

  async loadFromUploadedBuffer(buffer, fileName = 'uploaded-backup.gdz') {
    const parsed = parseGdzOrGedBuffer(buffer);
    this.store = parsed;
    this.status = {
      ...this.status,
      syncState: 'ready',
      driveFileName: fileName,
      lastSyncAtMillis: Date.now(),
      lastSyncError: '',
      sourceKind: 'upload',
    };
    try {
      await fs.writeFile(LOCAL_CACHE_FILE, buffer);
    } catch {
      // Ignore cache write errors
    }
    await this.onStatusUpdated(this.getStatus());
    return this.getStatus();
  }

  async syncFromDrive(driveFileId, { force = false } = {}) {
    const targetFileId = (driveFileId || this.status.driveFileId || DEFAULT_DRIVE_FILE_ID).trim();
    if (!targetFileId) {
      this.status.syncState = 'unconfigured';
      this.status.lastSyncError = 'No Google Drive backup file ID is configured.';
      return this.getStatus();
    }
    if (this.syncInFlight) return this.syncInFlight;

    this.syncInFlight = (async () => {
      this.status.driveFileId = targetFileId;
      this.status.syncState = 'syncing';
      try {
        const client = await this.auth.getClient();
        const tokenResponse = await client.getAccessToken();
        const accessToken = typeof tokenResponse === 'string' ? tokenResponse : tokenResponse?.token;
        if (!accessToken) {
          throw new Error('Could not acquire Google Drive access token from runtime credentials.');
        }

        const metaUrl = `${DRIVE_API_BASE}/${encodeURIComponent(targetFileId)}?fields=id,name,modifiedTime,size,md5Checksum&supportsAllDrives=true`;
        const metaResp = await fetch(metaUrl, {
          headers: { Authorization: `Bearer ${accessToken}` },
          signal: AbortSignal.timeout(15000),
        });
        if (!metaResp.ok) {
          const detail = await metaResp.text().catch(() => '');
          if (metaResp.status === 404 || metaResp.status === 403) {
            throw new Error(
              `Google Drive returned ${metaResp.status}. Share DraftingRoom5-Genealogy-Backup.gdz (Viewer access) with the site service account to enable automatic sync.`,
            );
          }
          throw new Error(`Google Drive metadata check failed (${metaResp.status}): ${detail.slice(0, 160)}`);
        }
        const meta = await metaResp.json();

        const unchanged =
          !force &&
          this.store &&
          meta.modifiedTime &&
          meta.modifiedTime === this.status.driveModifiedTime &&
          (!meta.md5Checksum || meta.md5Checksum === this.status.driveMd5Checksum);

        if (unchanged) {
          this.status.syncState = 'ready';
          this.status.lastSyncAtMillis = Date.now();
          this.status.lastSyncError = '';
          return this.getStatus();
        }

        const mediaUrl = `${DRIVE_API_BASE}/${encodeURIComponent(targetFileId)}?alt=media&supportsAllDrives=true`;
        const fileResp = await fetch(mediaUrl, {
          headers: { Authorization: `Bearer ${accessToken}` },
          signal: AbortSignal.timeout(60000),
        });
        if (!fileResp.ok) {
          throw new Error(`Google Drive download failed (${fileResp.status}).`);
        }
        const arrayBuf = await fileResp.arrayBuffer();
        const buffer = Buffer.from(arrayBuf);
        const parsed = parseGdzOrGedBuffer(buffer);

        this.store = parsed;
        this.status = {
          syncState: 'ready',
          driveFileId: targetFileId,
          driveFileName: meta.name || this.status.driveFileName,
          driveModifiedTime: meta.modifiedTime || '',
          driveMd5Checksum: meta.md5Checksum || '',
          lastSyncAtMillis: Date.now(),
          lastSyncError: '',
          sourceKind: 'drive',
        };
        try {
          await fs.writeFile(LOCAL_CACHE_FILE, buffer);
        } catch {
          // Non-fatal
        }
        await this.onStatusUpdated(this.getStatus());
        return this.getStatus();
      } catch (err) {
        this.status.syncState = this.store ? 'ready' : 'awaiting_access';
        this.status.lastSyncError = err instanceof Error ? err.message : String(err);
        await this.onStatusUpdated(this.getStatus());
        return this.getStatus();
      } finally {
        this.syncInFlight = null;
      }
    })();

    return this.syncInFlight;
  }
}
