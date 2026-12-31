import React, { useCallback, useEffect, useState } from 'react';
import { onAuthStateChanged, signOut, type User } from 'firebase/auth';
import { collection, doc, onSnapshot, query as fsQuery, where, type Unsubscribe } from 'firebase/firestore';
import {
  BookOpen,
  GitBranch,
  LogOut,
  Search,
  Settings,
  UserCheck,
  X,
} from 'lucide-react';
import { apiFetch } from './api';
import { auth, db, handleFirestoreError, OperationType } from './firebase';
import type {
  DailyFamilyStory,
  GenealogyPerson,
  GenealogySpouseGroup,
  MemberProfile,
  PedigreeNode,
  SessionInfo,
  TreeQuestionAnswer,
} from './types';
import { AdminPanel } from './components/AdminPanel';
import { IdentityPickerModal } from './components/IdentityPickerModal';
import { PersonProfileView } from './components/PersonProfileView';
import { SearchOverlay } from './components/SearchOverlay';
import { SignInScreen } from './components/SignInScreen';
import { StoriesTab } from './components/StoriesTab';
import { TreeTab } from './components/TreeTab';

type WorkspaceTab = 'tree' | 'stories';

export default function App() {
  const [authReady, setAuthReady] = useState(false);
  const [user, setUser] = useState<User | null>(null);
  const [session, setSession] = useState<SessionInfo | null>(null);
  const [sessionError, setSessionError] = useState<string | null>(null);

  const [selectedTab, setSelectedTab] = useState<WorkspaceTab>('tree');
  const [activePersonId, setActivePersonId] = useState<string | null>(null);
  const [adminOpen, setAdminOpen] = useState(false);
  const [pickerOpen, setPickerOpen] = useState(false);

  const [treeRootId, setTreeRootId] = useState<string | null>(null);
  const [pedigree, setPedigree] = useState<PedigreeNode | null>(null);
  const [spouseGroups, setSpouseGroups] = useState<GenealogySpouseGroup[]>([]);
  const [treeLoading, setTreeLoading] = useState(false);

  const [stories, setStories] = useState<DailyFamilyStory[]>([]);
  const [storyBusy, setStoryBusy] = useState(false);
  const [storyError, setStoryError] = useState<string | null>(null);

  const [searchQuery, setSearchQuery] = useState('');
  const [searchResults, setSearchResults] = useState<GenealogyPerson[]>([]);
  const [searching, setSearching] = useState(false);
  const [aiAnswer, setAiAnswer] = useState<TreeQuestionAnswer | null>(null);
  const [aiBusy, setAiBusy] = useState(false);

  const loadSession = useCallback(async () => {
    if (!auth.currentUser) return null;
    setSessionError(null);
    try {
      const info = await apiFetch<SessionInfo>('/api/session');
      setSession(info);
      if (info.allowed && info.syncStatus?.loaded && !info.profile?.homePersonId) {
        setPickerOpen(true);
      }
      return info;
    } catch (err) {
      setSessionError(err instanceof Error ? err.message : 'Could not load session.');
      return null;
    }
  }, []);

  const loadTree = useCallback(async (rootId?: string | null) => {
    if (!auth.currentUser) return;
    setTreeLoading(true);
    try {
      const suffix = rootId ? `?rootId=${encodeURIComponent(rootId)}` : '';
      const res = await apiFetch<{
        loaded: boolean;
        activeRootId?: string | null;
        pedigree?: PedigreeNode | null;
        focusDetail?: { spouseGroups: GenealogySpouseGroup[] } | null;
      }>(`/api/tree${suffix}`);
      setPedigree(res.pedigree || null);
      setSpouseGroups(res.focusDetail?.spouseGroups || []);
    } catch {
      // Handled gracefully in UI
    } finally {
      setTreeLoading(false);
    }
  }, []);

  const loadStories = useCallback(async () => {
    if (!auth.currentUser) return;
    setStoryBusy(true);
    setStoryError(null);
    try {
      const res = await apiFetch<{ stories: DailyFamilyStory[] }>('/api/stories');
      setStories(res.stories || []);
    } catch (err) {
      setStoryError(err instanceof Error ? err.message : 'Could not load daily stories.');
    } finally {
      setStoryBusy(false);
    }
  }, []);

  // Auth listener + scoped Firestore realtime subscriptions
  useEffect(() => {
    let unsubProfile: Unsubscribe | null = null;
    let unsubStories: Unsubscribe | null = null;

    const cleanupListeners = () => {
      unsubProfile?.();
      unsubProfile = null;
      unsubStories?.();
      unsubStories = null;
    };

    const unsubAuth = onAuthStateChanged(auth, async (nextUser) => {
      cleanupListeners();
      setUser(nextUser);
      setAuthReady(true);
      if (!nextUser) {
        setSession(null);
        setPedigree(null);
        setStories([]);
        setActivePersonId(null);
        setAdminOpen(false);
        setPickerOpen(false);
        return;
      }

      const info = await loadSession();
      if (!info?.allowed) return;

      // Subscribe to caller's own profile in Firestore
      unsubProfile = onSnapshot(
        doc(db, 'memberProfiles', nextUser.uid),
        (snap) => {
          if (snap.exists()) {
            const prof = snap.data() as MemberProfile;
            setSession((prev) => (prev ? { ...prev, profile: prof } : prev));
          }
        },
        (err) => {
          try {
            handleFirestoreError(err, OperationType.GET, `memberProfiles/${nextUser.uid}`);
          } catch {
            // Structured error already logged
          }
        },
      );

      // Subscribe to caller's own daily stories in Firestore
      const storiesQ = fsQuery(collection(db, 'dailyStories'), where('ownerId', '==', nextUser.uid));
      unsubStories = onSnapshot(
        storiesQ,
        (snap) => {
          const items = snap.docs
            .map((d) => ({ id: d.id, ...(d.data() as Omit<DailyFamilyStory, 'id'>) }))
            .sort((a, b) => (b.createdAtMillis || 0) - (a.createdAtMillis || 0));
          if (items.length > 0) setStories(items);
        },
        (err) => {
          try {
            handleFirestoreError(err, OperationType.LIST, 'dailyStories');
          } catch {
            // Structured error already logged
          }
        },
      );

      if (info.syncStatus?.loaded) {
        await loadTree(info.profile?.homePersonId || null);
        if (info.profile?.homePersonId) {
          loadStories();
        }
      }
    });

    return () => {
      cleanupListeners();
      unsubAuth();
    };
  }, [loadSession, loadStories, loadTree]);

  // Reload tree whenever treeRootId changes
  useEffect(() => {
    if (session?.allowed && session.syncStatus?.loaded && treeRootId) {
      loadTree(treeRootId);
    }
  }, [treeRootId, session?.allowed, session?.syncStatus?.loaded, loadTree]);

  // If the backend is still finishing a cold-start Drive sync, re-check automatically
  useEffect(() => {
    const state = session?.syncStatus?.syncState;
    if (!session?.allowed || session.syncStatus?.loaded || (state !== 'syncing' && state !== 'idle')) {
      return;
    }
    const timer = window.setTimeout(async () => {
      const info = await loadSession();
      if (info?.syncStatus?.loaded) {
        await loadTree(info.profile?.homePersonId || null);
        if (info.profile?.homePersonId) {
          loadStories();
        }
      }
    }, 2500);
    return () => window.clearTimeout(timer);
  }, [session?.allowed, session?.syncStatus?.loaded, session?.syncStatus?.syncState, loadSession, loadTree, loadStories]);

  // Instant debounced people search
  useEffect(() => {
    const trimmed = searchQuery.trim();
    if (!trimmed) {
      setSearchResults([]);
      setAiAnswer(null);
      return;
    }
    setAiAnswer(null);
    const timer = window.setTimeout(async () => {
      setSearching(true);
      try {
        const res = await apiFetch<{ results: GenealogyPerson[] }>(
          `/api/search?q=${encodeURIComponent(trimmed)}&limit=40`,
        );
        setSearchResults(res.results || []);
      } catch {
        setSearchResults([]);
      } finally {
        setSearching(false);
      }
    }, 170);
    return () => window.clearTimeout(timer);
  }, [searchQuery]);

  const handleSelectIdentity = async (person: GenealogyPerson) => {
    const res = await apiFetch<{ profile: MemberProfile }>('/api/profile/home', {
      method: 'POST',
      body: JSON.stringify({ personId: person.id }),
    });
    setSession((prev) => (prev ? { ...prev, profile: res.profile } : prev));
    setTreeRootId(person.id);
    await loadTree(person.id);
    await loadStories();
  };

  const handleAskAi = async () => {
    const q = searchQuery.trim();
    if (!q || aiBusy) return;
    setAiBusy(true);
    setAiAnswer(null);
    try {
      const res = await apiFetch<TreeQuestionAnswer & { usageToday?: { extraStoriesGenerated: number; questionsAsked: number } }>(
        '/api/ai/ask',
        {
          method: 'POST',
          body: JSON.stringify({ question: q }),
        },
      );
      setAiAnswer(res);
      if (res.usageToday) {
        setSession((prev) => (prev ? { ...prev, usageToday: res.usageToday } : prev));
      }
    } catch (err) {
      setAiAnswer({
        answer: '',
        mentionedPeople: [],
        error: err instanceof Error ? err.message : 'Could not answer your question.',
      });
    } finally {
      setAiBusy(false);
    }
  };

  const handleGenerateStory = async () => {
    if (storyBusy) return;
    setStoryBusy(true);
    setStoryError(null);
    try {
      const res = await apiFetch<{
        story: DailyFamilyStory;
        usageToday?: { extraStoriesGenerated: number; questionsAsked: number };
      }>('/api/stories/generate', { method: 'POST' });
      setStories((prev) => [res.story, ...prev.filter((s) => s.id !== res.story.id)]);
      if (res.usageToday) {
        setSession((prev) => (prev ? { ...prev, usageToday: res.usageToday } : prev));
      }
    } catch (err) {
      setStoryError(err instanceof Error ? err.message : 'Could not generate a new story.');
    } finally {
      setStoryBusy(false);
    }
  };

  const handleDeleteStory = async (storyId: string) => {
    try {
      await apiFetch(`/api/stories/${encodeURIComponent(storyId)}`, { method: 'DELETE' });
      setStories((prev) => prev.filter((s) => s.id !== storyId));
    } catch (err) {
      setStoryError(err instanceof Error ? err.message : 'Could not remove story.');
    }
  };

  const handleRefreshAfterAdmin = async () => {
    const info = await loadSession();
    if (info?.syncStatus?.loaded) {
      await loadTree(info.profile?.homePersonId || null);
    }
  };

  if (!authReady || (user && !session && !sessionError)) {
    return (
      <div className="auth-center">
        <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          <div className="spinner" />
          <span className="muted">Opening family genealogy archive…</span>
        </div>
      </div>
    );
  }

  if (!user) {
    return <SignInScreen errorMessage={sessionError} />;
  }

  if (session && !session.allowed) {
    return <SignInScreen notAllowlistedEmail={session.email} />;
  }

  const homePersonId = session?.profile?.homePersonId || null;
  const homePersonName = session?.profile?.homePersonName || '';
  const maxExtraStories = session?.caps?.maxExtraStoriesPerDay ?? 5;
  const maxQuestions = session?.caps?.maxQuestionsPerDay ?? 20;
  const remainingStories = Math.max(0, maxExtraStories - (session?.usageToday?.extraStoriesGenerated ?? 0));
  const remainingQuestions = Math.max(0, maxQuestions - (session?.usageToday?.questionsAsked ?? 0));
  const treeLoaded = Boolean(session?.syncStatus?.loaded);

  return (
    <div className="app-shell">
      <header className="top-bar">
        <div
          className="brand-row"
          style={{ cursor: 'pointer' }}
          onClick={() => {
            setAdminOpen(false);
            setActivePersonId(null);
            setSearchQuery('');
          }}
        >
          <img src="/draftingroom5-icon.svg" alt="DraftingRoom5" className="brand-mark" />
          <h1 className="brand-title">Genealogy</h1>
        </div>

        <div className="top-actions">
          {treeLoaded && (
            <button
              type="button"
              className="identity-chip"
              onClick={() => setPickerOpen(true)}
              title="Switch who you are in the family tree"
            >
              <UserCheck size={14} color="#e8b86d" style={{ flexShrink: 0 }} />
              <span>{homePersonName || 'Select who you are'}</span>
            </button>
          )}
          {session?.isOwner && (
            <button
              type="button"
              className="icon-btn"
              onClick={() => {
                setAdminOpen((v) => !v);
                setActivePersonId(null);
              }}
              title="Owner Admin"
              aria-label="Owner Admin"
            >
              <Settings size={17} />
            </button>
          )}
          <button
            type="button"
            className="icon-btn"
            onClick={() => signOut(auth)}
            title="Sign out"
            aria-label="Sign out"
          >
            <LogOut size={16} />
          </button>
        </div>
      </header>

      {sessionError && (
        <div className="alert-banner" role="alert" style={{ marginTop: 14 }}>
          {sessionError}
        </div>
      )}

      {adminOpen && session?.isOwner ? (
        <AdminPanel onBack={() => setAdminOpen(false)} onSyncCompleted={handleRefreshAfterAdmin} />
      ) : !treeLoaded ? (
        <div className="section-stack">
          {session?.syncStatus?.syncState === 'syncing' || session?.syncStatus?.syncState === 'idle' ? (
            <div className="card-featured" style={{ textAlign: 'center', padding: 32 }}>
              <div style={{ display: 'flex', justifyContent: 'center', marginBottom: 14 }}>
                <div className="spinner" style={{ width: 26, height: 26 }} />
              </div>
              <div className="eyebrow">FAMILY ARCHIVE SYNC</div>
              <h2 className="brand-title" style={{ fontSize: '1.55rem', marginTop: 6 }}>
                Loading Family Tree…
              </h2>
              <p className="muted" style={{ maxWidth: 420, margin: '8px auto 0', fontSize: '0.88rem', lineHeight: 1.55 }}>
                Syncing the latest backup from Google Drive. This takes just a few seconds.
              </p>
            </div>
          ) : (
            <div className="card-featured" style={{ textAlign: 'center', padding: 28 }}>
              <div className="eyebrow">FAMILY ARCHIVE SYNC</div>
              <h2 className="brand-title" style={{ fontSize: '1.6rem', marginTop: 6 }}>
                Waiting for Family Tree Backup
              </h2>
              <p className="muted" style={{ maxWidth: 460, margin: '8px auto 16px', fontSize: '0.9rem', lineHeight: 1.55 }}>
                {session?.isOwner
                  ? session.syncStatus?.lastSyncError ||
                    'Open Owner Admin to connect your Google Drive backup file or upload DraftingRoom5-Genealogy-Backup.gdz.'
                  : 'The family tree is temporarily unavailable while syncing. Tap Retry below in a moment.'}
              </p>
              <div style={{ display: 'flex', justifyContent: 'center', gap: 10, flexWrap: 'wrap' }}>
                <button type="button" className="btn-outline" onClick={handleRefreshAfterAdmin}>
                  Retry sync
                </button>
                {session?.isOwner && (
                  <button type="button" className="btn-gold" onClick={() => setAdminOpen(true)}>
                    <Settings size={16} /> Open Owner Admin
                  </button>
                )}
              </div>
            </div>
          )}
        </div>
      ) : activePersonId ? (
        <PersonProfileView
          personId={activePersonId}
          onBack={() => setActivePersonId(null)}
          onOpenPerson={(id) => setActivePersonId(id)}
          onViewInTree={(id) => {
            setTreeRootId(id);
            setActivePersonId(null);
            setSelectedTab('tree');
            setSearchQuery('');
          }}
        />
      ) : (
        <>
          {/* Instant Search & Ask AI Bar */}
          <form
            className="search-bar-wrap"
            onSubmit={(e) => {
              e.preventDefault();
              handleAskAi();
            }}
          >
            <Search size={18} className="search-icon-left" />
            <input
              type="text"
              className="search-input"
              placeholder={`Search ${(session?.syncStatus?.personCount || 0).toLocaleString()} people or ask AI a question…`}
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
            />
            {searchQuery && (
              <button
                type="button"
                className="search-clear-btn"
                onClick={() => setSearchQuery('')}
                aria-label="Clear search"
              >
                <X size={16} />
              </button>
            )}
          </form>

          {searchQuery.trim() ? (
            <SearchOverlay
              query={searchQuery}
              results={searchResults}
              searching={searching}
              aiAnswer={aiAnswer}
              aiBusy={aiBusy}
              remainingQuestions={remainingQuestions}
              maxQuestionsPerDay={maxQuestions}
              onAskAi={handleAskAi}
              onOpenPerson={(id) => setActivePersonId(id)}
            />
          ) : (
            <>
              <div className="tabs-row" role="tablist">
                <button
                  type="button"
                  role="tab"
                  aria-selected={selectedTab === 'tree'}
                  className={`tab-pill${selectedTab === 'tree' ? ' active' : ''}`}
                  onClick={() => setSelectedTab('tree')}
                >
                  <GitBranch size={16} /> Tree
                </button>
                <button
                  type="button"
                  role="tab"
                  aria-selected={selectedTab === 'stories'}
                  className={`tab-pill${selectedTab === 'stories' ? ' active' : ''}`}
                  onClick={() => {
                    setSelectedTab('stories');
                    if (stories.length === 0 && !storyBusy) loadStories();
                  }}
                >
                  <BookOpen size={16} /> Stories
                </button>
              </div>

              {selectedTab === 'tree' ? (
                <TreeTab
                  pedigree={pedigree}
                  spouseGroups={spouseGroups}
                  homePersonId={homePersonId}
                  latestStory={stories[0] || null}
                  storyBusy={storyBusy}
                  loading={treeLoading}
                  onFocusPerson={(id) => setTreeRootId(id)}
                  onOpenPerson={(id) => setActivePersonId(id)}
                  onReturnHome={() => homePersonId && setTreeRootId(homePersonId)}
                  onOpenStories={() => setSelectedTab('stories')}
                />
              ) : (
                <StoriesTab
                  stories={stories}
                  storyBusy={storyBusy}
                  errorMessage={storyError}
                  remainingToday={remainingStories}
                  maxExtraPerDay={maxExtraStories}
                  onGenerateNew={handleGenerateStory}
                  onDeleteStory={handleDeleteStory}
                  onOpenPerson={(id) => setActivePersonId(id)}
                />
              )}
            </>
          )}
        </>
      )}

      {pickerOpen && treeLoaded && (
        <IdentityPickerModal
          currentHomeId={homePersonId || undefined}
          canDismiss={Boolean(homePersonId)}
          onSelect={handleSelectIdentity}
          onClose={() => setPickerOpen(false)}
        />
      )}
    </div>
  );
}
