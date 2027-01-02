import React, { useEffect, useState } from 'react';
import {
  ArrowLeft,
  BookOpen,
  Calendar,
  ChevronDown,
  ChevronRight,
  ChevronUp,
  ExternalLink,
  GitBranch,
  Heart,
  Image as ImageIcon,
  MapPin,
  X,
} from 'lucide-react';
import { apiFetch, useAuthenticatedMediaUrl } from '../api';
import type {
  ExternalSearchLink,
  GenealogyMedia,
  GenealogyPerson,
  GenealogyPersonDetail,
  GenealogySourceRecord,
  RelationshipResult,
} from '../types';
import { PortraitAvatar } from './PortraitAvatar';

type PersonTab = 'timeline' | 'family' | 'notes' | 'photos';

interface PersonProfileViewProps {
  personId: string;
  onBack: () => void;
  onOpenPerson: (id: string) => void;
  onViewInTree: (id: string) => void;
}

const PhotoCard: React.FC<{ item: GenealogyMedia }> = ({ item }) => {
  const url = useAuthenticatedMediaUrl(item.fileName, Boolean(item.hasAsset && item.fileName));
  return (
    <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 9 }}>
      {url ? (
        <img
          src={url}
          alt={item.title || item.fileName}
          style={{ width: '100%', maxHeight: 360, objectFit: 'contain', borderRadius: 12, background: '#070d1f' }}
        />
      ) : (
        <div style={{ display: 'flex', alignItems: 'center', gap: 8 }} className="muted">
          <ImageIcon size={18} color="#e8b86d" />
          <span style={{ fontSize: '0.84rem' }}>{item.fileName || 'Linked media'}</span>
        </div>
      )}
      {item.title && <div style={{ fontWeight: 600, fontSize: '0.94rem' }}>{item.title}</div>}
      {item.note && <div className="muted" style={{ fontSize: '0.84rem', lineHeight: 1.5 }}>{item.note}</div>}
    </div>
  );
};

const FamilyGroupCard: React.FC<{
  title: string;
  members: GenealogyPerson[];
  spouseId?: string | null;
  onOpenPerson: (id: string) => void;
}> = ({ title, members, spouseId, onOpenPerson }) => (
  <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
    <div className="eyebrow">{title}</div>
    {members.length === 0 ? (
      <div className="muted" style={{ fontSize: '0.85rem' }}>
        Not recorded
      </div>
    ) : (
      <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
        {members.map((member) => (
          <button
            key={member.id}
            type="button"
            className="person-row"
            style={{ background: 'rgba(11,19,43,0.45)', padding: '9px 11px' }}
            onClick={() => onOpenPerson(member.id)}
          >
            <PortraitAvatar
              initials={member.initials}
              fileName={member.primaryPhotoFileName}
              hasPhoto={member.hasPrimaryPhoto}
              size={36}
            />
            <div className="person-row-info">
              <div className="person-row-name">
                {member.id === spouseId ? `Spouse · ${member.fullName}` : member.fullName}
              </div>
              <div className="person-row-sub">{member.lifespanLabel}</div>
            </div>
            <ChevronRight size={17} color="#a7b5d1" />
          </button>
        ))}
      </div>
    )}
  </div>
);

