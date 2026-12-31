import express from 'express';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { initializeApp as initAdminApp, getApps } from 'firebase-admin/app';
import { getAuth as getAdminAuth } from 'firebase-admin/auth';
import { getFirestore as getAdminFirestore } from 'firebase-admin/firestore';
import {
  externalSearchLinks,
  findRelationship,
  getPersonDetail,
  loadPedigree,
  searchPeople,
} from './lib/graph.mjs';
import { askTreeQuestion, generateDailyStoryForMember } from './lib/ai.mjs';
import { DEFAULT_DRIVE_FILE_ID, GenealogySyncManager } from './lib/driveSync.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const firebaseConfig = JSON.parse(
  fs.readFileSync(path.join(__dirname, 'firebase-applet-config.json'), 'utf8'),
);

const adminApp =
  getApps()[0] ||
  initAdminApp({
    projectId: firebaseConfig.projectId,
  });

const adminAuth = getAdminAuth(adminApp);
const db = getAdminFirestore(adminApp, firebaseConfig.firestoreDatabaseId);

const OWNER_EMAIL = (process.env.OWNER_EMAIL || 'lnjefford@gmail.com').trim().toLowerCase();
const SERVICE_ACCOUNT_EMAIL =
  process.env.DRIVE_SERVICE_ACCOUNT_EMAIL ||
  `${firebaseConfig.projectNumber}-compute@developer.gserviceaccount.com`;
const SYNC_INTERVAL_MS = 15 * 60 * 1000;

function emailDocId(email) {
  return encodeURIComponent((email || '').trim().toLowerCase());
}

