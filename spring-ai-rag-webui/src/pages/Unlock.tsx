import { useState, type FormEvent } from 'react';
import { Navigate, useLocation, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { AUTH_EXPIRED_NOTICE_KEY } from '../api/client';
import { useApiKeyAuth } from '../auth/ApiKeyAuthContext';
import { useOptionalSsoAuth } from '../auth/sso/SsoAuthContext';
import { SsoLoginButton } from '../auth/sso/SsoStatus';
import { ImeSafeForm } from '../components/ImeSafeForm';
import styles from './Unlock.module.css';

interface UnlockLocationState {
  from?: string;
}

function takeExpiredNotice(t: (key: string) => string): string {
  try {
    const notice = sessionStorage.getItem(AUTH_EXPIRED_NOTICE_KEY);
    if (!notice) return '';
    sessionStorage.removeItem(AUTH_EXPIRED_NOTICE_KEY);
    return t('unlock.sessionExpired');
  } catch {
    return '';
  }
}

export function Unlock() {
  const { t } = useTranslation();
  const { isUnlocked, workspaceRole, unlock } = useApiKeyAuth();
  const sso = useOptionalSsoAuth();
  const [wasUnlockedOnEntry] = useState(isUnlocked);
  const location = useLocation();
  const navigate = useNavigate();
  const [rootApiKey, setRootApiKey] = useState('');
  const [error, setError] = useState(() => takeExpiredNotice(t));
  const [isSubmitting, setIsSubmitting] = useState(false);

  const effectiveRole = workspaceRole ?? sso?.workspaceRole ?? null;
  if (wasUnlockedOnEntry || sso?.status === 'authenticated') {
    return (
      <Navigate
        to={effectiveRole === 'TENANT_USER' ? '/chat' : '/dashboard'}
        replace
      />
    );
  }

  const handleSubmit = async (event: FormEvent) => {
    event.preventDefault();
    setError('');
    setIsSubmitting(true);
    try {
      const unlockedRole = await unlock(rootApiKey);
      setRootApiKey('');
      const state = location.state as UnlockLocationState | null;
      navigate(
        state?.from || (unlockedRole === 'TENANT_USER' ? '/chat' : '/dashboard'),
        { replace: true },
      );
    } catch (err) {
      const code = err instanceof Error ? err.message.replace(/\s+/g, '_').toUpperCase() : '';
      if (code === 'TENANT_SUSPENDED') {
        setError(t('unlock.tenantSuspended'));
      } else if (code === 'TENANT_DISABLED') {
        setError(t('unlock.tenantDisabled'));
      } else if (code === 'TENANT_INACTIVE') {
        setError(t('unlock.tenantInactive'));
      } else {
        setError(t('unlock.invalidKey'));
      }
    } finally {
      setIsSubmitting(false);
    }
  };

  return (
    <main className={styles.page}>
      <section className={styles.storyPanel} aria-label="spring-ai-rag">
        <div className={styles.storyBrand}>spring-ai-rag</div>
        <p className={styles.storyKicker}>{t('unlock.storyKicker')}</p>
        <h2 className={styles.storyTitle}>{t('unlock.storyTitle')}</h2>
        <p className={styles.storyDescription}>{t('unlock.storyDescription')}</p>
        <ul className={styles.storyList}>
          <li>{t('unlock.storyEvidence')}</li>
          <li>{t('unlock.storyAcl')}</li>
          <li>{t('unlock.storyChannels')}</li>
        </ul>
      </section>
      <section className={styles.panel} aria-labelledby="unlock-title">
        <div className={styles.brand}>spring-ai-rag</div>
        <h1 id="unlock-title" className={styles.title}>{t('unlock.title')}</h1>
        <ImeSafeForm onSubmit={handleSubmit} className={styles.form}>
          <label htmlFor="root-api-key" className={styles.label}>
            {t('unlock.rootApiKey')}
          </label>
          <input
            id="root-api-key"
            data-testid="root-api-key"
            type="password"
            value={rootApiKey}
            onChange={event => setRootApiKey(event.target.value)}
            autoComplete="off"
            autoFocus
            className={styles.input}
            aria-invalid={Boolean(error)}
            aria-describedby={error ? 'unlock-error' : undefined}
          />
          {error && (
            <div id="unlock-error" className={styles.error} role="alert">
              {error}
            </div>
          )}
          <button
            type="submit"
            className={styles.submit}
            disabled={isSubmitting || !rootApiKey.trim()}
          >
            {isSubmitting ? t('unlock.unlocking') : t('unlock.submit')}
          </button>
        </ImeSafeForm>
        <SsoLoginButton />
        <p className={styles.securityNote}>{t('unlock.memoryOnly')}</p>
      </section>
    </main>
  );
}