export const PersonProfileView: React.FC<PersonProfileViewProps> = ({
  personId,
  onBack,
  onOpenPerson,
  onViewInTree,
}) => {
  const [detail, setDetail] = useState<GenealogyPersonDetail | null>(null);
  const [relationship, setRelationship] = useState<RelationshipResult | null>(null);
  const [isHome, setIsHome] = useState(false);
  const [externalLinks, setExternalLinks] = useState<ExternalSearchLink[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [selectedTab, setSelectedTab] = useState<PersonTab>('timeline');
  const [relExpanded, setRelExpanded] = useState(false);

  const [viewingSource, setViewingSource] = useState<GenealogySourceRecord | null>(null);
  const [sourceModalContent, setSourceModalContent] = useState<{ kind: string; content: string } | null>(null);
  const [sourceLoading, setSourceLoading] = useState(false);

  useEffect(() => {
    let cancelled = false;
    setLoading(true);
    setError(null);
    setRelExpanded(false);
    setSelectedTab('timeline');
    apiFetch<{
      detail: GenealogyPersonDetail;
      relationship: RelationshipResult | null;
      isHome: boolean;
      externalLinks: ExternalSearchLink[];
    }>(`/api/person/${encodeURIComponent(personId)}`)
      .then((res) => {
        if (cancelled) return;
        setDetail(res.detail);
        setRelationship(res.relationship);
        setIsHome(res.isHome);
        setExternalLinks(res.externalLinks || []);
      })
      .catch((err) => {
        if (!cancelled) setError(err instanceof Error ? err.message : 'Could not load profile.');
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [personId]);

  const openSource = async (src: GenealogySourceRecord) => {
    setViewingSource(src);
    setSourceModalContent(null);
    setSourceLoading(true);
    try {
      const res = await apiFetch<{ kind: string; content: string }>(
        `/api/source/${encodeURIComponent(src.id)}/content`,
      );
      setSourceModalContent(res);
    } catch {
      setSourceModalContent({ kind: 'excerpt', content: src.excerpt || 'Source linked to this profile.' });
    } finally {
      setSourceLoading(false);
    }
  };

  const openSourceRef = (sourceId: string | undefined, attribution: string | undefined) => {
    const cleanAttr = (attribution || '').trim();
    const foundById = sourceId ? detail?.sources.find((s) => s.id === sourceId) : undefined;
    if (foundById) {
      openSource(foundById);
      return;
    }
    if (cleanAttr) {
      const lower = cleanAttr.toLowerCase();
      const foundByTitle = detail?.sources.find(
        (s) =>
          s.title.toLowerCase() === lower ||
          s.publication.toLowerCase() === lower ||
          (s.title.length >= 6 && lower.includes(s.title.toLowerCase())) ||
          (lower.length >= 6 && s.title.toLowerCase().includes(lower)),
      );
      if (foundByTitle) {
        openSource(foundByTitle);
        return;
      }
      const maybeUrl = /^https?:\/\//i.test(cleanAttr) ? cleanAttr : '';
      setViewingSource({
        id: '',
        title: cleanAttr,
        author: '',
        publication: 'Inline Citation',
        url: maybeUrl,
        excerpt: `Cited on ${detail?.person.fullName || 'this profile'}:\n\n${cleanAttr}\n\nNo offline copy is archived for this citation yet.`,
        hasOfflineArchive: false,
        archiveFileName: '',
        mimeType: 'text/plain',
      });
      setSourceModalContent({
        kind: 'excerpt',
        content: `Cited on ${detail?.person.fullName || 'this profile'}:\n\n${cleanAttr}\n\nNo offline copy is archived for this citation yet.`,
      });
      setSourceLoading(false);
    }
  };

  if (loading) {
    return (
      <div className="section-stack">
        <button type="button" className="btn-outline" style={{ alignSelf: 'flex-start' }} onClick={onBack}>
          <ArrowLeft size={15} /> Back
        </button>
        <div className="card" style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          <div className="spinner" />
          <span className="muted">Loading profile…</span>
        </div>
      </div>
    );
  }

  if (error || !detail) {
    return (
      <div className="section-stack">
        <button type="button" className="btn-outline" style={{ alignSelf: 'flex-start' }} onClick={onBack}>
          <ArrowLeft size={15} /> Back
        </button>
        <div className="alert-banner" role="alert">
          {error || 'Profile not found.'}
        </div>
      </div>
    );
  }

  const { person } = detail;
  const steps = relationship?.steps || [];
  const hasPath = steps.length > 1;
  const stepCount = steps.length - 1;
  const stepWord = stepCount === 1 ? 'step' : 'steps';
  const sourceWord = detail.sources.length === 1 ? 'SOURCE' : 'SOURCES';

  return (
    <div className="section-stack">
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
        <button type="button" className="btn-outline" onClick={onBack}>
          <ArrowLeft size={15} /> Back
        </button>
        <button type="button" className="btn-outline" onClick={() => onViewInTree(person.id)}>
          <GitBranch size={15} /> View in Tree
        </button>
      </div>

      {/* Hero Header */}
      <div className="card-featured" style={{ display: 'flex', alignItems: 'center', gap: 16 }}>
        <PortraitAvatar
          initials={person.initials}
          fileName={person.primaryPhotoFileName}
          hasPhoto={person.hasPrimaryPhoto}
          size={72}
          highlighted
          alt={person.fullName}
        />
        <div style={{ flex: 1, minWidth: 0 }}>
          <h1
            style={{
              margin: 0,
              fontFamily: 'var(--font-serif)',
              fontSize: '1.7rem',
              fontWeight: 400,
              lineHeight: 1.15,
            }}
          >
            {person.fullName}
          </h1>
          {person.aka && (
            <div className="muted" style={{ fontSize: '0.82rem', marginTop: 3 }}>
              Also known as {person.aka}
            </div>
          )}
          <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, alignItems: 'center', marginTop: 7 }}>
            <span style={{ color: 'var(--gen-gold)', fontWeight: 600, fontSize: '0.88rem' }}>
              {person.lifespanLabel}
            </span>
            {person.ageLabel && <span className="badge-gold">{person.ageLabel}</span>}
          </div>
          {(person.birthPlace || person.deathPlace) && (
            <div className="muted" style={{ fontSize: '0.8rem', marginTop: 5 }}>
              {[person.birthPlace ? `b. ${person.birthPlace}` : null, person.deathPlace ? `d. ${person.deathPlace}` : null]
                .filter(Boolean)
                .join(' · ')}
            </div>
          )}
        </div>
      </div>

      {/* Relationship Banner */}
      <div
        className="relationship-banner"
        style={{ cursor: hasPath ? 'pointer' : 'default' }}
        onClick={() => hasPath && setRelExpanded((v) => !v)}
      >
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
            <GitBranch size={17} color="#e8b86d" />
            <span className="eyebrow" style={{ fontSize: '0.78rem' }}>
              {(relationship?.label || (isHome ? 'YOU (HOME)' : 'NO DIRECT PATH FOUND')).toUpperCase()}
            </span>
          </div>
          {hasPath && (relExpanded ? <ChevronUp size={18} color="#e8b86d" /> : <ChevronDown size={18} color="#e8b86d" />)}
        </div>
        {hasPath && (
          <div className="muted" style={{ fontSize: '0.78rem', marginTop: 5 }}>
            {relExpanded
              ? `Connection path · ${stepCount} ${stepWord}`
              : `${stepCount} ${stepWord} from You · Tap to see full path`}
          </div>
        )}
        {hasPath && relExpanded && (
          <div
            style={{
              borderTop: '1px solid rgba(45, 62, 102, 0.6)',
              marginTop: 10,
              paddingTop: 10,
            }}
            onClick={(e) => e.stopPropagation()}
          >
            {steps.map((step, idx) => {
              const isFirst = idx === 0;
              const isLast = idx === steps.length - 1;
              return (
                <div
                  key={`${step.personId}-${idx}`}
                  className="rel-step-row"
                  style={{ cursor: !isLast ? 'pointer' : 'default' }}
                  onClick={() => !isLast && onOpenPerson(step.personId)}
                >
                  <div className="rel-step-rail">
                    <div className={`rel-step-dot${isFirst ? ' start' : isLast ? ' end' : ''}`} />
                    {!isLast && <div className="rel-step-line" />}
                  </div>
                  <div style={{ flex: 1, minWidth: 0 }}>
                    <div
                      style={{
                        fontSize: '0.68rem',
                        letterSpacing: '0.08em',
                        textTransform: 'uppercase',
                        color: isLast ? 'var(--gen-gold)' : 'var(--gen-muted)',
                        fontWeight: isFirst || isLast ? 700 : 500,
                      }}
                    >
                      {step.edgeLabel}
                    </div>
                    <div style={{ fontWeight: isLast ? 700 : 500, fontSize: '0.92rem' }}>
                      {step.personName}
                    </div>
                    {step.lifespan && (
                      <div className="muted" style={{ fontSize: '0.75rem' }}>
                        {step.lifespan}
                      </div>
                    )}
                  </div>
                  {!isLast && <ChevronRight size={16} color="#a7b5d1" style={{ marginTop: 8 }} />}
                </div>
              );
            })}
          </div>
        )}
      </div>

      {/* Section Tabs */}
      <div className="tabs-row" style={{ marginTop: 2 }}>
        {(
          [
            ['timeline', `Timeline (${detail.events.length})`],
            ['family', 'Family'],
            ['notes', `Notes (${detail.notes.length + detail.sources.length})`],
            ['photos', `Photos (${detail.media.length})`],
          ] as [PersonTab, string][]
        ).map(([key, label]) => (
          <button
            key={key}
            type="button"
            className={`tab-pill${selectedTab === key ? ' active' : ''}`}
            style={{ fontSize: '0.8rem', padding: '8px 6px' }}
            onClick={() => setSelectedTab(key)}
          >
            {label}
          </button>
        ))}
      </div>

      {/* Timeline Tab */}
      {selectedTab === 'timeline' && (
        <div>
          {detail.events.length === 0 ? (
            <div className="card muted" style={{ fontSize: '0.88rem' }}>
              No dated events recorded yet.
            </div>
          ) : (
            detail.events.map((ev, idx) => (
              <div key={`${ev.tag}-${idx}`} className="timeline-item">
                <div className="timeline-rail">
                  <div className="timeline-dot" />
                  {idx < detail.events.length - 1 && <div className="timeline-stem" />}
                </div>
                <div className="timeline-card">
                  <div style={{ display: 'flex', alignItems: 'center', gap: 6, color: 'var(--gen-gold)', fontSize: '0.82rem', fontWeight: 700 }}>
                    {ev.tag === 'MARR' ? (
                      <Heart size={14} />
                    ) : ev.tag === 'RESI' || ev.tag === 'BURI' ? (
                      <MapPin size={14} />
                    ) : (
                      <Calendar size={14} />
                    )}
                    <span>{[ev.year, ev.label].filter(Boolean).join(' · ')}</span>
                  </div>
                  {(ev.dateRaw || ev.place) && (
                    <div style={{ fontSize: '0.88rem', marginTop: 4 }}>
                      {[ev.dateRaw, ev.place].filter(Boolean).join(' · ')}
                    </div>
                  )}
                  {ev.description && (
                    <div className="muted" style={{ fontSize: '0.84rem', marginTop: 4, lineHeight: 1.5 }}>
                      {ev.description}
                    </div>
                  )}
                  {ev.attribution && (
                    <button
                      type="button"
                      style={{
                        display: 'inline-flex',
                        alignItems: 'center',
                        gap: 5,
                        marginTop: 6,
                        padding: '3px 8px',
                        borderRadius: 8,
                        border: 'none',
                        background: 'rgba(232, 184, 109, 0.1)',
                        color: 'var(--gen-gold)',
                        fontSize: '0.76rem',
                        cursor: 'pointer',
                      }}
                      onClick={() => openSourceRef(ev.sourceId, ev.attribution)}
                    >
                      <BookOpen size={12} /> Source: {ev.attribution}
                    </button>
                  )}
                </div>
              </div>
            ))
          )}
        </div>
      )}

      {/* Family Tab */}
      {selectedTab === 'family' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <FamilyGroupCard title="PARENTS" members={detail.parents} onOpenPerson={onOpenPerson} />
          {detail.spouseGroups.map((group) => {
            const title = group.family.marriageDate
              ? `SPOUSE & CHILDREN · m. ${group.family.marriageDate}`
              : 'SPOUSE & CHILDREN';
            const members = [...(group.spouse ? [group.spouse] : []), ...group.children];
            return (
              <FamilyGroupCard
                key={group.family.id}
                title={title}
                members={members}
                spouseId={group.spouse?.id}
                onOpenPerson={onOpenPerson}
              />
            );
          })}
          {detail.siblings.length > 0 && (
            <FamilyGroupCard
              title={`SIBLINGS (${detail.siblings.length})`}
              members={detail.siblings}
              onOpenPerson={onOpenPerson}
            />
          )}
        </div>
      )}

      {/* Notes & Sources Tab */}
      {selectedTab === 'notes' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          {detail.sources.length > 0 && (
            <>
              <div className="eyebrow">
                SOURCES &amp; ATTRIBUTIONS · {detail.sources.length} {sourceWord}
              </div>
              {detail.sources.map((src) => (
                <button
                  key={src.id}
                  type="button"
                  className="card"
                  style={{
                    textAlign: 'left',
                    cursor: 'pointer',
                    background: 'var(--gen-surface-raised)',
                    borderColor: 'rgba(232,184,109,0.45)',
                    display: 'flex',
                    flexDirection: 'column',
                    gap: 6,
                  }}
                  onClick={() => openSource(src)}
                >
                  <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 10 }}>
                    <div style={{ fontWeight: 600, fontSize: '0.94rem', color: 'var(--gen-ivory)' }}>
                      {src.title || 'Verified Source'}
                    </div>
                    <span className={src.hasOfflineArchive ? 'badge-mint' : 'badge-gold'}>
                      {src.hasOfflineArchive ? 'Archived copy' : src.url ? 'Link' : src.publication || 'Citation'}
                    </span>
                  </div>
                  {src.excerpt && (
                    <div className="muted" style={{ fontSize: '0.84rem', lineHeight: 1.5 }}>
                      {src.excerpt.slice(0, 260)}
                      {src.excerpt.length > 260 ? '…' : ''}
                    </div>
                  )}
                  {src.url && (
                    <div style={{ color: 'var(--gen-gold)', fontSize: '0.76rem', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {src.url}
                    </div>
                  )}
                </button>
              ))}
            </>
          )}

          {detail.sources.length > 0 && <div className="eyebrow">RESEARCH NOTES</div>}
          {detail.notes.length === 0 ? (
            <div className="card muted" style={{ fontSize: '0.86rem' }}>
              No research notes recorded yet.
            </div>
          ) : (
            detail.notes.map((note, idx) => (
              <div key={idx} className="card" style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
                <div style={{ whiteSpace: 'pre-wrap', fontSize: '0.9rem', lineHeight: 1.62, color: 'var(--gen-ivory)' }}>
                  {note.text}
                </div>
                {note.attribution && (
                  <button
                    type="button"
                    style={{
                      display: 'inline-flex',
                      alignItems: 'center',
                      gap: 5,
                      padding: '3px 8px',
                      borderRadius: 8,
                      border: 'none',
                      background: 'rgba(232, 184, 109, 0.1)',
                      color: 'var(--gen-gold)',
                      fontSize: '0.76rem',
                      alignSelf: 'flex-start',
                      cursor: 'pointer',
                    }}
                    onClick={() => openSourceRef(note.sourceId, note.attribution)}
                  >
                    <BookOpen size={12} /> Attributed to: {note.attribution}
                  </button>
                )}
              </div>
            ))
          )}
        </div>
      )}

      {/* Photos Tab */}
      {selectedTab === 'photos' && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          {detail.media.length === 0 ? (
            <div className="card muted" style={{ fontSize: '0.88rem' }}>
              No photos or documents linked yet.
            </div>
          ) : (
            detail.media.map((item, idx) => <PhotoCard key={`${item.fileName}-${idx}`} item={item} />)
          )}
        </div>
      )}

      {/* External Archives Card */}
      {externalLinks.length > 0 && (
        <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
          <div className="eyebrow">SEARCH EXTERNAL ARCHIVES</div>
          {externalLinks.map((link) => (
            <a
              key={link.label}
              href={link.url}
              target="_blank"
              rel="noopener noreferrer"
              className="person-row"
              style={{ background: 'rgba(11,19,43,0.42)' }}
            >
              <div className="person-row-info">
                <div className="person-row-name">{link.label}</div>
                <div className="person-row-sub">{link.subtitle}</div>
              </div>
              <ExternalLink size={16} color="#e8b86d" />
            </a>
          ))}
        </div>
      )}

      {/* Archived Source Reader Modal */}
      {viewingSource && (
        <div className="modal-backdrop" role="dialog" aria-modal="true" aria-label={viewingSource.title}>
          <div className="modal-card" style={{ maxWidth: 680 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12 }}>
              <div style={{ minWidth: 0 }}>
                <div className="eyebrow">ARCHIVED SOURCE</div>
                <h3 style={{ margin: '4px 0 0', fontSize: '1.1rem' }}>{viewingSource.title}</h3>
                {(viewingSource.publication || viewingSource.author) && (
                  <div className="muted" style={{ fontSize: '0.8rem', marginTop: 3 }}>
                    {[viewingSource.publication, viewingSource.author].filter(Boolean).join(' · ')}
                  </div>
                )}
              </div>
              <button type="button" className="icon-btn" onClick={() => setViewingSource(null)} aria-label="Close">
                <X size={16} />
              </button>
            </div>

            {sourceLoading ? (
              <div style={{ display: 'flex', alignItems: 'center', gap: 10, padding: 16 }} className="muted">
                <div className="spinner" /> Loading archived document…
              </div>
            ) : sourceModalContent?.kind === 'html' ? (
              <iframe
                title={viewingSource.title}
                srcDoc={sourceModalContent.content}
                sandbox=""
                className="source-iframe"
              />
            ) : (
              <div
                style={{
                  whiteSpace: 'pre-wrap',
                  fontSize: '0.88rem',
                  lineHeight: 1.6,
                  background: 'var(--gen-bg)',
                  padding: 14,
                  borderRadius: 12,
                  border: '1px solid var(--gen-border)',
                  maxHeight: 380,
                  overflowY: 'auto',
                }}
              >
                {sourceModalContent?.content || viewingSource.excerpt || 'Source linked to this profile.'}
              </div>
            )}

            <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10 }}>
              {viewingSource.url && viewingSource.url.startsWith('http') ? (
                <a
                  href={viewingSource.url}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="btn-outline"
                >
                  Open original <ExternalLink size={14} />
                </a>
              ) : !viewingSource.hasOfflineArchive && viewingSource.title ? (
                <a
                  href={`https://www.google.com/search?q=${encodeURIComponent(viewingSource.title)}`}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="btn-outline"
                >
                  Search web <ExternalLink size={14} />
                </a>
              ) : null}
              <button type="button" className="btn-gold" onClick={() => setViewingSource(null)}>
                Close
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
