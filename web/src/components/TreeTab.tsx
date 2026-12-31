import React from 'react';
import { ChevronRight, Home, Sparkles } from 'lucide-react';
import type { DailyFamilyStory, GenealogyPerson, GenealogySpouseGroup, PedigreeNode } from '../types';
import { PedigreeDiagram } from './PedigreeDiagram';
import { PortraitAvatar } from './PortraitAvatar';

interface TreeTabProps {
  pedigree: PedigreeNode | null;
  spouseGroups: GenealogySpouseGroup[];
  homePersonId: string | null;
  latestStory: DailyFamilyStory | null;
  storyBusy: boolean;
  loading: boolean;
  onFocusPerson: (id: string) => void;
  onOpenPerson: (id: string) => void;
  onReturnHome: () => void;
  onOpenStories: () => void;
}

export const TreeTab: React.FC<TreeTabProps> = ({
  pedigree,
  spouseGroups,
  homePersonId,
  latestStory,
  storyBusy,
  loading,
  onFocusPerson,
  onOpenPerson,
  onReturnHome,
  onOpenStories,
}) => {
  if (loading && !pedigree) {
    return (
      <div className="section-stack">
        <div className="card" style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          <div className="spinner" />
          <span className="muted">Loading your lineage…</span>
        </div>
      </div>
    );
  }

  if (!pedigree) {
    return (
      <div className="section-stack">
        <div className="card">
          <p className="muted" style={{ margin: 0 }}>
            Select who you are or search above to explore the family tree.
          </p>
        </div>
      </div>
    );
  }

  const isAtHome = Boolean(homePersonId && pedigree.person.id === homePersonId);
  const spouses: GenealogyPerson[] = [];
  const seenSpouses = new Set<string>();
  const children: GenealogyPerson[] = [];
  const seenChildren = new Set<string>();

  for (const group of spouseGroups) {
    if (group.spouse && !seenSpouses.has(group.spouse.id)) {
      seenSpouses.add(group.spouse.id);
      spouses.push(group.spouse);
    }
    for (const c of group.children) {
      if (!seenChildren.has(c.id)) {
        seenChildren.add(c.id);
        children.push(c);
      }
    }
  }

  return (
    <div className="section-stack">
      <div className="card-featured">
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
          <div style={{ minWidth: 0 }}>
            <div className="eyebrow">
              {isAtHome ? 'YOUR LINEAGE · 3 GENERATIONS' : 'CENTERED ON'}
            </div>
            <div
              style={{
                fontFamily: 'var(--font-serif)',
                fontSize: '1.35rem',
                marginTop: 2,
                whiteSpace: 'nowrap',
                overflow: 'hidden',
                textOverflow: 'ellipsis',
              }}
            >
              {pedigree.person.fullName}
            </div>
          </div>
          {!isAtHome && homePersonId && (
            <button type="button" className="btn-outline" onClick={onReturnHome}>
              <Home size={14} /> Home
            </button>
          )}
        </div>

        <p className="muted" style={{ margin: '6px 0 8px', fontSize: '0.78rem' }}>
          Tap any ancestor to walk upward · Tap center card for full profile
        </p>

        <PedigreeDiagram
          root={pedigree}
          onTapPerson={(id) => (id === pedigree.person.id ? onOpenPerson(id) : onFocusPerson(id))}
        />

        <button
          type="button"
          className="btn-gold"
          style={{ width: '100%', marginTop: 10 }}
          onClick={() => onOpenPerson(pedigree.person.id)}
        >
          Open {pedigree.person.givenName || pedigree.person.fullName}&apos;s profile
        </button>
      </div>

      {spouses.length > 0 && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          <div className="eyebrow">{spouses.length === 1 ? 'SPOUSE' : `SPOUSES (${spouses.length})`}</div>
          {spouses.map((spouse) => (
            <button
              key={spouse.id}
              type="button"
              className="person-row"
              onClick={() => onFocusPerson(spouse.id)}
            >
              <PortraitAvatar
                initials={spouse.initials}
                fileName={spouse.primaryPhotoFileName}
                hasPhoto={spouse.hasPrimaryPhoto}
                size={36}
              />
              <div className="person-row-info">
                <div className="person-row-name">{spouse.fullName}</div>
                <div className="person-row-sub">{spouse.lifespanLabel}</div>
              </div>
              <span style={{ color: 'var(--gen-gold)', fontSize: '0.78rem', fontWeight: 600 }}>
                Center &gt;
              </span>
            </button>
          ))}
        </div>
      )}

      {children.length > 0 && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          <div className="eyebrow">
            {children.length === 1 ? 'WALK DOWN TO CHILD' : `WALK DOWN TO CHILDREN (${children.length})`}
          </div>
          {children.map((child) => (
            <button
              key={child.id}
              type="button"
              className="person-row"
              onClick={() => onFocusPerson(child.id)}
            >
              <PortraitAvatar
                initials={child.initials}
                fileName={child.primaryPhotoFileName}
                hasPhoto={child.hasPrimaryPhoto}
                size={36}
              />
              <div className="person-row-info">
                <div className="person-row-name">{child.fullName}</div>
                <div className="person-row-sub">{child.lifespanLabel}</div>
              </div>
              <span style={{ color: 'var(--gen-gold)', fontSize: '0.78rem', fontWeight: 600 }}>
                Center &gt;
              </span>
            </button>
          ))}
        </div>
      )}

      {(latestStory || storyBusy) && (
        <button
          type="button"
          className="card"
          style={{ textAlign: 'left', cursor: 'pointer', width: '100%' }}
          onClick={onOpenStories}
        >
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
              <Sparkles size={15} color="#e8b86d" />
              <span className="eyebrow">TODAY&apos;S FAMILY STORY</span>
            </div>
            <span className="muted" style={{ fontSize: '0.78rem', display: 'inline-flex', alignItems: 'center', gap: 2 }}>
              All stories <ChevronRight size={14} />
            </span>
          </div>
          {latestStory ? (
            <>
              <div style={{ fontWeight: 700, fontSize: '1.02rem', color: 'var(--gen-ivory)' }}>
                {latestStory.headline}
              </div>
              {latestStory.relationshipLabel && (
                <div style={{ color: 'var(--gen-gold)', fontSize: '0.78rem', marginTop: 3, fontWeight: 600 }}>
                  {latestStory.personName} · {latestStory.relationshipLabel}
                </div>
              )}
              <p
                className="muted"
                style={{
                  margin: '6px 0 0',
                  fontSize: '0.86rem',
                  lineHeight: 1.5,
                  display: '-webkit-box',
                  WebkitLineClamp: 3,
                  WebkitBoxOrient: 'vertical',
                  overflow: 'hidden',
                }}
              >
                {latestStory.summary}
              </p>
            </>
          ) : (
            <div style={{ display: 'flex', alignItems: 'center', gap: 10 }} className="muted">
              <div className="spinner" />
              <span style={{ fontSize: '0.86rem' }}>Finding a story from your family notes…</span>
            </div>
          )}
        </button>
      )}
    </div>
  );
};
