import React from 'react';
import { ChevronRight, RefreshCw, Sparkles, Trash2 } from 'lucide-react';
import type { DailyFamilyStory } from '../types';

interface StoriesTabProps {
  stories: DailyFamilyStory[];
  storyBusy: boolean;
  errorMessage: string | null;
  remainingToday: number;
  maxExtraPerDay: number;
  onGenerateNew: () => void;
  onDeleteStory: (storyId: string) => void;
  onOpenPerson: (personId: string) => void;
}

function formatStoryDate(dateIso: string): string {
  const now = new Date();
  const today = `${now.getUTCFullYear()}-${String(now.getUTCMonth() + 1).padStart(2, '0')}-${String(now.getUTCDate()).padStart(2, '0')}`;
  const yesterdayDate = new Date(now.getTime() - 86400000);
  const yesterday = `${yesterdayDate.getUTCFullYear()}-${String(yesterdayDate.getUTCMonth() + 1).padStart(2, '0')}-${String(yesterdayDate.getUTCDate()).padStart(2, '0')}`;
  if (dateIso === today) return 'TODAY';
  if (dateIso === yesterday) return 'YESTERDAY';
  const parsed = new Date(`${dateIso}T12:00:00Z`);
  if (Number.isNaN(parsed.getTime())) return dateIso;
  return parsed.toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: 'numeric', timeZone: 'UTC' }).toUpperCase();
}

const StoryCard: React.FC<{
  story: DailyFamilyStory;
  featured: boolean;
  onOpenPerson: () => void;
  onDelete: () => void;
}> = ({ story, featured, onOpenPerson, onDelete }) => (
  <div className={featured ? 'card-featured' : 'card'} style={{ display: 'flex', flexDirection: 'column', gap: 11 }}>
    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
        {featured && <Sparkles size={15} color="#e8b86d" />}
        <span
          style={{
            fontSize: '0.72rem',
            fontWeight: 700,
            letterSpacing: '0.08em',
            color: featured ? 'var(--gen-gold)' : 'var(--gen-muted)',
          }}
        >
          {formatStoryDate(story.storyDate)}
        </span>
        {story.relationshipLabel && <span className="badge-gold">{story.relationshipLabel}</span>}
      </div>
      <button
        type="button"
        className="icon-btn"
        style={{ width: 30, height: 30, border: 'none', background: 'transparent' }}
        onClick={onDelete}
        title="Remove story"
        aria-label="Remove story"
      >
        <Trash2 size={15} />
      </button>
    </div>

    <h3
      style={{
        margin: 0,
        fontFamily: featured ? 'var(--font-serif)' : 'var(--font-sans)',
        fontSize: featured ? '1.38rem' : '1.04rem',
        fontWeight: featured ? 400 : 700,
        lineHeight: 1.28,
        color: 'var(--gen-ivory)',
      }}
    >
      {story.headline}
    </h3>

    <p
      style={{
        margin: 0,
        fontSize: '0.92rem',
        lineHeight: 1.6,
        color: 'rgba(245,241,232,0.92)',
        overflowWrap: 'anywhere',
        wordBreak: 'break-word',
      }}
    >
      {story.summary}
    </p>

    {story.highlightFact && (
      <div className="highlight-fact">
        <span className="highlight-dot" />
        <span>{story.highlightFact}</span>
      </div>
    )}

    <button
      type="button"
      className="person-row"
      style={{ background: 'var(--gen-surface-raised)', padding: '10px 12px' }}
      onClick={onOpenPerson}
    >
      <div className="person-row-info">
        <div className="person-row-name">{story.personName}</div>
        <div className="person-row-sub">Open full profile &amp; notes</div>
      </div>
      <ChevronRight size={17} color="#e8b86d" />
    </button>
  </div>
);

export const StoriesTab: React.FC<StoriesTabProps> = ({
  stories,
  storyBusy,
  errorMessage,
  remainingToday,
  maxExtraPerDay,
  onGenerateNew,
  onDeleteStory,
  onOpenPerson,
}) => {
  const featured = stories[0] || null;
  const past = stories.slice(1);
  const pastLabel = past.length === 1 ? 'STORY' : 'STORIES';

  return (
    <div className="section-stack">
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12 }}>
        <div style={{ minWidth: 0, flex: 1 }}>
          <div className="eyebrow">AI FAMILY STORIES</div>
          <div className="muted" style={{ fontSize: '0.8rem', marginTop: 2 }}>
            Daily discoveries learned from your ancestors&apos; notes · {remainingToday} of {maxExtraPerDay} extra left today
          </div>
        </div>
        <button
          type="button"
          className="btn-outline"
          disabled={storyBusy || remainingToday <= 0}
          onClick={onGenerateNew}
        >
          {storyBusy ? <div className="spinner" style={{ width: 14, height: 14 }} /> : <RefreshCw size={14} />}
          {storyBusy ? 'Finding…' : 'New story'}
        </button>
      </div>

      {errorMessage && (
        <div className="alert-banner" role="alert">
          {errorMessage}
        </div>
      )}

      {!featured ? (
        <div className="card" style={{ textAlign: 'center', padding: 28 }}>
          {storyBusy ? (
            <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 12 }}>
              <div className="spinner" style={{ width: 24, height: 24 }} />
              <div>Reading notes from your direct ancestors…</div>
            </div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 10 }}>
              <Sparkles size={28} color="#e8b86d" />
              <div style={{ fontWeight: 700, fontSize: '1.05rem' }}>No family stories yet</div>
              <p className="muted" style={{ margin: 0, maxWidth: 360, fontSize: '0.86rem' }}>
                Tap New story to uncover a fascinating real story from your ancestors&apos; notes and
                life records.
              </p>
            </div>
          )}
        </div>
      ) : (
        <>
          <StoryCard
            story={featured}
            featured
            onOpenPerson={() => onOpenPerson(featured.personId)}
            onDelete={() => onDeleteStory(featured.id)}
          />
          {past.length > 0 && (
            <>
              <div className="eyebrow" style={{ marginTop: 6 }}>
                PAST STORIES · {past.length} {pastLabel}
              </div>
              {past.map((story) => (
                <StoryCard
                  key={story.id}
                  story={story}
                  featured={false}
                  onOpenPerson={() => onOpenPerson(story.personId)}
                  onDelete={() => onDeleteStory(story.id)}
                />
              ))}
            </>
          )}
        </>
      )}
    </div>
  );
};
