import React from 'react';
import type { GenealogyPerson, PedigreeNode } from '../types';
import { PortraitAvatar } from './PortraitAvatar';

interface PedigreeDiagramProps {
  root: PedigreeNode;
  onTapPerson: (personId: string) => void;
}

function bezierPath(x1: number, y1: number, x2: number, y2: number): string {
  const midX = (x1 + x2) / 2;
  return `M ${x1} ${y1} C ${midX} ${y1}, ${midX} ${y2}, ${x2} ${y2}`;
}

const MiniCard: React.FC<{
  person: GenealogyPerson;
  highlighted?: boolean;
  onClick: () => void;
}> = ({ person, highlighted = false, onClick }) => (
  <button type="button" className={`pedigree-node${highlighted ? ' root' : ''}`} onClick={onClick}>
    <PortraitAvatar
      initials={person.initials}
      fileName={person.primaryPhotoFileName}
      hasPhoto={person.hasPrimaryPhoto}
      size={highlighted ? 38 : 28}
      highlighted={highlighted}
    />
    <div className="pedigree-node-name">{person.fullName}</div>
    {person.birthYear != null && <div className="pedigree-node-year">b. {person.birthYear}</div>}
  </button>
);

const CompactSlot: React.FC<{
  person?: GenealogyPerson | null;
  emptyLabel: string;
  onTap: (id: string) => void;
}> = ({ person, emptyLabel, onTap }) => {
  if (!person) {
    return (
      <div className="pedigree-compact empty">
        <div className="pedigree-compact-name">{emptyLabel}</div>
      </div>
    );
  }
  return (
    <button type="button" className="pedigree-compact" onClick={() => onTap(person.id)}>
      <div className="pedigree-compact-name">{person.fullName}</div>
      <div className="pedigree-compact-life">{person.lifespanLabel}</div>
    </button>
  );
};

export const PedigreeDiagram: React.FC<PedigreeDiagramProps> = ({ root, onTapPerson }) => {
  const father = root.father;
  const mother = root.mother;
  const pgf = father?.father;
  const pgm = father?.mother;
  const mgf = mother?.father;
  const mgm = mother?.mother;

  return (
    <div className="pedigree-wrap">
      <svg className="pedigree-svg" viewBox="0 0 1000 300" preserveAspectRatio="none" aria-hidden="true">
        {father && (
          <path d={bezierPath(310, 150, 365, 75)} fill="none" stroke="rgba(232,184,109,0.65)" strokeWidth="2.2" />
        )}
        {mother && (
          <path d={bezierPath(310, 150, 365, 225)} fill="none" stroke="rgba(232,184,109,0.65)" strokeWidth="2.2" />
        )}
        {pgf && (
          <path d={bezierPath(645, 75, 695, 34)} fill="none" stroke="rgba(232,184,109,0.65)" strokeWidth="2" />
        )}
        {pgm && (
          <path d={bezierPath(645, 75, 695, 112)} fill="none" stroke="rgba(232,184,109,0.65)" strokeWidth="2" />
        )}
        {mgf && (
          <path d={bezierPath(645, 225, 695, 188)} fill="none" stroke="rgba(232,184,109,0.65)" strokeWidth="2" />
        )}
        {mgm && (
          <path d={bezierPath(645, 225, 695, 266)} fill="none" stroke="rgba(232,184,109,0.65)" strokeWidth="2" />
        )}
      </svg>

      <div className="pedigree-grid">
        <div className="pedigree-col center">
          <MiniCard person={root.person} highlighted onClick={() => onTapPerson(root.person.id)} />
        </div>
        <div />
        <div className="pedigree-col parents">
          {father ? (
            <MiniCard person={father.person} onClick={() => onTapPerson(father.person.id)} />
          ) : (
            <div className="pedigree-empty">Father unknown</div>
          )}
          {mother ? (
            <MiniCard person={mother.person} onClick={() => onTapPerson(mother.person.id)} />
          ) : (
            <div className="pedigree-empty">Mother unknown</div>
          )}
        </div>
        <div />
        <div className="pedigree-col grandparents">
          <CompactSlot person={pgf?.person} emptyLabel="Unknown" onTap={onTapPerson} />
          <CompactSlot person={pgm?.person} emptyLabel="Unknown" onTap={onTapPerson} />
          <CompactSlot person={mgf?.person} emptyLabel="Unknown" onTap={onTapPerson} />
          <CompactSlot person={mgm?.person} emptyLabel="Unknown" onTap={onTapPerson} />
        </div>
      </div>
    </div>
  );
};
