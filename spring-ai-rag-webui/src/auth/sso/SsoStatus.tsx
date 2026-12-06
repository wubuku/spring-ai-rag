import { useEffect, useState, type FormEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { Button } from '../../components/Button';
import { useOptionalSsoAuth } from './SsoAuthContext';
import styles from './SsoStatus.module.css';

/** 未登录时显示单点登录入口；整页跳转后由 BFF 完成授权码流程。 */
export function SsoLoginButton() {
  const { t } = useTranslation();
  const sso = useOptionalSsoAuth();
  if (sso?.status !== 'anonymous') return null;
  return (
    <Button
      variant="primary"
      className={styles.loginButton}
      data-testid="sso-login"
      onClick={() => { window.location.assign(sso.loginUrl); }}
    >
      {t('sso.login')}
    </Button>
  );
}

/** 已登录时展示主体/租户状态、可选租户切换与登出；CSRF 只从内存态读取。 */
export function SsoSessionPanel() {
  const { t } = useTranslation();
  const sso = useOptionalSsoAuth();
  const [selectedTenant, setSelectedTenant] = useState('');
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  const session = sso?.status === 'authenticated' ? sso.session : null;

  useEffect(() => {
    if (session) setSelectedTenant(session.tenantId);
  }, [session?.tenantId]);

  if (!sso || !session) return null;

  const handleSwitch = async (event: FormEvent) => {
    event.preventDefault();
    if (busy || selectedTenant === session.tenantId) return;
    setBusy(true);
    setFailed(false);
    try {
      await sso.switchTenant(selectedTenant);
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  };

  const handleLogout = async () => {
    if (busy) return;
    setBusy(true);
    setFailed(false);
    try {
      await sso.logout();
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className={styles.panel} data-testid="sso-session">
      <div className={styles.identity}>
        {t('sso.session', {
          subject: session.subject,
          tenantId: session.tenantId,
          role: sso.workspaceRole ?? 'TENANT_USER',
        })}
      </div>
      {session.availableTenants.length > 1 && (
        <form className={styles.switchForm} onSubmit={handleSwitch}>
          <label htmlFor="sso-tenant-select" className={styles.label}>
            {t('sso.tenant')}
          </label>
          <select
            id="sso-tenant-select"
            className={styles.select}
            data-testid="sso-tenant-select"
            value={selectedTenant}
            onChange={event => setSelectedTenant(event.target.value)}
          >
            {session.availableTenants.map(tenantId => (
              <option key={tenantId} value={tenantId}>{tenantId}</option>
            ))}
          </select>
          <Button type="submit" disabled={busy || selectedTenant === session.tenantId}>
            {busy ? t('sso.switching') : t('sso.switch')}
          </Button>
        </form>
      )}
      {failed && <div className={styles.error} role="alert">{t('sso.error')}</div>}
      <Button
        className={styles.logout}
        data-testid="sso-logout"
        onClick={handleLogout}
        disabled={busy}
      >
        {t('sso.logout')}
      </Button>
    </div>
  );
}
