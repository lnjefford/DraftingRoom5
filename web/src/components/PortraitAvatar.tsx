import React from 'react';
import { useAuthenticatedMediaUrl } from '../api';

interface PortraitAvatarProps {
  initials: string;
  fileName?: string;
  hasPhoto?: boolean;
  size?: number;
  highlighted?: boolean;
  alt?: string;
}

export const PortraitAvatar: React.FC<PortraitAvatarProps> = ({
  initials,
  fileName,
  hasPhoto = false,
  size = 44,
  highlighted = false,
  alt = '',
}) => {
  const blobUrl = useAuthenticatedMediaUrl(fileName, Boolean(hasPhoto && fileName));

  return (
    <div
      className={`avatar${highlighted ? ' highlighted' : ''}`}
      style={{
        width: size,
        height: size,
        fontSize: Math.max(10, Math.round(size * 0.34)),
      }}
      aria-hidden={!alt}
    >
      {blobUrl ? <img src={blobUrl} alt={alt} /> : <span>{initials || '?'}</span>}
    </div>
  );
};
