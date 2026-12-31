import React, { useMemo, useState } from 'react';
import { GoogleAuthProvider, signInWithPopup, signOut } from 'firebase/auth';
import { LogOut, ShieldAlert } from 'lucide-react';
import { auth } from '../firebase';

interface SignInScreenProps {
  notAllowlistedEmail?: string | null;
  errorMessage?: string | null;
}

export const SignInScreen: React.FC<SignInScreenProps> = ({
  notAllowlistedEmail,
  errorMessage,
}) => {
  const [busy, setBusy] = useState(false);
  const [localError, setLocalError] = useState<string | null>(null);
  const [showOpenInBrowser, setShowOpenInBrowser] = useState(() => {
    try {
      return window.self !== window.top;
    } catch {
      return true;
    }
  });

  const standaloneUrl = useMemo(() => {
    const u = new URL(window.location.href);
    if (u.hostname === '127.0.0.1') u.hostname = 'localhost';
    return u.toString();
  }, []);

  const handleGoogleSignIn = async () => {
    const currentUrl = new URL(window.location.href);
    if (currentUrl.hostname === '127.0.0.1') {
      currentUrl.hostname = 'localhost';
      window.location.replace(currentUrl.toString());
      return;
    }
    setBusy(true);
    setLocalError(null);
    try {
      const provider = new GoogleAuthProvider();
      provider.setCustomParameters({ prompt: 'select_account' });
      await signInWithPopup(auth, provider);
    } catch (err: unknown) {
      const code = (err as { code?: string })?.code || '';
      if (
        code === 'auth/popup-blocked' ||
        code === 'auth/popup-closed-by-user' ||
        code === 'auth/cancelled-popup-request' ||
        code === 'auth/unauthorized-domain'
      ) {
        setShowOpenInBrowser(true);
      }
      setLocalError(
        err instanceof Error ? err.message : 'Sign-in could not be completed. Please try again.',
      );
    } finally {
      setBusy(false);
    }
  };

  if (notAllowlistedEmail) {
    return (
      <div className="auth-center">
        <div className="auth-card">
          <img src="/draftingroom5-mark.png" alt="DraftingRoom5" className="brand-mark" style={{ width: 58, height: 58, borderRadius: 16 }} />
          <div className="eyebrow">FAMILY ARCHIVE ACCESS</div>
          <h1 className="brand-title" style={{ fontSize: '1.85rem', whiteSpace: 'normal' }}>
            Invitation Required
          </h1>
          <div className="info-banner" style={{ display: 'flex', gap: 10, alignItems: 'flex-start' }}>
            <ShieldAlert size={18} color="#e8b86d" style={{ flexShrink: 0, marginTop: 2 }} />
            <div>
              Signed in as <strong>{notAllowlistedEmail}</strong>. This private family genealogy site is
              restricted to approved family members. Ask the family tree owner to add your email to the
              allowlist, then refresh this page.
            </div>
          </div>
          <button
            type="button"
            className="btn-outline"
            onClick={() => signOut(auth)}
            style={{ width: '100%' }}
          >
            <LogOut size={15} />
            Sign in with a different Google account
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="auth-center">
      <div className="auth-card">
        <img
          src="/draftingroom5-mark.png"
          alt="DraftingRoom5"
          className="brand-mark"
          style={{ width: 64, height: 64, borderRadius: 18 }}
        />
        <div className="eyebrow">PRIVATE FAMILY GENEALOGY</div>
        <h1 className="brand-title" style={{ fontSize: '2rem', whiteSpace: 'normal' }}>
          Family Tree &amp; Stories
        </h1>
        <p className="muted" style={{ margin: 0, fontSize: '0.92rem', lineHeight: 1.55 }}>
          Explore generations of our family history, trace how you connect to every relative, ask AI
          about our ancestry, and read a personalized daily family story.
        </p>

        {(errorMessage || localError) && (
          <div className="alert-banner" role="alert">
            {errorMessage || localError}
          </div>
        )}

        <button
          type="button"
          className="google-signin-btn"
          disabled={busy}
          onClick={handleGoogleSignIn}
        >
          <svg width="18" height="18" viewBox="0 0 48 48" aria-hidden="true">
            <path fill="#EA4335" d="M24 9.5c3.54 0 6.71 1.22 9.21 3.6l6.85-6.85C35.9 2.38 30.47 0 24 0 14.62 0 6.51 5.38 2.56 13.22l7.98 6.19C12.43 13.72 17.74 9.5 24 9.5z" />
            <path fill="#4285F4" d="M46.98 24.55c0-1.57-.15-3.09-.38-4.55H24v9.02h12.94c-.58 2.96-2.26 5.48-4.78 7.18l7.73 6c4.51-4.18 7.09-10.36 7.09-17.65z" />
            <path fill="#FBBC05" d="M10.53 28.59c-.48-1.45-.76-2.99-.76-4.59s.27-3.14.76-4.59l-7.98-6.19C.92 16.46 0 20.12 0 24c0 3.88.92 7.54 2.56 10.78l7.97-6.19z" />
            <path fill="#34A853" d="M24 48c6.48 0 11.93-2.13 15.89-5.81l-7.73-6c-2.15 1.45-4.92 2.3-8.16 2.3-6.26 0-11.57-4.22-13.47-9.91l-7.98 6.19C6.51 42.62 14.62 48 24 48z" />
          </svg>
          {busy ? 'Signing in…' : 'Sign in with Google'}
        </button>

        {showOpenInBrowser && (
          <a
            href={standaloneUrl}
            target="_blank"
            rel="noopener noreferrer"
            className="btn-outline"
            style={{ width: '100%' }}
          >
            Open in Browser to Sign In
          </a>
        )}

        <p className="muted" style={{ margin: 0, fontSize: '0.78rem' }}>
          Read-only family archive · Approved family emails only
        </p>
      </div>
    </div>
  );
};
