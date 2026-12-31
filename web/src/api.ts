import { useEffect, useState } from 'react';
import { auth } from './firebase';

const mediaBlobCache = new Map<string, string>();
const mediaInFlight = new Map<string, Promise<string | null>>();

export async function apiFetch<T>(url: string, init: RequestInit = {}): Promise<T> {
  const user = auth.currentUser;
  if (!user) {
    throw new Error('Please sign in first.');
  }
  const token = await user.getIdToken();
  const headers = new Headers(init.headers || {});
  headers.set('Authorization', `Bearer ${token}`);
  if (init.body && !(init.body instanceof ArrayBuffer) && !(init.body instanceof Uint8Array) && !(init.body instanceof Blob) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  const resp = await fetch(url, { ...init, headers });
  const data = await resp.json().catch(() => ({}));
  if (!resp.ok) {
    throw new Error(data.error || `Request failed (${resp.status})`);
  }
  return data as T;
}

export function looksLikeTreeQuestion(query: string): boolean {
  const trimmed = query.trim();
  if (trimmed.length < 4) return false;
  if (trimmed.endsWith('?')) return true;
  const lower = trimmed.toLowerCase();
  const starters = [
    'who ', 'which ', 'what ', 'where ', 'when ', 'why ', 'how ',
    'are ', 'is ', 'do ', 'did ', 'can ', 'any ', 'list ', 'tell ', 'show ', 'find ',
  ];
  if (starters.some((s) => lower.startsWith(s))) return true;
  return trimmed.split(/\s+/).length >= 4;
}

export function useAuthenticatedMediaUrl(fileName?: string, enabled = true): string | null {
  const key = fileName ? fileName.toLowerCase() : '';
  const [blobUrl, setBlobUrl] = useState<string | null>(() => (key && enabled ? mediaBlobCache.get(key) || null : null));

  useEffect(() => {
    if (!key || !enabled) {
      setBlobUrl(null);
      return;
    }
    const cached = mediaBlobCache.get(key);
    if (cached) {
      setBlobUrl(cached);
      return;
    }
    let cancelled = false;
    let promise = mediaInFlight.get(key);
    if (!promise) {
      promise = (async () => {
        try {
          const user = auth.currentUser;
          if (!user) return null;
          const token = await user.getIdToken();
          const resp = await fetch(`/api/media/${encodeURIComponent(fileName!)}`, {
            headers: { Authorization: `Bearer ${token}` },
          });
          if (!resp.ok) return null;
          const blob = await resp.blob();
          const url = URL.createObjectURL(blob);
          mediaBlobCache.set(key, url);
          return url;
        } catch {
          return null;
        } finally {
          mediaInFlight.delete(key);
        }
      })();
      mediaInFlight.set(key, promise);
    }
    promise.then((url) => {
      if (!cancelled) setBlobUrl(url);
    });
    return () => {
      cancelled = true;
    };
  }, [key, fileName, enabled]);

  return blobUrl;
}
