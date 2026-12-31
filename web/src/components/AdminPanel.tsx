import React, { useEffect, useState } from 'react';
import {
  ArrowLeft,
  Check,
  Copy,
  KeyRound,
  RefreshCw,
  Trash2,
  Upload,
  UserPlus,
  Users,
} from 'lucide-react';
import { apiFetch } from '../api';
import type { AllowlistEntry, MemberProfile, SyncStatus } from '../types';

interface AdminOverview {
  config: {
    ownerEmail: string;
    driveFileId: string;
    maxExtraStoriesPerDay: number;
    maxQuestionsPerDay: number;
    hasGeminiKey: boolean;
  };
  syncStatus: SyncStatus;
  serviceAccountEmail: string;
  allowlist: AllowlistEntry[];
  profiles: MemberProfile[];
}

interface AdminPanelProps {
  onBack: () => void;
  onSyncCompleted: () => void;
}

export const AdminPanel: React.FC<AdminPanelProps> = ({ onBack, onSyncCompleted }) => {
  const [data, setData] = useState<AdminOverview | null>(null);
  const [loading, setLoading] = useState(true);
  const [banner, setBanner] = useState<{ kind: 'info' | 'error'; text: string } | null>(null);

  const [newEmail, setNewEmail] = useState('');
  const [newLabel, setNewLabel] = useState('');
  const [addingEmail, setAddingEmail] = useState(false);

  const [driveFileId, setDriveFileId] = useState('');
  const [maxStories, setMaxStories] = useState('5');
  const [maxQuestions, setMaxQuestions] = useState('20');
  const [geminiKey, setGeminiKey] = useState('');
  const [savingSettings, setSavingSettings] = useState(false);

  const [syncing, setSyncing] = useState(false);
  const [uploading, setUploading] = useState(false);
  const [copiedSa, setCopiedSa] = useState(false);

  const loadOverview = async () => {
    setLoading(true);
    try {
      const res = await apiFetch<AdminOverview>('/api/admin/overview');
      setData(res);
      setDriveFileId(res.config.driveFileId || '');
      setMaxStories(String(res.config.maxExtraStoriesPerDay ?? 5));
      setMaxQuestions(String(res.config.maxQuestionsPerDay ?? 20));
    } catch (err) {
      setBanner({ kind: 'error', text: err instanceof Error ? err.message : 'Could not load admin panel.' });
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadOverview();
  }, []);

  const handleAddAllowlist = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!newEmail.trim()) return;
    setAddingEmail(true);
    setBanner(null);
    try {
      await apiFetch('/api/admin/allowlist', {
        method: 'POST',
        body: JSON.stringify({ email: newEmail.trim(), label: newLabel.trim(), active: true }),
      });
      setNewEmail('');
      setNewLabel('');
      setBanner({ kind: 'info', text: 'Family member added to allowlist.' });
      await loadOverview();
    } catch (err) {
      setBanner({ kind: 'error', text: err instanceof Error ? err.message : 'Could not add email.' });
    } finally {
      setAddingEmail(false);
    }
  };

  const handleRemoveAllowlist = async (entry: AllowlistEntry) => {
    setBanner(null);
    try {
      await apiFetch(`/api/admin/allowlist/${encodeURIComponent(entry.id)}`, { method: 'DELETE' });
      setBanner({ kind: 'info', text: `Removed ${entry.email} from allowlist.` });
      await loadOverview();
    } catch (err) {
      setBanner({ kind: 'error', text: err instanceof Error ? err.message : 'Could not remove email.' });
    }
  };

  const handleSaveSettings = async (e: React.FormEvent) => {
    e.preventDefault();
    setSavingSettings(true);
    setBanner(null);
    try {
      await apiFetch('/api/admin/settings', {
        method: 'POST',
        body: JSON.stringify({
          driveFileId: driveFileId.trim(),
          maxExtraStoriesPerDay: Number(maxStories),
          maxQuestionsPerDay: Number(maxQuestions),
          ...(geminiKey.trim() ? { geminiApiKey: geminiKey.trim() } : {}),
        }),
      });
      setGeminiKey('');
      setBanner({ kind: 'info', text: 'Settings saved.' });
      await loadOverview();
      onSyncCompleted();
    } catch (err) {
      setBanner({ kind: 'error', text: err instanceof Error ? err.message : 'Could not save settings.' });
    } finally {
      setSavingSettings(false);
    }
  };

  const handleSyncDrive = async () => {
    setSyncing(true);
    setBanner(null);
    try {
      const res = await apiFetch<{ syncStatus: SyncStatus }>('/api/admin/sync', { method: 'POST' });
      if (res.syncStatus.lastSyncError) {
        setBanner({ kind: 'error', text: res.syncStatus.lastSyncError });
      } else {
        setBanner({
          kind: 'info',
          text: `Synced ${res.syncStatus.personCount.toLocaleString()} people, ${res.syncStatus.familyCount.toLocaleString()} families, and ${res.syncStatus.extractedMediaFiles.toLocaleString()} photos from Google Drive.`,
        });
      }
      await loadOverview();
      onSyncCompleted();
    } catch (err) {
      setBanner({ kind: 'error', text: err instanceof Error ? err.message : 'Drive sync failed.' });
    } finally {
      setSyncing(false);
    }
  };

  const handleManualUpload = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.target.files?.[0];
    if (!file) return;
    setUploading(true);
    setBanner(null);
    try {
      const bytes = await file.arrayBuffer();
      const res = await apiFetch<{ syncStatus: SyncStatus }>('/api/admin/upload', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/octet-stream',
          'X-File-Name': file.name,
        },
        body: bytes,
      });
      setBanner({
        kind: 'info',
        text: `Loaded ${res.syncStatus.personCount.toLocaleString()} people and ${res.syncStatus.extractedMediaFiles.toLocaleString()} photos from ${file.name}.`,
      });
      await loadOverview();
      onSyncCompleted();
    } catch (err) {
      setBanner({ kind: 'error', text: err instanceof Error ? err.message : 'Upload failed.' });
    } finally {
      setUploading(false);
      e.target.value = '';
    }
  };

  const copyServiceAccount = async () => {
    if (!data?.serviceAccountEmail) return;
    try {
      await navigator.clipboard.writeText(data.serviceAccountEmail);
      setCopiedSa(true);
      window.setTimeout(() => setCopiedSa(false), 2000);
    } catch {
      // Ignore clipboard error
    }
  };

  return (
    <div className="section-stack">
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
        <button type="button" className="btn-outline" onClick={onBack}>
          <ArrowLeft size={15} /> Back to Tree
        </button>
        <span className="badge-gold">Owner Admin</span>
      </div>

      {banner && (
        <div className={banner.kind === 'error' ? 'alert-banner' : 'info-banner'} role="alert">
          {banner.text}
        </div>
      )}

      {loading || !data ? (
        <div className="card" style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          <div className="spinner" /> Loading owner settings…
        </div>
      ) : (
        <>
          {/* Google Drive Sync Card */}
          <div className="card-featured" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
              <div>
                <div className="eyebrow">GOOGLE DRIVE BACKUP SYNC</div>
                <div style={{ fontWeight: 700, fontSize: '1.05rem', marginTop: 3 }}>
                  {data.syncStatus.loaded
                    ? `${data.syncStatus.personCount.toLocaleString()} people · ${data.syncStatus.familyCount.toLocaleString()} families`
                    : 'Waiting for initial backup sync'}
                </div>
              </div>
              <span className={data.syncStatus.loaded ? 'badge-mint' : 'badge-gold'}>
                {data.syncStatus.loaded ? 'Active' : 'Setup needed'}
              </span>
            </div>

            {data.syncStatus.lastSyncError && (
              <div className="alert-banner" role="alert">
                {data.syncStatus.lastSyncError}
              </div>
            )}

            <div className="muted" style={{ fontSize: '0.82rem', lineHeight: 1.55 }}>
              The site checks your <strong>DraftingRoom5-Genealogy-Backup.gdz</strong> file in Google
              Drive every 15 minutes and updates automatically whenever your Android app pushes a new
              backup. To keep the file completely private while allowing automatic sync, share that
              single file (Viewer access) with this reader account:
            </div>

            <div
              style={{
                display: 'flex',
                alignItems: 'center',
                gap: 8,
                padding: '9px 12px',
                borderRadius: 12,
                background: 'var(--gen-bg)',
                border: '1px solid var(--gen-border)',
              }}
            >
              <code style={{ flex: 1, fontSize: '0.78rem', color: 'var(--gen-gold)', wordBreak: 'break-all' }}>
                {data.serviceAccountEmail}
              </code>
              <button type="button" className="btn-outline" style={{ padding: '6px 10px' }} onClick={copyServiceAccount}>
                {copiedSa ? <Check size={14} /> : <Copy size={14} />}
                {copiedSa ? 'Copied' : 'Copy'}
              </button>
            </div>

            <div style={{ display: 'flex', flexWrap: 'wrap', gap: 10 }}>
              <button type="button" className="btn-gold" disabled={syncing} onClick={handleSyncDrive}>
                {syncing ? <div className="spinner" style={{ width: 15, height: 15 }} /> : <RefreshCw size={15} />}
                {syncing ? 'Syncing…' : 'Sync from Google Drive now'}
              </button>
              <label className="btn-outline" style={{ cursor: uploading ? 'wait' : 'pointer' }}>
                <Upload size={15} />
                {uploading ? 'Uploading…' : 'Upload .gdz / .ged manually'}
                <input
                  type="file"
                  accept=".gdz,.ged,.zip"
                  style={{ display: 'none' }}
                  disabled={uploading}
                  onChange={handleManualUpload}
                />
              </label>
            </div>
          </div>

          {/* Family Email Allowlist Card */}
          <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <Users size={17} color="#e8b86d" />
              <div className="eyebrow">FAMILY EMAIL ALLOWLIST ({data.allowlist.length})</div>
            </div>
            <p className="muted" style={{ margin: 0, fontSize: '0.83rem' }}>
              Only Google accounts matching an email below can sign in and view the family tree.
            </p>

            <form onSubmit={handleAddAllowlist} style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
              <input
                type="email"
                className="field-input"
                style={{ flex: '2 1 200px' }}
                placeholder="family.member@gmail.com"
                value={newEmail}
                onChange={(e) => setNewEmail(e.target.value)}
                required
              />
              <input
                type="text"
                className="field-input"
                style={{ flex: '1 1 130px' }}
                placeholder="Name / label"
                value={newLabel}
                onChange={(e) => setNewLabel(e.target.value)}
              />
              <button type="submit" className="btn-gold" disabled={addingEmail}>
                <UserPlus size={15} /> Add
              </button>
            </form>

            <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              {data.allowlist.map((entry) => {
                const isOwnerRow = entry.email.toLowerCase() === data.config.ownerEmail.toLowerCase();
                const matchedProfile = data.profiles.find(
                  (p) => p.email.toLowerCase() === entry.email.toLowerCase(),
                );
                return (
                  <div
                    key={entry.id}
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      justifyContent: 'space-between',
                      gap: 10,
                      padding: '10px 12px',
                      borderRadius: 12,
                      background: 'var(--gen-bg)',
                      border: '1px solid var(--gen-border)',
                    }}
                  >
                    <div style={{ minWidth: 0 }}>
                      <div style={{ fontWeight: 600, fontSize: '0.9rem' }}>
                        {entry.label || entry.email}
                        {isOwnerRow && (
                          <span className="badge-gold" style={{ marginLeft: 8 }}>
                            Owner
                          </span>
                        )}
                      </div>
                      <div className="muted" style={{ fontSize: '0.78rem', marginTop: 2 }}>
                        {entry.email}
                        {matchedProfile?.homePersonName ? ` · Viewing as ${matchedProfile.homePersonName}` : ''}
                      </div>
                    </div>
                    {!isOwnerRow && (
                      <button
                        type="button"
                        className="btn-danger-ghost"
                        onClick={() => handleRemoveAllowlist(entry)}
                      >
                        <Trash2 size={14} /> Remove
                      </button>
                    )}
                  </div>
                );
              })}
            </div>
          </div>

          {/* AI & Drive Configuration Card */}
          <form onSubmit={handleSaveSettings} className="card" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <KeyRound size={17} color="#e8b86d" />
              <div className="eyebrow">AI &amp; SYNC SETTINGS</div>
            </div>

            <label style={{ display: 'flex', flexDirection: 'column', gap: 5 }}>
              <span style={{ fontSize: '0.82rem', fontWeight: 600 }}>
                Gemini API Key{' '}
                <span className={data.config.hasGeminiKey ? 'badge-mint' : 'badge-gold'} style={{ marginLeft: 6 }}>
                  {data.config.hasGeminiKey ? 'Configured' : 'Not set'}
                </span>
              </span>
              <input
                type="password"
                className="field-input"
                placeholder={data.config.hasGeminiKey ? 'Enter new key to replace existing key…' : 'Paste Google AI Studio Gemini API key…'}
                value={geminiKey}
                onChange={(e) => setGeminiKey(e.target.value)}
                autoComplete="off"
              />
            </label>

            <label style={{ display: 'flex', flexDirection: 'column', gap: 5 }}>
              <span style={{ fontSize: '0.82rem', fontWeight: 600 }}>Google Drive Backup File ID</span>
              <input
                type="text"
                className="field-input"
                value={driveFileId}
                onChange={(e) => setDriveFileId(e.target.value)}
              />
            </label>

            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
              <label style={{ display: 'flex', flexDirection: 'column', gap: 5 }}>
                <span style={{ fontSize: '0.82rem', fontWeight: 600 }}>Extra stories per member / day</span>
                <input
                  type="number"
                  min={0}
                  max={50}
                  className="field-input"
                  value={maxStories}
                  onChange={(e) => setMaxStories(e.target.value)}
                />
              </label>
              <label style={{ display: 'flex', flexDirection: 'column', gap: 5 }}>
                <span style={{ fontSize: '0.82rem', fontWeight: 600 }}>AI questions per member / day</span>
                <input
                  type="number"
                  min={1}
                  max={200}
                  className="field-input"
                  value={maxQuestions}
                  onChange={(e) => setMaxQuestions(e.target.value)}
                />
              </label>
            </div>

            <button type="submit" className="btn-gold" disabled={savingSettings} style={{ alignSelf: 'flex-start' }}>
              {savingSettings ? 'Saving…' : 'Save settings'}
            </button>
          </form>
        </>
      )}
    </div>
  );
};