function todayIsoDate() {
  const now = new Date();
  const y = now.getUTCFullYear();
  const m = String(now.getUTCMonth() + 1).padStart(2, '0');
  const d = String(now.getUTCDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

async function getSiteConfig() {
  const ref = db.collection('siteConfig').doc('settings');
  const snap = await ref.get();
  if (snap.exists) {
    const data = snap.data();
    return {
      ownerEmail: OWNER_EMAIL,
      driveFileId: data.driveFileId || DEFAULT_DRIVE_FILE_ID,
      driveFileName: data.driveFileName || 'DraftingRoom5-Genealogy-Backup.gdz',
      driveModifiedTime: data.driveModifiedTime || '',
      lastSyncAtMillis: data.lastSyncAtMillis || 0,
      syncState: data.syncState || 'idle',
      lastSyncError: data.lastSyncError || '',
      personCount: data.personCount || 0,
      familyCount: data.familyCount || 0,
      sourceCount: data.sourceCount || 0,
      mediaCount: data.mediaCount || 0,
      maxExtraStoriesPerDay: Number.isFinite(data.maxExtraStoriesPerDay) ? data.maxExtraStoriesPerDay : 5,
      maxQuestionsPerDay: Number.isFinite(data.maxQuestionsPerDay) ? data.maxQuestionsPerDay : 20,
      hasGeminiKey: Boolean(process.env.GEMINI_API_KEY || data.hasGeminiKey),
      updatedAtMillis: data.updatedAtMillis || Date.now(),
    };
  }
  const initial = {
    ownerEmail: OWNER_EMAIL,
    driveFileId: DEFAULT_DRIVE_FILE_ID,
    driveFileName: 'DraftingRoom5-Genealogy-Backup.gdz',
    driveModifiedTime: '',
    lastSyncAtMillis: 0,
    syncState: 'idle',
    lastSyncError: '',
    personCount: 0,
    familyCount: 0,
    sourceCount: 0,
    mediaCount: 0,
    maxExtraStoriesPerDay: 5,
    maxQuestionsPerDay: 20,
    hasGeminiKey: Boolean(process.env.GEMINI_API_KEY),
    updatedAtMillis: Date.now(),
  };
  await ref.set(initial, { merge: true });
  return initial;
}

async function ensureOwnerAllowlisted() {
  const ref = db.collection('allowlist').doc(emailDocId(OWNER_EMAIL));
  const snap = await ref.get();
  if (!snap.exists) {
    await ref.set({
      email: OWNER_EMAIL,
      label: 'Tree Owner',
      active: true,
      addedBy: OWNER_EMAIL,
      addedAtMillis: Date.now(),
    });
  }
}

async function resolveGeminiApiKey() {
  if (process.env.GEMINI_API_KEY && process.env.GEMINI_API_KEY.trim()) {
    return process.env.GEMINI_API_KEY.trim();
  }
  try {
    const snap = await db.collection('serverSecrets').doc('gemini').get();
    if (snap.exists && typeof snap.data()?.apiKey === 'string' && snap.data().apiKey.trim()) {
      return snap.data().apiKey.trim();
    }
  } catch {
    // Ignore read errors
  }
  return null;
}

const syncManager = new GenealogySyncManager({
  onStatusUpdated: async (status) => {
    try {
      await db.collection('siteConfig').doc('settings').set(
        {
          ownerEmail: OWNER_EMAIL,
          driveFileId: status.driveFileId,
          driveFileName: status.driveFileName,
          driveModifiedTime: status.driveModifiedTime,
          lastSyncAtMillis: status.lastSyncAtMillis,
          syncState: status.syncState,
          lastSyncError: status.lastSyncError || '',
          personCount: status.personCount || 0,
          familyCount: status.familyCount || 0,
          sourceCount: status.sourceCount || 0,
          mediaCount: status.mediaCount || 0,
          updatedAtMillis: Date.now(),
        },
        { merge: true },
      );
    } catch (err) {
      console.error('Failed to persist sync status to Firestore:', err);
    }
  },
});

async function isEmailAllowed(email) {
  const normalized = (email || '').trim().toLowerCase();
  if (!normalized) return false;
  if (normalized === OWNER_EMAIL) return true;
  const snap = await db.collection('allowlist').doc(emailDocId(normalized)).get();
  return snap.exists && snap.data()?.active === true;
}

async function requireAuth(req, res, next) {
  try {
    const header = req.headers.authorization || '';
    const token = header.startsWith('Bearer ') ? header.slice(7).trim() : '';
    if (!token) {
      res.status(401).json({ error: 'Authentication required.' });
      return;
    }
    const decoded = await adminAuth.verifyIdToken(token);
    const email = (decoded.email || '').trim().toLowerCase();
    req.user = {
      uid: decoded.uid,
      email,
      displayName: decoded.name || email.split('@')[0] || 'Family Member',
      isOwner: email === OWNER_EMAIL,
    };
    next();
  } catch (err) {
    res.status(401).json({ error: 'Invalid or expired sign-in token.' });
  }
}

async function requireAllowed(req, res, next) {
  try {
    const allowed = await isEmailAllowed(req.user.email);
    if (!allowed) {
      res.status(403).json({
        error: 'Your email address is not on the family allowlist yet.',
        code: 'NOT_ALLOWLISTED',
      });
      return;
    }
    next();
  } catch (err) {
    res.status(500).json({ error: 'Could not verify family access.' });
  }
}

function requireOwner(req, res, next) {
  if (!req.user?.isOwner) {
    res.status(403).json({ error: 'Owner access required.' });
    return;
  }
  next();
}

async function getMemberProfile(uid) {
  const snap = await db.collection('memberProfiles').doc(uid).get();
  return snap.exists ? snap.data() : null;
}

async function getTodayUsage(uid, dateIso) {
  const docId = `${uid}_${dateIso}`;
  const snap = await db.collection('aiUsage').doc(docId).get();
  if (!snap.exists) {
    return { ownerId: uid, dateIso, extraStoriesGenerated: 0, questionsAsked: 0 };
  }
  const d = snap.data();
  return {
    ownerId: uid,
    dateIso,
    extraStoriesGenerated: Number(d.extraStoriesGenerated || 0),
    questionsAsked: Number(d.questionsAsked || 0),
  };
}

async function incrementUsage(uid, dateIso, field) {
  const docId = `${uid}_${dateIso}`;
  const ref = db.collection('aiUsage').doc(docId);
  await db.runTransaction(async (tx) => {
    const snap = await tx.get(ref);
    const cur = snap.exists
      ? snap.data()
      : { ownerId: uid, dateIso, extraStoriesGenerated: 0, questionsAsked: 0 };
    const nextVal = Number(cur[field] || 0) + 1;
    tx.set(
      ref,
      {
        ownerId: uid,
        dateIso,
        extraStoriesGenerated: field === 'extraStoriesGenerated' ? nextVal : Number(cur.extraStoriesGenerated || 0),
        questionsAsked: field === 'questionsAsked' ? nextVal : Number(cur.questionsAsked || 0),
        updatedAtMillis: Date.now(),
      },
      { merge: true },
    );
  });
}

let startupBootstrapPromise = null;
let lastColdRetryAtMillis = 0;

async function ensureTreeReady(driveFileId = null) {
  if (syncManager.getStore()) return syncManager.getStore();
  if (startupBootstrapPromise) {
    await startupBootstrapPromise;
    if (syncManager.getStore()) return syncManager.getStore();
  }
  if (syncManager.syncInFlight) {
    await syncManager.syncInFlight;
    return syncManager.getStore();
  }
  const now = Date.now();
  if (now - lastColdRetryAtMillis >= 15000) {
    lastColdRetryAtMillis = now;
    try {
      const targetId = driveFileId || (await getSiteConfig()).driveFileId;
      await syncManager.syncFromDrive(targetId, { force: false });
    } catch (err) {
      console.error('On-demand Drive sync retry error:', err);
    }
  }
  return syncManager.getStore();
}

const app = express();
app.use(express.json({ limit: '2mb' }));

// Public health check
app.get('/api/health', (_req, res) => {
  res.json({ ok: true, treeLoaded: Boolean(syncManager.getStore()) });
});

// Session bootstrap (checks allowlist status without returning tree data if not allowed)
app.get('/api/session', requireAuth, async (req, res) => {
  try {
    const allowed = await isEmailAllowed(req.user.email);
    const config = await getSiteConfig();
    if (!allowed) {
      res.json({
        allowed: false,
        isOwner: false,
        email: req.user.email,
        displayName: req.user.displayName,
      });
      return;
    }

    await ensureTreeReady(config.driveFileId);
    const profile = await getMemberProfile(req.user.uid);
    const dateIso = todayIsoDate();
    const usageToday = await getTodayUsage(req.user.uid, dateIso);
    const apiKey = await resolveGeminiApiKey();

    res.json({
      allowed: true,
      isOwner: req.user.isOwner,
      email: req.user.email,
      displayName: req.user.displayName,
      profile,
      syncStatus: syncManager.getStatus(),
      hasGeminiKey: Boolean(apiKey),
      caps: {
        maxExtraStoriesPerDay: config.maxExtraStoriesPerDay,
        maxQuestionsPerDay: config.maxQuestionsPerDay,
      },
      usageToday,
      ...(req.user.isOwner ? { serviceAccountEmail: SERVICE_ACCOUNT_EMAIL } : {}),
    });
  } catch (err) {
    console.error('/api/session error:', err);
    res.status(500).json({ error: 'Failed to load session.' });
  }
});

// Save "Who am I?" selection
app.post('/api/profile/home', requireAuth, requireAllowed, async (req, res) => {
  try {
    const store = await ensureTreeReady();
    if (!store) {
      res.status(503).json({ error: 'The family tree is still syncing from Google Drive.' });
      return;
    }
    const personId = String(req.body?.personId || '').trim();
    const person = store.people.get(personId);
    if (!person) {
      res.status(404).json({ error: 'Selected person was not found in the tree.' });
      return;
    }
    const profile = {
      ownerId: req.user.uid,
      email: req.user.email,
      displayName: req.user.displayName,
      homePersonId: person.id,
      homePersonName: person.fullName,
      updatedAtMillis: Date.now(),
    };
    await db.collection('memberProfiles').doc(req.user.uid).set(profile, { merge: true });
    res.json({ profile });
  } catch (err) {
    console.error('/api/profile/home error:', err);
    res.status(500).json({ error: 'Could not save your selected identity.' });
  }
});

// 3-generation pedigree + focus detail for Tree tab
app.get('/api/tree', requireAuth, requireAllowed, async (req, res) => {
  try {
    const store = await ensureTreeReady();
    if (!store) {
      res.json({ loaded: false, syncStatus: syncManager.getStatus() });
      return;
    }
    const profile = await getMemberProfile(req.user.uid);
    const requestedRoot = typeof req.query.rootId === 'string' ? req.query.rootId.trim() : '';
    const activeRoot =
      (requestedRoot && store.people.has(requestedRoot) ? requestedRoot : null) ||
      (profile?.homePersonId && store.people.has(profile.homePersonId) ? profile.homePersonId : null) ||
      store.people.keys().next().value ||
      null;

    const pedigree = activeRoot ? loadPedigree(store, activeRoot, 3) : null;
    const focusDetail = activeRoot ? getPersonDetail(store, activeRoot) : null;
    res.json({
      loaded: true,
      homePersonId: profile?.homePersonId || null,
      activeRootId: activeRoot,
      pedigree,
      focusDetail: focusDetail
        ? {
            person: focusDetail.person,
            spouseGroups: focusDetail.spouseGroups,
          }
        : null,
      stats: store.stats,
    });
  } catch (err) {
    console.error('/api/tree error:', err);
    res.status(500).json({ error: 'Could not load pedigree tree.' });
  }
});

// Instant people search
app.get('/api/search', requireAuth, requireAllowed, async (req, res) => {
  try {
    const store = await ensureTreeReady();
    if (!store) {
      res.json({ results: [], loaded: false });
      return;
    }
    const q = typeof req.query.q === 'string' ? req.query.q : '';
    const limit = Math.min(80, Math.max(1, Number(req.query.limit || 40)));
    const results = searchPeople(store, q, limit);
    res.json({ results, loaded: true });
  } catch (err) {
    console.error('/api/search error:', err);
    res.status(500).json({ error: 'Search failed.' });
  }
});

// Full read-only person detail + relationship from signed-in family member
app.get('/api/person/:id', requireAuth, requireAllowed, async (req, res) => {
  try {
    const store = await ensureTreeReady();
    if (!store) {
      res.status(503).json({ error: 'Family tree has not loaded yet.' });
      return;
    }
    const personId = decodeURIComponent(req.params.id);
    const detail = getPersonDetail(store, personId);
    if (!detail) {
      res.status(404).json({ error: 'Person not found in the family tree.' });
      return;
    }
    const profile = await getMemberProfile(req.user.uid);
    const homeId = profile?.homePersonId || null;
    const relationship = homeId ? findRelationship(store, homeId, personId) : null;
    res.json({
      detail,
      relationship,
      isHome: homeId === personId,
      externalLinks: externalSearchLinks(detail.person),
    });
  } catch (err) {
    console.error('/api/person error:', err);
    res.status(500).json({ error: 'Could not load person profile.' });
  }
});

// Authenticated media serving (extracted portraits & photos from .gdz)
app.get('/api/media/:fileName', requireAuth, requireAllowed, async (req, res) => {
  const store = await ensureTreeReady();
  if (!store) {
    res.status(404).end();
    return;
  }
  const safeName = path.basename(decodeURIComponent(req.params.fileName || '')).toLowerCase();
  const asset = store.mediaAssets.get(safeName);
  if (!asset) {
    res.status(404).end();
    return;
  }
  res.setHeader('Content-Type', asset.mimeType);
  res.setHeader('Cache-Control', 'private, max-age=3600');
  res.send(asset.data);
});

// Authenticated archived source reader content
app.get('/api/source/:id/content', requireAuth, requireAllowed, async (req, res) => {
  const store = await ensureTreeReady();
  if (!store) {
    res.status(404).json({ error: 'Tree not loaded.' });
    return;
  }
  const sourceId = decodeURIComponent(req.params.id);
  const src = store.sources.get(sourceId);
  if (!src) {
    res.status(404).json({ error: 'Source not found.' });
    return;
  }
  if (src.archiveFileName) {
    const asset = store.sourceAssets.get(src.archiveFileName.toLowerCase());
    if (asset) {
      const isHtml = asset.mimeType === 'text/html';
      const isText = asset.mimeType.startsWith('text/') || asset.mimeType === 'application/json';
      if (isHtml || isText) {
        const text = asset.data.toString('utf8').slice(0, 60000);
        res.json({
          source: src,
          kind: isHtml ? 'html' : 'text',
          content: text,
        });
        return;
      }
      res.json({
        source: src,
        kind: 'binary',
        content: `Saved archived file: ${asset.fileName} (${Math.round(asset.data.length / 1024)} KB)`,
      });
      return;
    }
  }
  res.json({
    source: src,
    kind: 'excerpt',
    content: src.excerpt || 'Source linked to this profile.',
  });
});

// AI Tree Question Answering
app.post('/api/ai/ask', requireAuth, requireAllowed, async (req, res) => {
  try {
    const store = await ensureTreeReady();
    if (!store) {
      res.status(503).json({ error: 'Family tree has not loaded yet.' });
      return;
    }
    const question = String(req.body?.question || '').trim().slice(0, 500);
    if (!question) {
      res.status(400).json({ error: 'Enter a question about your family tree.' });
      return;
    }

    const config = await getSiteConfig();
    const dateIso = todayIsoDate();
    const usage = await getTodayUsage(req.user.uid, dateIso);
    if (usage.questionsAsked >= config.maxQuestionsPerDay) {
      res.status(429).json({
        error: `Daily AI search limit reached (${config.maxQuestionsPerDay} questions per day). Try again tomorrow!`,
      });
      return;
    }

    const profile = await getMemberProfile(req.user.uid);
    const homePersonId = profile?.homePersonId || null;
    const apiKey = await resolveGeminiApiKey();

    const result = await askTreeQuestion(store, homePersonId, question, apiKey);
    if (result.error) {
      res.status(400).json(result);
      return;
    }

    await incrementUsage(req.user.uid, dateIso, 'questionsAsked');
    const record = {
      ownerId: req.user.uid,
      homePersonId: homePersonId || '',
      question,
      answer: result.answer,
      mentionedPeople: result.mentionedPeople || [],
      createdAtMillis: Date.now(),
    };
    await db.collection('aiQuestions').add(record);

    res.json({
      ...result,
      usageToday: { ...usage, questionsAsked: usage.questionsAsked + 1 },
    });
  } catch (err) {
    console.error('/api/ai/ask error:', err);
    res.status(500).json({ error: 'Could not answer your question right now.' });
  }
});

// Recent AI questions for caller
app.get('/api/ai/history', requireAuth, requireAllowed, async (req, res) => {
  try {
    const snap = await db
      .collection('aiQuestions')
      .where('ownerId', '==', req.user.uid)
      .limit(20)
      .get();
    const items = snap.docs
      .map((d) => ({ id: d.id, ...d.data() }))
      .sort((a, b) => (b.createdAtMillis || 0) - (a.createdAtMillis || 0))
      .slice(0, 12);
    res.json({ items });
  } catch (err) {
    console.error('/api/ai/history error:', err);
    res.status(500).json({ error: 'Could not load AI question history.' });
  }
});

// Daily Stories list (auto-generates today's story for caller if missing)
app.get('/api/stories', requireAuth, requireAllowed, async (req, res) => {
  try {
    const snap = await db
      .collection('dailyStories')
      .where('ownerId', '==', req.user.uid)
      .limit(80)
      .get();
    const stories = snap.docs
      .map((d) => ({ id: d.id, ...d.data() }))
      .sort((a, b) => (b.createdAtMillis || 0) - (a.createdAtMillis || 0));

    const dateIso = todayIsoDate();
    const store = await ensureTreeReady();
    const profile = await getMemberProfile(req.user.uid);
    const hasToday = stories.some((s) => s.storyDate === dateIso);

    if (!hasToday && store && profile?.homePersonId) {
      const exclude = new Set(stories.map((s) => s.personId));
      const apiKey = await resolveGeminiApiKey();
      const created = await generateDailyStoryForMember({
        store,
        ownerId: req.user.uid,
        homePersonId: profile.homePersonId,
        dateIso,
        excludePersonIds: exclude,
        apiKey,
      });
      if (created) {
        await db.collection('dailyStories').doc(created.id).set(created);
        stories.unshift(created);
      }
    }

    res.json({ stories: stories.slice(0, 60) });
  } catch (err) {
    console.error('/api/stories error:', err);
    res.status(500).json({ error: 'Could not load daily stories.' });
  }
});

// Generate an extra personalized story
app.post('/api/stories/generate', requireAuth, requireAllowed, async (req, res) => {
  try {
    const store = await ensureTreeReady();
    if (!store) {
      res.status(503).json({ error: 'Family tree has not loaded yet.' });
      return;
    }
    const profile = await getMemberProfile(req.user.uid);
    if (!profile?.homePersonId) {
      res.status(400).json({ error: 'Please select who you are in the family tree first.' });
      return;
    }
    const config = await getSiteConfig();
    const dateIso = todayIsoDate();
    const usage = await getTodayUsage(req.user.uid, dateIso);
    if (usage.extraStoriesGenerated >= config.maxExtraStoriesPerDay) {
      res.status(429).json({
        error: `Daily limit reached (${config.maxExtraStoriesPerDay} extra stories per day). Come back tomorrow for a fresh story!`,
      });
      return;
    }

    const snap = await db
      .collection('dailyStories')
      .where('ownerId', '==', req.user.uid)
      .limit(120)
      .get();
    const exclude = new Set(snap.docs.map((d) => d.data().personId));
    const apiKey = await resolveGeminiApiKey();

    const created = await generateDailyStoryForMember({
      store,
      ownerId: req.user.uid,
      homePersonId: profile.homePersonId,
      dateIso,
      excludePersonIds: exclude,
      apiKey,
    });
    if (!created) {
      res.status(404).json({ error: 'No additional ancestors with biography notes were found.' });
      return;
    }

    await db.collection('dailyStories').doc(created.id).set(created);
    await incrementUsage(req.user.uid, dateIso, 'extraStoriesGenerated');

    res.json({
      story: created,
      usageToday: { ...usage, extraStoriesGenerated: usage.extraStoriesGenerated + 1 },
    });
  } catch (err) {
    console.error('/api/stories/generate error:', err);
    res.status(500).json({ error: 'Could not generate a new story right now.' });
  }
});

// Delete one of caller's own stories
app.delete('/api/stories/:id', requireAuth, requireAllowed, async (req, res) => {
  try {
    const storyId = req.params.id;
    const ref = db.collection('dailyStories').doc(storyId);
    const snap = await ref.get();
    if (!snap.exists) {
      res.status(404).json({ error: 'Story not found.' });
      return;
    }
    if (snap.data()?.ownerId !== req.user.uid) {
      res.status(403).json({ error: 'You can only remove your own stories.' });
      return;
    }
    await ref.delete();
    res.json({ ok: true });
  } catch (err) {
    console.error('DELETE /api/stories error:', err);
    res.status(500).json({ error: 'Could not delete story.' });
  }
});

// ---------------- Owner-Only Admin Routes ----------------

app.get('/api/admin/overview', requireAuth, requireOwner, async (_req, res) => {
  try {
    const [config, allowSnap, profilesSnap, apiKey] = await Promise.all([
      getSiteConfig(),
      db.collection('allowlist').limit(200).get(),
      db.collection('memberProfiles').limit(200).get(),
      resolveGeminiApiKey(),
    ]);
    const allowlist = allowSnap.docs
      .map((d) => ({ id: d.id, ...d.data() }))
      .sort((a, b) => (a.email || '').localeCompare(b.email || ''));
    const profiles = profilesSnap.docs
      .map((d) => ({ id: d.id, ...d.data() }))
      .sort((a, b) => (b.updatedAtMillis || 0) - (a.updatedAtMillis || 0));

    res.json({
      config: { ...config, hasGeminiKey: Boolean(apiKey) },
      syncStatus: syncManager.getStatus(),
      serviceAccountEmail: SERVICE_ACCOUNT_EMAIL,
      allowlist,
      profiles,
    });
  } catch (err) {
    console.error('/api/admin/overview error:', err);
    res.status(500).json({ error: 'Could not load admin overview.' });
  }
});

app.post('/api/admin/allowlist', requireAuth, requireOwner, async (req, res) => {
  try {
    const rawEmail = String(req.body?.email || '').trim().toLowerCase();
    const label = String(req.body?.label || '').trim().slice(0, 120);
    const active = req.body?.active !== false;
    if (!rawEmail || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(rawEmail)) {
      res.status(400).json({ error: 'Enter a valid email address.' });
      return;
    }
    const id = emailDocId(rawEmail);
    const entry = {
      email: rawEmail,
      label: label || rawEmail.split('@')[0],
      active: rawEmail === OWNER_EMAIL ? true : active,
      addedBy: req.user.email,
      addedAtMillis: Date.now(),
    };
    await db.collection('allowlist').doc(id).set(entry, { merge: true });
    res.json({ entry: { id, ...entry } });
  } catch (err) {
    console.error('POST /api/admin/allowlist error:', err);
    res.status(500).json({ error: 'Could not update family allowlist.' });
  }
});

app.delete('/api/admin/allowlist/:id', requireAuth, requireOwner, async (req, res) => {
  try {
    const id = req.params.id;
    if (id === emailDocId(OWNER_EMAIL)) {
      res.status(400).json({ error: 'The owner email cannot be removed.' });
      return;
    }
    await db.collection('allowlist').doc(id).delete();
    res.json({ ok: true });
  } catch (err) {
    console.error('DELETE /api/admin/allowlist error:', err);
    res.status(500).json({ error: 'Could not remove allowlist entry.' });
  }
});

app.post('/api/admin/settings', requireAuth, requireOwner, async (req, res) => {
  try {
    const updates = { updatedAtMillis: Date.now() };
    if (typeof req.body?.driveFileId === 'string' && req.body.driveFileId.trim()) {
      updates.driveFileId = req.body.driveFileId.trim().slice(0, 128);
    }
    if (req.body?.maxExtraStoriesPerDay != null) {
      const n = Number(req.body.maxExtraStoriesPerDay);
      if (Number.isFinite(n) && n >= 0 && n <= 50) updates.maxExtraStoriesPerDay = Math.round(n);
    }
    if (req.body?.maxQuestionsPerDay != null) {
      const n = Number(req.body.maxQuestionsPerDay);
      if (Number.isFinite(n) && n >= 1 && n <= 200) updates.maxQuestionsPerDay = Math.round(n);
    }
    if (typeof req.body?.geminiApiKey === 'string') {
      const trimmedKey = req.body.geminiApiKey.trim();
      if (trimmedKey) {
        await db.collection('serverSecrets').doc('gemini').set({
          apiKey: trimmedKey,
          updatedAtMillis: Date.now(),
        });
        updates.hasGeminiKey = true;
      }
    }
    if (req.body?.clearGeminiApiKey === true) {
      await db.collection('serverSecrets').doc('gemini').delete().catch(() => {});
      updates.hasGeminiKey = Boolean(process.env.GEMINI_API_KEY);
    }
    await db.collection('siteConfig').doc('settings').set(updates, { merge: true });
    const config = await getSiteConfig();
    res.json({ config });
  } catch (err) {
    console.error('POST /api/admin/settings error:', err);
    res.status(500).json({ error: 'Could not save settings.' });
  }
});

app.post('/api/admin/sync', requireAuth, requireOwner, async (_req, res) => {
  try {
    const config = await getSiteConfig();
    const status = await syncManager.syncFromDrive(config.driveFileId, { force: true });
    res.json({ syncStatus: status });
  } catch (err) {
    console.error('POST /api/admin/sync error:', err);
    res.status(500).json({ error: 'Drive sync failed.' });
  }
});

app.post(
  '/api/admin/upload',
  requireAuth,
  requireOwner,
  express.raw({ type: '*/*', limit: '60mb' }),
  async (req, res) => {
    try {
      if (!Buffer.isBuffer(req.body) || req.body.length === 0) {
        res.status(400).json({ error: 'Upload a .gdz or .ged backup file.' });
        return;
      }
      const fileName = String(req.headers['x-file-name'] || 'DraftingRoom5-Genealogy-Backup.gdz').slice(0, 180);
      const status = await syncManager.loadFromUploadedBuffer(req.body, fileName);
      res.json({ syncStatus: status });
    } catch (err) {
      console.error('POST /api/admin/upload error:', err);
      res.status(400).json({ error: err instanceof Error ? err.message : 'Could not parse backup file.' });
    }
  },
);

// Serve built frontend static files
const distDir = path.join(__dirname, 'dist');
app.use(express.static(distDir));
app.get('*', (req, res, next) => {
  if (req.path.startsWith('/api/')) return next();
  const indexHtml = path.join(distDir, 'index.html');
  if (fs.existsSync(indexHtml)) {
    res.sendFile(indexHtml);
  } else {
    res.status(503).send('Frontend bundle is not built yet.');
  }
});

const port = Number(process.env.PORT || 8080);
const host = process.env.K_SERVICE ? '0.0.0.0' : '127.0.0.1';

app.listen(port, host, () => {
  console.log(`DraftingRoom5 Genealogy listening on http://localhost:${port}`);
  startupBootstrapPromise = (async () => {
    try {
      await ensureOwnerAllowlisted();
      await syncManager.loadFromLocalCacheIfPresent();
      const config = await getSiteConfig();
      await syncManager.syncFromDrive(config.driveFileId, { force: false });
    } catch (err) {
      console.error('Startup bootstrap warning:', err);
    } finally {
      startupBootstrapPromise = null;
    }
  })();

  setInterval(async () => {
    try {
      const config = await getSiteConfig();
      await syncManager.syncFromDrive(config.driveFileId, { force: false });
    } catch (err) {
      console.error('Periodic Drive sync error:', err);
    }
  }, SYNC_INTERVAL_MS);
});
