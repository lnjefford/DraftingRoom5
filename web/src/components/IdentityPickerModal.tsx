import React, { useEffect, useState } from 'react';
import { Check, Search, X } from 'lucide-react';
import { apiFetch } from '../api';
import type { GenealogyPerson } from '../types';
import { PortraitAvatar } from './PortraitAvatar';

interface IdentityPickerModalProps {
  currentHomeId?: string;
  canDismiss: boolean;
  onSelect: (person: GenealogyPerson) => Promise<void>;
  onClose: () => void;
}

export const IdentityPickerModal: React.FC<IdentityPickerModalProps> = ({
  currentHomeId,
  canDismiss,
  onSelect,
  onClose,
}) => {
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<GenealogyPerson[]>([]);
  const [loading, setLoading] = useState(false);
  const [savingId, setSavingId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const trimmed = query.trim();
    if (!trimmed) {
      setResults([]);
      return;
    }
    const timer = window.setTimeout(async () => {
      setLoading(true);
      setError(null);
      try {
        const res = await apiFetch<{ results: GenealogyPerson[] }>(
          `/api/search?q=${encodeURIComponent(trimmed)}&limit=25`,
        );
        setResults(res.results);
      } catch (err) {
        setError(err instanceof Error ? err.message : 'Search failed.');
      } finally {
        setLoading(false);
      }
    }, 180);
    return () => window.clearTimeout(timer);
  }, [query]);

  const handleChoose = async (person: GenealogyPerson) => {
    setSavingId(person.id);
    setError(null);
    try {
      await onSelect(person);
      onClose();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not save your selection.');
    } finally {
      setSavingId(null);
    }
  };

  return (
    <div className="modal-backdrop" role="dialog" aria-modal="true" aria-label="Select who you are">
      <div className="modal-card">
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 12 }}>
          <div>
            <div className="eyebrow">PERSONALIZE YOUR TREE</div>
            <h2 className="brand-title" style={{ fontSize: '1.55rem', marginTop: 2 }}>
              Who are you in the family tree?
            </h2>
            <p className="muted" style={{ margin: '6px 0 0', fontSize: '0.86rem', lineHeight: 1.45 }}>
              Select your profile so relationships, pedigree heritage percentages, AI search, and
              daily stories are tailored to your branch of the family.
            </p>
          </div>
          {canDismiss && (
            <button type="button" className="icon-btn" onClick={onClose} aria-label="Close">
              <X size={16} />
            </button>
          )}
        </div>

        <div className="search-bar-wrap" style={{ marginTop: 0 }}>
          <Search size={17} className="search-icon-left" />
          <input
            type="text"
            className="search-input"
            placeholder="Search your name (e.g. Jane Jefford)…"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            autoFocus
          />
          {query && (
            <button type="button" className="search-clear-btn" onClick={() => setQuery('')} aria-label="Clear">
              <X size={15} />
            </button>
          )}
        </div>

        {error && (
          <div className="alert-banner" role="alert">
            {error}
          </div>
        )}

        <div style={{ display: 'flex', flexDirection: 'column', gap: 8, minHeight: 140 }}>
          {loading && (
            <div style={{ display: 'flex', alignItems: 'center', gap: 10, padding: 12 }} className="muted">
              <div className="spinner" /> Searching family tree…
            </div>
          )}
          {!loading && !query.trim() && (
            <p className="muted" style={{ fontSize: '0.85rem', margin: '8px 2px' }}>
              Start typing your first or last name to find yourself in the tree. You can change this
              anytime from the top bar.
            </p>
          )}
          {!loading && query.trim() && results.length === 0 && (
            <p className="muted" style={{ fontSize: '0.85rem', margin: '8px 2px' }}>
              No matching profiles found. Try searching by surname or birth year.
            </p>
          )}
          {results.map((person) => {
            const isCurrent = person.id === currentHomeId;
            const place = person.birthPlace || person.deathPlace;
            return (
              <button
                key={person.id}
                type="button"
                className="person-row"
                disabled={savingId !== null}
                onClick={() => handleChoose(person)}
              >
                <PortraitAvatar
                  initials={person.initials}
                  fileName={person.primaryPhotoFileName}
                  hasPhoto={person.hasPrimaryPhoto}
                  size={38}
                  highlighted={isCurrent}
                />
                <div className="person-row-info">
                  <div className="person-row-name">{person.fullName}</div>
                  <div className="person-row-sub">
                    {[person.lifespanLabel, place].filter(Boolean).join(' · ')}
                  </div>
                </div>
                {savingId === person.id ? (
                  <div className="spinner" />
                ) : isCurrent ? (
                  <span className="badge-gold">
                    <Check size={12} /> Selected
                  </span>
                ) : (
                  <span style={{ color: 'var(--gen-gold)', fontSize: '0.8rem', fontWeight: 600 }}>Select</span>
                )}
              </button>
            );
          })}
        </div>
      </div>
    </div>
  );
};
