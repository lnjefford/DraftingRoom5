import React from 'react';
import { ChevronRight, Sparkles } from 'lucide-react';
import { looksLikeTreeQuestion } from '../api';
import type { GenealogyPerson, TreeQuestionAnswer } from '../types';
import { PortraitAvatar } from './PortraitAvatar';

interface SearchOverlayProps {
  query: string;
  results: GenealogyPerson[];
  searching: boolean;
  aiAnswer: TreeQuestionAnswer | null;
  aiBusy: boolean;
  remainingQuestions: number;
  maxQuestionsPerDay: number;
  onAskAi: () => void;
  onOpenPerson: (personId: string) => void;
}

export const SearchOverlay: React.FC<SearchOverlayProps> = ({
  query,
  results,
  searching,
  aiAnswer,
  aiBusy,
  remainingQuestions,
  maxQuestionsPerDay,
  onAskAi,
  onOpenPerson,
}) => {
  const trimmed = query.trim();
  const isQuestion = looksLikeTreeQuestion(trimmed);
  const matchWord = results.length === 1 ? 'person match' : 'people matches';

  return (
    <div className="section-stack">
      {aiBusy ? (
        <div className="card-featured" style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
          <div className="spinner" />
          <div>
            <div className="eyebrow">AI TREE ANALYSIS</div>
            <div className="muted" style={{ fontSize: '0.84rem', marginTop: 2 }}>
              Analyzing your direct ancestors, pedigree origins, and tree notes…
            </div>
          </div>
        </div>
      ) : aiAnswer ? (
        <div
          className="card-featured"
          style={{
            borderColor: aiAnswer.error ? 'rgba(255,143,144,0.65)' : 'rgba(232,184,109,0.65)',
            display: 'flex',
            flexDirection: 'column',
            gap: 11,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
            <Sparkles size={15} color={aiAnswer.error ? '#ff8f90' : '#e8b86d'} />
            <span className="eyebrow" style={{ color: aiAnswer.error ? 'var(--gen-coral)' : 'var(--gen-gold)' }}>
              {aiAnswer.error ? 'AI QUESTION ERROR' : 'AI TREE ANSWER'}
            </span>
          </div>
          <div style={{ whiteSpace: 'pre-wrap', fontSize: '0.92rem', lineHeight: 1.58, color: 'var(--gen-ivory)' }}>
            {aiAnswer.error || aiAnswer.answer}
          </div>
          {aiAnswer.mentionedPeople && aiAnswer.mentionedPeople.length > 0 && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 7, marginTop: 4 }}>
              <div className="eyebrow" style={{ color: 'var(--gen-muted)' }}>
                MENTIONED IN TREE
              </div>
              {aiAnswer.mentionedPeople.map((m) => (
                <button
                  key={m.id}
                  type="button"
                  className="person-row"
                  onClick={() => onOpenPerson(m.id)}
                >
                  <div className="person-row-info">
                    <div className="person-row-name">{m.name}</div>
                    {m.detail && <div className="person-row-sub">{m.detail}</div>}
                  </div>
                  <ChevronRight size={16} color="#e8b86d" />
                </button>
              ))}
            </div>
          )}
        </div>
      ) : trimmed.length >= 3 ? (
        <button
          type="button"
          className={isQuestion ? 'card-featured' : 'card'}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 12,
            width: '100%',
            textAlign: 'left',
            cursor: remainingQuestions > 0 ? 'pointer' : 'not-allowed',
            opacity: remainingQuestions > 0 ? 1 : 0.65,
          }}
          disabled={remainingQuestions <= 0}
          onClick={onAskAi}
        >
          <Sparkles size={19} color="#e8b86d" style={{ flexShrink: 0 }} />
          <div style={{ flex: 1, minWidth: 0 }}>
            <div style={{ color: 'var(--gen-gold)', fontWeight: 700, fontSize: '0.86rem' }}>
              Ask AI about your tree
            </div>
            <div
              style={{
                color: 'var(--gen-ivory)',
                fontSize: '0.86rem',
                marginTop: 2,
                whiteSpace: 'nowrap',
                overflow: 'hidden',
                textOverflow: 'ellipsis',
              }}
            >
              &ldquo;{trimmed}&rdquo;
            </div>
            <div className="muted" style={{ fontSize: '0.73rem', marginTop: 2 }}>
              {remainingQuestions} of {maxQuestionsPerDay} AI questions remaining today
            </div>
          </div>
          <span className="btn-gold" style={{ padding: '7px 14px', fontSize: '0.8rem' }}>
            Ask
          </span>
        </button>
      ) : null}

      {searching && (
        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }} className="muted">
          <div className="spinner" /> Searching…
        </div>
      )}

      {!searching && results.length === 0 && !aiAnswer && !aiBusy && (
        <p className="muted" style={{ fontSize: '0.9rem', margin: '4px 2px' }}>
          {isQuestion
            ? 'Tap "Ask AI about your tree" above or press Enter to answer your question.'
            : 'No matching people found.'}
        </p>
      )}

      {results.length > 0 && (
        <>
          <div className="muted" style={{ fontSize: '0.78rem' }}>
            {results.length} {matchWord}
          </div>
          {results.map((person) => {
            const place = person.birthPlace || person.deathPlace;
            return (
              <button
                key={person.id}
                type="button"
                className="person-row"
                onClick={() => onOpenPerson(person.id)}
              >
                <PortraitAvatar
                  initials={person.initials}
                  fileName={person.primaryPhotoFileName}
                  hasPhoto={person.hasPrimaryPhoto}
                  size={40}
                />
                <div className="person-row-info">
                  <div className="person-row-name">{person.fullName}</div>
                  <div className="person-row-sub">
                    {[person.lifespanLabel, place].filter(Boolean).join(' · ')}
                  </div>
                </div>
                <ChevronRight size={17} color="#a7b5d1" />
              </button>
            );
          })}
        </>
      )}
    </div>
  );
};
