import { useMemo, useState } from 'react';
import { ConfirmDialog } from '../components/Dialog/ConfirmDialog';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import {
  apiKeysApi,
  type ApiKeyCreatedResponse,
  type ApiKeyCreateRequest,
  type ApiKeyRotationResponse,
  type ApiPrincipalPolicyUpdateRequest,
  type ApiPrincipalResponse,
} from '../api/apikeys';
import { collectionsApi } from '../api/collections';
import { PageHeader } from '../components/ui';
import { useToast } from '../components/Toast';
import { useClipboardCopy } from '../hooks/useClipboardCopy';
import { Dialog } from '../components/Dialog';
import { ImeSafeForm } from '../components/ImeSafeForm';
import { Button } from '../components/Button';
import { failureMessage } from '../utils/failureReason';
import { EmptyState, QueryErrorBanner, StatusBadge } from '../components/ui';
import { dataGridClassNames } from '../components/ui/DataTable';
import { Card } from '../components/Card';
import { Search } from 'lucide-react';
import styles from './ApiKeys.module.css';
import { formatAbsolute, toDateTimeLocalValue } from '../utils/time';
import { useOptionalApiKeyAuth } from '../auth/ApiKeyAuthContext';

const DEFAULT_EXPIRY_DAYS = 365;
const READ_ONLY_CAPABILITIES = ['RAG_READ'];
const FULL_CAPABILITIES = ['RAG_READ', 'RAG_WRITE'];
const API_PRINCIPALS_QUERY_KEY = ['api-principals'] as const;

type ApiPrincipalQueryData = Awaited<
  ReturnType<typeof apiKeysApi.listPrincipals>
>;

function normalizedCapabilities(capabilities?: string[]): string[] {
  return capabilities?.length ? capabilities : FULL_CAPABILITIES;
}

function toLocalDateTimeInput(date: Date): string {
  const pad = (value: number) => String(value).padStart(2, '0');
  return [
    date.getFullYear(),
    '-',
    pad(date.getMonth() + 1),
    '-',
    pad(date.getDate()),
    'T',
    pad(date.getHours()),
    ':',
    pad(date.getMinutes()),
  ].join('');
}

function createExpiryDefaults() {
  const now = new Date();
  const minimum = new Date(now.getTime() + 5 * 60 * 1000);
  const suggested = new Date(
    now.getTime() + DEFAULT_EXPIRY_DAYS * 24 * 60 * 60 * 1000,
  );
  return {
    minimum: toLocalDateTimeInput(minimum),
    suggested: toLocalDateTimeInput(suggested),
  };
}

// Batch 938. The `try/catch` this replaced could never fire: `new Date('garbage')`
// does not throw — it returns an Invalid Date, and `toLocaleString()` on one returns
// the *string* "Invalid Date", which is what a user saw in the key table. It also
// returned `dateStr` on failure, printing the raw wire value.
function formatDateTime(dateStr?: string, locale?: string): string {
  return formatAbsolute(dateStr, locale);
}

function principalFromCreatedKey(
  created: ApiKeyCreatedResponse,
): ApiPrincipalResponse {
  const now = new Date().toISOString();
  return {
    principalId: created.principalId,
    name: created.name,
    role: 'NORMAL',
    capabilities: normalizedCapabilities(created.capabilities),
    allowedCollectionKeys: created.allowedCollectionKeys,
    expiresAt: created.expiresAt,
    requestsPerMinute: created.requestsPerMinute,
    policyVersion: created.policyVersion,
    status: 'ACTIVE',
    currentCredentialId: created.keyId,
    currentCredentialVersion: created.credentialVersion,
    rotationPending: false,
    createdAt: now,
    updatedAt: now,
  };
}

export function ApiKeys() {
  const { t } = useTranslation();
  const workspaceRole = useOptionalApiKeyAuth()?.workspaceRole ?? null;
  const [showCreate, setShowCreate] = useState(false);
  return (
    <div>
      <PageHeader
        title={t('apiKeys.title')}
        description={t('apiKeys.subtitle')}
        actions={(
          <div className={styles.toolbar}>
          <Button variant="primary" onClick={() => setShowCreate(true)}>
            {t('apiKeys.createKey')}
          </Button>
          </div>
        )}
      />
      {workspaceRole === 'TENANT_ADMIN' && (
        <div data-testid="tenant-admin-scope-note" style={{ marginBottom: '1rem' }}>
          {t('apiKeys.tenantAdminScope')}
        </div>
      )}
      <KeyList onCreate={() => setShowCreate(true)} />
      {showCreate && <CreateKeyModal onClose={() => setShowCreate(false)} />}
    </div>
  );
}

// ==================== Key List ====================

function KeyList({ onCreate }: { onCreate: () => void }) {
  const { t } = useTranslation();
  const [showRotate, setShowRotate] = useState<ApiPrincipalResponse | null>(null);
  const [showEdit, setShowEdit] = useState<ApiPrincipalResponse | null>(null);
  const [query, setQuery] = useState('');
  const [statusFilter, setStatusFilter] = useState('ALL');
  // Batch 874. `refetch` was not destructured because the only failure display
  // was a word with no action attached to it; a read that failed could not be
  // repeated without a full page reload.
  const { data, isPending, isError, error, refetch } = useQuery({
    queryKey: API_PRINCIPALS_QUERY_KEY,
    queryFn: () => apiKeysApi.listPrincipals(),
  });

  const principals = useMemo(() => data?.data ?? [], [data?.data]);
  const summary = useMemo(() => {
    const now = Date.now();
    const weekLater = now + 7 * 24 * 60 * 60 * 1000;
    return {
      total: principals.length,
      active: principals.filter(principal => principal.status === 'ACTIVE').length,
      expiring: principals.filter(principal => {
        if (principal.status !== 'ACTIVE' || !principal.expiresAt) return false;
        const expiresAt = Date.parse(principal.expiresAt);
        return Number.isFinite(expiresAt) && expiresAt > now && expiresAt <= weekLater;
      }).length,
      rotating: principals.filter(principal => principal.rotationPending).length,
    };
  }, [principals]);

  const visiblePrincipals = useMemo(() => {
    const keyword = query.trim().toLocaleLowerCase();
    return principals.filter(principal => {
      const matchesQuery = !keyword || [
        principal.name,
        principal.principalId,
        principal.currentCredentialId,
        ...(principal.capabilities ?? []),
      ].some(value => value?.toLocaleLowerCase().includes(keyword));
      const matchesStatus = statusFilter === 'ALL'
        || (statusFilter === 'ROTATING' && principal.rotationPending)
        || principal.status === statusFilter;
      return matchesQuery && matchesStatus;
    });
  }, [principals, query, statusFilter]);

  return (
    <div>
      {principals.length > 0 && (
        <>
          <div className={styles.summaryGrid} data-testid="api-key-summary">
            <Card><span>{t('apiKeys.totalPrincipals')}</span><strong>{summary.total}</strong></Card>
            <Card><span>{t('apiKeys.active')}</span><strong>{summary.active}</strong></Card>
            <Card><span>{t('apiKeys.expiringSoon')}</span><strong>{summary.expiring}</strong></Card>
            <Card><span>{t('apiKeys.rotationPending')}</span><strong>{summary.rotating}</strong></Card>
          </div>
          <div className={styles.filterBar}>
            <label className={styles.searchField}>
              <Search size={16} aria-hidden="true" />
              <span className="sr-only">{t('apiKeys.searchPlaceholder')}</span>
              <input
                type="search"
                value={query}
                placeholder={t('apiKeys.searchPlaceholder')}
                onChange={event => setQuery(event.target.value)}
              />
            </label>
            <label className={styles.statusField}>
              <span className="sr-only">{t('apiKeys.statusFilter')}</span>
              <select
                value={statusFilter}
                aria-label={t('apiKeys.statusFilter')}
                onChange={event => setStatusFilter(event.target.value)}
              >
                <option value="ALL">{t('apiKeys.allStatuses')}</option>
                <option value="ACTIVE">{t('apiKeys.active')}</option>
                <option value="ROTATING">{t('apiKeys.rotationPending')}</option>
                <option value="EXPIRED">{t('apiKeys.expired')}</option>
                <option value="REVOKED">{t('apiKeys.revoked')}</option>
              </select>
            </label>
            <span className={styles.filterCount}>
              {t('apiKeys.showingCount', { shown: visiblePrincipals.length, total: principals.length })}
            </span>
          </div>
        </>
      )}

      {isPending ? (
        <div className={styles.loading}>{t('common.loading')}</div>
      ) : isError ? (
        // Batch 874. This rendered <EmptyState>{t('common.error')}</EmptyState>,
        // which is the same primitive, the same box and the same weight as the
        // "no keys yet" branch immediately below it. A user whose credential
        // store was down could not tell that from a user who has not created a
        // key yet, and had no way to try again. Metrics.tsx carried a comment
        // recording the identical bug being fixed there; this file never got
        // the same treatment, which is what the new gate now prevents.
        <QueryErrorBanner
          onRetry={() => void refetch()}
          retryLabel={t('common.retry')}
          detail={error instanceof Error ? error.message : undefined}
        >
          {t('apiKeys.loadFailed')}
        </QueryErrorBanner>
      ) : !principals.length ? (
        <EmptyState>
          <span>{t('apiKeys.noKeys')}</span>
          <Button variant="primary" onClick={onCreate}>
            {t('apiKeys.createFirst')}
          </Button>
        </EmptyState>
      ) : visiblePrincipals.length === 0 ? (
        <EmptyState>{t('apiKeys.noMatchingKeys')}</EmptyState>
      ) : (
        <div className={`${styles.table} ${dataGridClassNames.table}`}>
          <div className={`${styles.tableHead} ${dataGridClassNames.header}`}>
            <span>{t('apiKeys.name')}</span>
            <span>{t('apiKeys.principalId')}</span>
            <span>{t('apiKeys.credential')}</span>
            <span>{t('apiKeys.profile')}</span>
            <span>{t('apiKeys.capabilities')}</span>
            <span>{t('apiKeys.collectionAccess')}</span>
            <span>{t('apiKeys.quota')}</span>
            <span>{t('apiKeys.lastUsed')}</span>
            <span>{t('apiKeys.status')}</span>
            <span>{t('apiKeys.expires')}</span>
            <span>{t('common.actions')}</span>
          </div>
          {visiblePrincipals.map(principal => (
            <PrincipalRow
              key={principal.principalId}
              principal={principal}
              onEdit={() => setShowEdit(principal)}
              onRotate={() => setShowRotate(principal)}
            />
          ))}
        </div>
      )}

      {showRotate && (
        <RotateKeyModal
          principal={showRotate}
          onClose={() => setShowRotate(null)}
        />
      )}
      {showEdit && (
        <EditPolicyModal
          principal={showEdit}
          onClose={() => setShowEdit(null)}
        />
      )}
    </div>
  );
}

function PrincipalRow({
  principal,
  onEdit,
  onRotate,
}: {
  principal: ApiPrincipalResponse;
  onEdit: () => void;
  onRotate: () => void;
}) {
  const { t, i18n } = useTranslation();
  const queryClient = useQueryClient();
  const { showToast } = useToast();
  // Revoking is the one action on this card with no way back: the credential
  // stops working for every client holding it, immediately. Rotation in the same
  // card is staged behind a dialog; revocation was one click. Batch 812.
  const [confirmingRevoke, setConfirmingRevoke] = useState(false);

  const revokeMutation = useMutation({
    mutationFn: () => apiKeysApi.revokeKey(principal.currentCredentialId!),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['api-principals'] });
      showToast(t('apiKeys.revoked'), 'success');
    },
    onError: (error) => {
      showToast(failureMessage(t, 'apiKeys.revokeError', error), 'error');
    },
  });

  const completeRotationMutation = useMutation({
    mutationKey: ['complete-api-key-rotation', principal.pendingRotationId],
    mutationFn: () => apiKeysApi.completeRotation(principal.pendingRotationId!),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['api-principals'] });
      showToast(t('apiKeys.rotationCompleted'), 'success');
    },
    onError: (error) => {
      showToast(
        failureMessage(t, 'apiKeys.rotationCompleteError', error),
        'error',
      );
    },
  });

  const cancelRotationMutation = useMutation({
    mutationKey: ['cancel-api-key-rotation', principal.pendingRotationId],
    mutationFn: () => apiKeysApi.cancelRotation(principal.pendingRotationId!),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['api-principals'] });
      showToast(t('apiKeys.rotationCanceled'), 'success');
    },
    onError: (error) => {
      showToast(
        failureMessage(t, 'apiKeys.rotationCancelError', error),
        'error',
      );
    },
  });

  const statusBadge = getStatusBadge(principal.status, t);
  const rotationPending = Boolean(
    principal.rotationPending && principal.pendingRotationId,
  );

  return (
    <div
      className={`${styles.tableRow} ${dataGridClassNames.row}`}
      data-testid="api-principal-row"
    >
      <span className={styles.name} data-label={t('apiKeys.name')}>{principal.name}</span>
      <span
        className={styles.keyId}
        data-label={t('apiKeys.principalId')}
        title={principal.principalId}
      >
        {principal.principalId}
      </span>
      <span className={styles.credential} data-label={t('apiKeys.credential')}>
        {principal.currentCredentialId ? (
          <>
            <small>{t('apiKeys.currentCredential')}</small>
            <code title={principal.currentCredentialId}>
              {principal.currentCredentialId}
            </code>
            <small>v{principal.currentCredentialVersion}</small>
            {rotationPending && principal.retiringCredentialId && (
              <span className={styles.retiringCredential}>
                <small>{t('apiKeys.retiringCredential')}</small>
                <code title={principal.retiringCredentialId}>
                  {principal.retiringCredentialId}
                </code>
                <small>v{principal.retiringCredentialVersion}</small>
              </span>
            )}
          </>
        ) : '—'}
      </span>
      <span data-label={t('apiKeys.profile')}>{getRoleBadge(principal.role, t)}</span>
      <span className={styles.capabilities} data-label={t('apiKeys.capabilities')}>
        {normalizedCapabilities(principal.capabilities).map(capability => (
          <code key={capability}>{capability}</code>
        ))}
      </span>
      <span className={styles.scope} data-label={t('apiKeys.collectionAccess')}>
        {principal.allowedCollectionKeys?.length
          ? principal.allowedCollectionKeys.join(', ')
          : t('apiKeys.allCollections')}
      </span>
      <span data-label={t('apiKeys.quota')}>
        {principal.requestsPerMinute ?? t('apiKeys.defaultQuota')}
      </span>
      <span className={styles.date} data-label={t('apiKeys.lastUsed')}>
        {formatDateTime(principal.lastUsedAt, i18n.language)}
      </span>
      <span className={styles.statusStack} data-label={t('apiKeys.status')}>
        {statusBadge}
        {rotationPending && (
          <>
            <StatusBadge tone="warning">
              {t('apiKeys.rotationPending')}
            </StatusBadge>
            <small>
              {t('apiKeys.rotationDeadline', {
                deadline: formatDateTime(principal.rotationExpiresAt, i18n.language),
              })}
            </small>
          </>
        )}
      </span>
      <span className={styles.date} data-label={t('apiKeys.expires')}>
        {formatDateTime(principal.expiresAt, i18n.language)}
      </span>
      <span className={styles.rowActions} data-label={t('common.actions')}>
        <Button
          variant="link"
          onClick={onEdit}
          disabled={principal.status !== 'ACTIVE'}
        >
          {t('apiKeys.editPolicy')}
        </Button>
        <Button
          variant="link"
          onClick={onRotate}
          disabled={
            principal.status !== 'ACTIVE'
            || !principal.currentCredentialId
            || rotationPending
          }
          title={
            rotationPending
              ? t('apiKeys.rotationAlreadyPending')
              : t('apiKeys.rotateTooltip')
          }
        >
          {t('apiKeys.rotate')}
        </Button>
        {rotationPending && (
          <>
            <Button
              variant="link"
              onClick={() => completeRotationMutation.mutate()}
              disabled={
                completeRotationMutation.isPending
                || cancelRotationMutation.isPending
              }
            >
              {t('apiKeys.completeRotation')}
            </Button>
            <Button
              variant="link"
              onClick={() => cancelRotationMutation.mutate()}
              disabled={
                completeRotationMutation.isPending
                || cancelRotationMutation.isPending
              }
            >
              {t('apiKeys.cancelRotation')}
            </Button>
          </>
        )}
        <Button
          variant="link"
          onClick={() => setConfirmingRevoke(true)}
          disabled={
            revokeMutation.isPending
            || principal.status !== 'ACTIVE'
            || !principal.currentCredentialId
          }
          style={{ color: 'var(--color-error)' }}
        >
          {t('apiKeys.revoke')}
        </Button>
      </span>
      <ConfirmDialog
        open={confirmingRevoke}
        title={t('apiKeys.revoke')}
        description={t('apiKeys.revokeConfirm')}
        confirmLabel={t('apiKeys.revoke')}
        cancelLabel={t('common.cancel')}
        danger
        pending={revokeMutation.isPending}
        onConfirm={() => {
          setConfirmingRevoke(false);
          revokeMutation.mutate();
        }}
        onClose={() => setConfirmingRevoke(false)}
      />
    </div>
  );
}

function getRoleBadge(role: string | undefined, t: (key: string) => string) {
  if (role === 'ADMIN') {
    return <StatusBadge tone="primary">{t('apiKeys.admin')}</StatusBadge>;
  }
  if (role === 'NORMAL') {
    return <StatusBadge tone="neutral">{t('apiKeys.normal')}</StatusBadge>;
  }
  return <StatusBadge tone="neutral">—</StatusBadge>;
}

function getStatusBadge(status: ApiPrincipalResponse['status'], t: (key: string) => string) {
  if (status === 'REVOKED') {
    return <StatusBadge tone="neutral">{t('apiKeys.revoked')}</StatusBadge>;
  }
  if (status === 'EXPIRED') {
    return <StatusBadge tone="error">{t('apiKeys.expired')}</StatusBadge>;
  }
  return <StatusBadge tone="success">{t('apiKeys.active')}</StatusBadge>;
}

// ==================== Create Key Modal ====================

function CreateKeyModal({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation();
  const [name, setName] = useState('');
  const [expiryDefaults] = useState(createExpiryDefaults);
  const [capabilities, setCapabilities] = useState<string[]>(FULL_CAPABILITIES);
  const [restrictCollections, setRestrictCollections] = useState(false);
  const [selectedCollectionKeys, setSelectedCollectionKeys] = useState<string[]>([]);
  const [createdKey, setCreatedKey] = useState<ApiKeyCreatedResponse | null>(null);
  const { showToast } = useToast();
  const copyToClipboard = useClipboardCopy();
  const queryClient = useQueryClient();
  const collectionsQuery = useQuery({
    queryKey: ['collections', 'api-key-scope'],
    queryFn: () => collectionsApi.list({ page: 0, size: 200 }),
  });

  const createMutation = useMutation({
    mutationFn: (data: ApiKeyCreateRequest) => apiKeysApi.createKey(data),
    onMutate: () => queryClient.cancelQueries({
      queryKey: API_PRINCIPALS_QUERY_KEY,
    }),
    onSuccess: (response) => {
      const created = response.data;
      const createdPrincipal = principalFromCreatedKey(created);
      setCreatedKey(created);
      queryClient.setQueryData<ApiPrincipalQueryData>(
        API_PRINCIPALS_QUERY_KEY,
        current => current ? ({
          ...current,
          data: [
            createdPrincipal,
            ...current.data.filter(
              principal => principal.principalId !== created.principalId,
            ),
          ],
        }) : current,
      );
      void queryClient.invalidateQueries({
        queryKey: API_PRINCIPALS_QUERY_KEY,
      });
    },
    onError: (error) => {
      void queryClient.invalidateQueries({
        queryKey: API_PRINCIPALS_QUERY_KEY,
      });
      showToast(failureMessage(t, 'apiKeys.createError', error), 'error');
    },
  });

  const handleSubmit = (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const expiresAtValue = new FormData(e.currentTarget).get('expiresAt');
    const quotaValue = new FormData(e.currentTarget).get('requestsPerMinute');
    if (!name.trim()
        || typeof expiresAtValue !== 'string'
        || !expiresAtValue) {
      return;
    }
    const data: ApiKeyCreateRequest = {
      name: name.trim(),
      expiresAt: expiresAtValue.length === 16
        ? `${expiresAtValue}:00`
        : expiresAtValue,
      capabilities,
    };
    if (restrictCollections) {
      data.allowedCollectionKeys = selectedCollectionKeys;
    }
    if (typeof quotaValue === 'string' && quotaValue.trim()) {
      data.requestsPerMinute = Number(quotaValue);
    }
    createMutation.mutate(data);
  };

  const toggleCollection = (collectionKey: string) => {
    setSelectedCollectionKeys(current =>
      current.includes(collectionKey)
        ? current.filter(key => key !== collectionKey)
        : [...current, collectionKey],
    );
  };

  const handleClose = () => {
    setCreatedKey(null);
    onClose();
  };

  const copyRawKey = async () => {
    if (!createdKey) return;
    await copyToClipboard(createdKey.rawKey, {
      success: 'apiKeys.copied',
      failure: 'apiKeys.copyFailed',
    });
  };

  return (
    <Dialog
      open
      title={t('apiKeys.createKey')}
      onClose={handleClose}
      closeDisabled={createMutation.isPending}
      size="large"
    >
        {!createdKey ? (
          <ImeSafeForm onSubmit={handleSubmit}>
            <div className={styles.formGroup}>
              <label className={styles.label} htmlFor="api-key-name">{t('apiKeys.name')} *</label>
              <input
                id="api-key-name"
                type="text"
                className={styles.input}
                value={name}
                onChange={e => setName(e.target.value)}
                placeholder={t('apiKeys.namePlaceholder')}
                required
                maxLength={255}
              />
            </div>
            <div className={styles.formGroup}>
              <label className={styles.label} htmlFor="api-key-expires-at">{t('apiKeys.expiresAt')} {t('common.required')}</label>
              <input
                id="api-key-expires-at"
                type="datetime-local"
                name="expiresAt"
                className={styles.input}
                defaultValue={expiryDefaults.suggested}
                min={expiryDefaults.minimum}
                required
              />
              <div className={styles.hint}>{t('apiKeys.expiresAtHint')}</div>
            </div>
            <div className={styles.formGroup}>
              <span className={styles.label}>{t('apiKeys.profile')}</span>
              <StatusBadge tone="neutral">
                {t('apiKeys.normal')}
              </StatusBadge>
              <div className={styles.hint}>{t('apiKeys.normalHint')}</div>
            </div>
            <CapabilitySelector
              capabilities={capabilities}
              onChange={setCapabilities}
            />
            <div className={styles.formGroup}>
              <label className={styles.label} htmlFor="create-key-quota">
                {t('apiKeys.quota')}
              </label>
              <input
                id="create-key-quota"
                type="number"
                name="requestsPerMinute"
                className={styles.input}
                min="1"
                max="1000000"
                placeholder={t('apiKeys.quotaPlaceholder')}
              />
              <div className={styles.hint}>{t('apiKeys.quotaHint')}</div>
            </div>
            <fieldset className={styles.scopeFieldset}>
              <legend className={styles.label}>{t('apiKeys.collectionAccess')}</legend>
              <label className={styles.scopeOption}>
                <input
                  type="radio"
                  name="collectionScope"
                  checked={!restrictCollections}
                  onChange={() => setRestrictCollections(false)}
                />
                <span>
                  <strong>{t('apiKeys.allCollections')}</strong>
                  <small>{t('apiKeys.allCollectionsHint')}</small>
                </span>
              </label>
              <label className={styles.scopeOption}>
                <input
                  type="radio"
                  name="collectionScope"
                  checked={restrictCollections}
                  onChange={() => setRestrictCollections(true)}
                />
                <span>
                  <strong>{t('apiKeys.selectedCollections')}</strong>
                  <small>{t('apiKeys.selectedCollectionsHint')}</small>
                </span>
              </label>
              {restrictCollections && (
                <div className={styles.collectionSelector}>
                  {collectionsQuery.isPending ? (
                    <div className={styles.hint}>{t('common.loading')}</div>
                  ) : collectionsQuery.isError ? (
                    // Batch 874. This one at least said so, so it was not the
                    // "failure looks like emptiness" bug — but it was a
                    // hand-rolled panel with no way to try again, on a read that
                    // is transient by nature.
                    <QueryErrorBanner
                      onRetry={() => void collectionsQuery.refetch()}
                      retryLabel={t('common.retry')}
                      detail={
                        collectionsQuery.error instanceof Error
                          ? collectionsQuery.error.message
                          : undefined
                      }
                    >
                      {t('apiKeys.collectionsLoadError')}
                    </QueryErrorBanner>
                  ) : !collectionsQuery.data?.data?.collections?.length ? (
                    <div className={styles.hint}>{t('collections.noCollections')}</div>
                  ) : (
                    collectionsQuery.data.data.collections.map(collection => (
                      <label className={styles.collectionOption} key={collection.collectionKey}>
                        <input
                          type="checkbox"
                          checked={selectedCollectionKeys.includes(collection.collectionKey)}
                          onChange={() => toggleCollection(collection.collectionKey)}
                        />
                        <span>{collection.name}</span>
                        <code>{collection.collectionKey}</code>
                      </label>
                    ))
                  )}
                </div>
              )}
            </fieldset>
            <div className={styles.modalActions}>
              <Button type="button" variant="secondary" onClick={handleClose}>
                {t('common.cancel')}
              </Button>
              <Button
                type="submit"
                variant="primary"
                disabled={
                  createMutation.isPending
                  || !name.trim()
                  || (restrictCollections && selectedCollectionKeys.length === 0)
                }
              >
                {createMutation.isPending ? t('common.loading') : t('apiKeys.create')}
              </Button>
            </div>
          </ImeSafeForm>
        ) : (
          <div>
            <p style={{ marginBottom: '0.75rem', color: 'var(--color-text-muted)', fontSize: '0.875rem' }}>
              {t('apiKeys.keyCreated')}
            </p>
            <div className={styles.rawKeyBox}>
              <div className={styles.rawKeyLabel}>{t('apiKeys.name')}</div>
              <div className={styles.name}>{createdKey.name}</div>
              <div className={styles.rawKeyLabel} style={{ marginTop: '0.75rem' }}>{t('apiKeys.keyId')}</div>
              <div className={styles.mono}>{createdKey.keyId}</div>
              <div className={styles.rawKeyLabel} style={{ marginTop: '0.75rem' }}>{t('apiKeys.rawKey')}</div>
              <div className={styles.rawKeyRow}>
                <div className={styles.rawKey}>{createdKey.rawKey}</div>
                <button type="button" className={styles.copyBtn} onClick={copyRawKey}>
                  {t('apiKeys.copy')}
                </button>
              </div>
              <div className={styles.rawKeyLabel} style={{ marginTop: '0.75rem' }}>
                {t('apiKeys.capabilities')}
              </div>
              <div className={styles.capabilities}>
                {normalizedCapabilities(createdKey.capabilities).map(capability => (
                  <code key={capability}>{capability}</code>
                ))}
              </div>
              <div className={styles.rawKeyLabel} style={{ marginTop: '0.75rem' }}>
                {t('apiKeys.collectionAccess')}
              </div>
              <div className={styles.scope}>
                {createdKey.allowedCollectionKeys?.length
                  ? createdKey.allowedCollectionKeys.join(', ')
                  : t('apiKeys.allCollections')}
              </div>
              <div className={styles.rawKeyLabel} style={{ marginTop: '0.75rem' }}>
                {t('apiKeys.quota')}
              </div>
              <div>{createdKey.requestsPerMinute ?? t('apiKeys.defaultQuota')}</div>
              <div className={styles.warning}>{createdKey.warning}</div>
            </div>
            <div className={styles.modalActions}>
              <Button variant="primary" onClick={handleClose}>
                {t('common.close')}
              </Button>
            </div>
          </div>
        )}
    </Dialog>
  );
}

// ==================== Edit Principal Policy Modal ====================

function EditPolicyModal({
  principal,
  onClose,
}: {
  principal: ApiPrincipalResponse;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const [name, setName] = useState(principal.name);
  const [expiryDefaults] = useState(createExpiryDefaults);
  const [expiresAt, setExpiresAt] = useState(toDateTimeLocalValue(principal.expiresAt));
  const [restrictCollections, setRestrictCollections] = useState(
    Boolean(principal.allowedCollectionKeys?.length),
  );
  const [selectedCollectionKeys, setSelectedCollectionKeys] = useState<string[]>(
    principal.allowedCollectionKeys ?? [],
  );
  const [requestsPerMinute, setRequestsPerMinute] = useState(
    principal.requestsPerMinute?.toString() ?? '',
  );
  const [capabilities, setCapabilities] = useState<string[]>(
    normalizedCapabilities(principal.capabilities),
  );
  const queryClient = useQueryClient();
  const { showToast } = useToast();
  const collectionsQuery = useQuery({
    queryKey: ['collections', 'api-key-scope'],
    queryFn: () => collectionsApi.list({ page: 0, size: 200 }),
  });

  const updateMutation = useMutation({
    mutationFn: (data: ApiPrincipalPolicyUpdateRequest) =>
      apiKeysApi.updatePolicy(principal.principalId, data),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['api-principals'] });
      showToast(t('apiKeys.policyUpdated'), 'success');
      onClose();
    },
    onError: (error) => {
      showToast(failureMessage(t, 'apiKeys.policyUpdateError', error), 'error');
    },
  });

  const toggleCollection = (collectionKey: string) => {
    setSelectedCollectionKeys(current =>
      current.includes(collectionKey)
        ? current.filter(key => key !== collectionKey)
        : [...current, collectionKey],
    );
  };

  const handleSubmit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!name.trim() || !expiresAt
        || (restrictCollections && selectedCollectionKeys.length === 0)) {
      return;
    }
    const policy: ApiPrincipalPolicyUpdateRequest = {
      expectedPolicyVersion: principal.policyVersion,
      name: name.trim(),
      expiresAt: expiresAt.length === 16 ? `${expiresAt}:00` : expiresAt,
      capabilities,
    };
    if (restrictCollections) {
      policy.allowedCollectionKeys = selectedCollectionKeys;
    }
    if (requestsPerMinute.trim()) {
      policy.requestsPerMinute = Number(requestsPerMinute);
    }
    updateMutation.mutate(policy);
  };

  return (
    <Dialog
      open
      title={t('apiKeys.editPolicy')}
      onClose={onClose}
      closeDisabled={updateMutation.isPending}
      size="large"
    >
        <ImeSafeForm onSubmit={handleSubmit}>
          <div className={styles.formGroup}>
            <label className={styles.label} htmlFor="policy-name">{t('apiKeys.name')} *</label>
            <input
              id="policy-name"
              className={styles.input}
              value={name}
              onChange={event => setName(event.target.value)}
              required
              maxLength={255}
            />
          </div>
          <div className={styles.formGroup}>
            <label className={styles.label} htmlFor="policy-expiry">
              {t('apiKeys.expiresAt')} {t('common.required')}
            </label>
            <input
              id="policy-expiry"
              type="datetime-local"
              className={styles.input}
              value={expiresAt}
              min={expiryDefaults.minimum}
              onChange={event => setExpiresAt(event.target.value)}
              required
            />
          </div>
          <div className={styles.formGroup}>
            <label className={styles.label} htmlFor="policy-quota">{t('apiKeys.quota')}</label>
            <input
              id="policy-quota"
              type="number"
              className={styles.input}
              min="1"
              max="1000000"
              value={requestsPerMinute}
              onChange={event => setRequestsPerMinute(event.target.value)}
              placeholder={t('apiKeys.quotaPlaceholder')}
            />
            <div className={styles.hint}>{t('apiKeys.quotaHint')}</div>
          </div>
          <CapabilitySelector
            capabilities={capabilities}
            onChange={setCapabilities}
            disabled={principal.role === 'ADMIN'}
          />
          <fieldset className={styles.scopeFieldset}>
            <legend className={styles.label}>{t('apiKeys.collectionAccess')}</legend>
            <label className={styles.scopeOption}>
              <input
                type="radio"
                name="policyCollectionScope"
                checked={!restrictCollections}
                onChange={() => setRestrictCollections(false)}
              />
              <span>
                <strong>{t('apiKeys.allCollections')}</strong>
                <small>{t('apiKeys.allCollectionsHint')}</small>
              </span>
            </label>
            <label className={styles.scopeOption}>
              <input
                type="radio"
                name="policyCollectionScope"
                checked={restrictCollections}
                onChange={() => setRestrictCollections(true)}
              />
              <span>
                <strong>{t('apiKeys.selectedCollections')}</strong>
                <small>{t('apiKeys.selectedCollectionsHint')}</small>
              </span>
            </label>
            {restrictCollections && (
              <div className={styles.collectionSelector}>
                {collectionsQuery.isPending ? (
                  <div className={styles.hint}>{t('common.loading')}</div>
                ) : collectionsQuery.isError ? (
                  <div className={styles.scopeError}>{t('apiKeys.collectionsLoadError')}</div>
                ) : !collectionsQuery.data?.data?.collections?.length ? (
                  <div className={styles.hint}>{t('collections.noCollections')}</div>
                ) : (
                  collectionsQuery.data.data.collections.map(collection => (
                    <label className={styles.collectionOption} key={collection.collectionKey}>
                      <input
                        type="checkbox"
                        checked={selectedCollectionKeys.includes(collection.collectionKey)}
                        onChange={() => toggleCollection(collection.collectionKey)}
                      />
                      <span>{collection.name}</span>
                      <code>{collection.collectionKey}</code>
                    </label>
                  ))
                )}
              </div>
            )}
          </fieldset>
          <div className={styles.modalActions}>
            <Button type="button" variant="secondary" onClick={onClose}>
              {t('common.cancel')}
            </Button>
            <Button
              type="submit"
              variant="primary"
              disabled={
                updateMutation.isPending
                || !name.trim()
                || !expiresAt
                || (restrictCollections && selectedCollectionKeys.length === 0)
              }
            >
              {updateMutation.isPending ? t('common.loading') : t('common.save')}
            </Button>
          </div>
        </ImeSafeForm>
    </Dialog>
  );
}

// ==================== Rotate Key Modal ====================

type RotationMode = 'staged' | 'immediate';

function RotateKeyModal({
  principal,
  onClose,
}: {
  principal: ApiPrincipalResponse;
  onClose: () => void;
}) {
  const { t, i18n } = useTranslation();
  const [mode, setMode] = useState<RotationMode>('staged');
  const [overlapSeconds, setOverlapSeconds] = useState('900');
  const [idempotencyKey] = useState(() => crypto.randomUUID());
  const [preparedRotation, setPreparedRotation] =
    useState<ApiKeyRotationResponse | null>(null);
  const [immediateKey, setImmediateKey] =
    useState<ApiKeyCreatedResponse | null>(null);
  const { showToast } = useToast();
  const copyToClipboard = useClipboardCopy();
  const queryClient = useQueryClient();

  const prepareMutation = useMutation({
    mutationKey: ['prepare-api-key-rotation', principal.principalId],
    mutationFn: ({
      overlap,
      requestKey,
    }: {
      overlap: number | undefined;
      requestKey: string;
    }) => apiKeysApi.prepareRotation(
      principal.currentCredentialId!,
      overlap,
      requestKey,
    ),
    onSuccess: (response) => {
      setPreparedRotation(response.data);
      queryClient.invalidateQueries({ queryKey: ['api-principals'] });
    },
    onError: (error) => {
      showToast(
        failureMessage(t, 'apiKeys.rotationPrepareError', error),
        'error',
      );
    },
  });

  const immediateMutation = useMutation({
    mutationKey: ['immediate-api-key-rotation', principal.principalId],
    mutationFn: () => apiKeysApi.rotateKey(principal.currentCredentialId!),
    onSuccess: (response) => {
      setImmediateKey(response.data);
      queryClient.invalidateQueries({ queryKey: ['api-principals'] });
    },
    onError: (error) => {
      showToast(failureMessage(t, 'apiKeys.rotateError', error), 'error');
    },
  });

  const handleClose = () => {
    setPreparedRotation(null);
    setImmediateKey(null);
    onClose();
  };

  const copyRawKey = async () => {
    const rawKey = preparedRotation?.rawKey ?? immediateKey?.rawKey;
    if (!rawKey) return;
    await copyToClipboard(rawKey, {
      success: 'apiKeys.copied',
      failure: 'apiKeys.copyFailed',
    });
  };

  const prepare = () => {
    const normalizedOverlap = overlapSeconds.trim()
      ? Number(overlapSeconds)
      : undefined;
    if (normalizedOverlap !== undefined
        && (!Number.isInteger(normalizedOverlap)
          || normalizedOverlap < 1
          || normalizedOverlap > 86400)) {
      return;
    }
    prepareMutation.mutate({
      overlap: normalizedOverlap,
      requestKey: idempotencyKey,
    });
  };

  const shownOnceSecret = preparedRotation?.rawKey ?? immediateKey?.rawKey;
  const completedResult = preparedRotation ?? immediateKey;

  return (
    <Dialog
      open
      title={t('apiKeys.rotateKey')}
      onClose={handleClose}
      closeDisabled={
        prepareMutation.isPending
        || immediateMutation.isPending
      }
      size="large"
    >
        {!completedResult ? (
          <div>
            <div className={styles.formGroup}>
              {/* 下面展示的是只读信息，不是表单控件——用 label 会让它变成
                  一个指向非控件的"标签"，对辅助技术毫无意义。改成说明性元素。 */}
              <div className={styles.label}>{t('apiKeys.credential')}</div>
              <div className={styles.mono} style={{ fontSize: '0.8rem' }}>
                {principal.currentCredentialId} (v{principal.currentCredentialVersion})
              </div>
            </div>
            <fieldset className={styles.scopeFieldset}>
              <legend className={styles.label}>{t('apiKeys.rotationMode')}</legend>
              <label className={styles.scopeOption}>
                <input
                  type="radio"
                  name="rotationMode"
                  checked={mode === 'staged'}
                  onChange={() => setMode('staged')}
                />
                <span>
                  <strong>{t('apiKeys.stagedRotation')}</strong>
                  <small>{t('apiKeys.stagedRotationHint')}</small>
                </span>
              </label>
              <label className={styles.scopeOption}>
                <input
                  type="radio"
                  name="rotationMode"
                  checked={mode === 'immediate'}
                  onChange={() => setMode('immediate')}
                />
                <span>
                  <strong>{t('apiKeys.immediateRotation')}</strong>
                  <small>{t('apiKeys.immediateRotationHint')}</small>
                </span>
              </label>
            </fieldset>
            {mode === 'staged' ? (
              <>
                <div className={styles.rotateInfo}>
                  {t('apiKeys.stagedRotationInfo')}
                </div>
                <div className={styles.formGroup}>
                  <label className={styles.label} htmlFor="rotation-overlap">
                    {t('apiKeys.overlapSeconds')}
                  </label>
                  <input
                    id="rotation-overlap"
                    type="number"
                    className={styles.input}
                    min="1"
                    max="86400"
                    step="1"
                    value={overlapSeconds}
                    onChange={event => setOverlapSeconds(event.target.value)}
                  />
                  <div className={styles.hint}>{t('apiKeys.overlapHint')}</div>
                </div>
              </>
            ) : (
              <div className={styles.dangerInfo}>
                {t('apiKeys.rotateInfo')}
              </div>
            )}
            <div className={styles.modalActions}>
              <Button type="button" variant="secondary" onClick={handleClose}>
                {t('common.cancel')}
              </Button>
              {mode === 'staged' ? (
                <Button
                  variant="primary"
                  onClick={prepare}
                  disabled={
                    prepareMutation.isPending
                    || !overlapSeconds.trim()
                    || Number(overlapSeconds) < 1
                    || Number(overlapSeconds) > 86400
                    || !Number.isInteger(Number(overlapSeconds))
                  }
                >
                  {prepareMutation.isPending
                    ? t('common.loading')
                    : t('apiKeys.prepareRotation')}
                </Button>
              ) : (
                <Button
                  variant="danger"
                  onClick={() => immediateMutation.mutate()}
                  disabled={immediateMutation.isPending}
                >
                  {immediateMutation.isPending
                    ? t('common.loading')
                    : t('apiKeys.rotateImmediately')}
                </Button>
              )}
            </div>
          </div>
        ) : (
          <div>
            <p style={{ marginBottom: '0.75rem', color: 'var(--color-text-muted)', fontSize: '0.875rem' }}>
              {preparedRotation
                ? shownOnceSecret
                  ? t('apiKeys.rotationPrepared')
                  : t('apiKeys.rotationReplayRecovered')
                : t('apiKeys.keyRotated')}
            </p>
            <div className={styles.rawKeyBox}>
              {immediateKey && (
                <>
                  <div className={styles.rawKeyLabel}>{t('apiKeys.name')}</div>
                  <div className={styles.name}>{immediateKey.name}</div>
                </>
              )}
              {preparedRotation && (
                <>
                  <div className={styles.rawKeyLabel}>{t('apiKeys.rotationId')}</div>
                  <div className={styles.mono}>{preparedRotation.rotationId}</div>
                </>
              )}
              <div className={styles.rawKeyLabel} style={{ marginTop: '0.75rem' }}>
                {t('apiKeys.keyId')}
              </div>
              <div className={styles.mono}>
                {preparedRotation?.keyId ?? immediateKey?.keyId}
              </div>
              {preparedRotation?.rotationExpiresAt && (
                <>
                  <div className={styles.rawKeyLabel} style={{ marginTop: '0.75rem' }}>
                    {t('apiKeys.overlapDeadline')}
                  </div>
                  <div>{formatDateTime(preparedRotation.rotationExpiresAt, i18n.language)}</div>
                </>
              )}
              {shownOnceSecret ? (
                <>
                  <div className={styles.rawKeyLabel} style={{ marginTop: '0.75rem' }}>
                    {t('apiKeys.rawKey')}
                  </div>
                  <div className={styles.rawKeyRow}>
                    <div className={styles.rawKey}>{shownOnceSecret}</div>
                    <button type="button" className={styles.copyBtn} onClick={copyRawKey}>
                      {t('apiKeys.copy')}
                    </button>
                  </div>
                  <div className={styles.warning}>
                    {preparedRotation
                      ? t('apiKeys.stagedSecretWarning')
                      : immediateKey?.warning}
                  </div>
                </>
              ) : (
                <div className={styles.recoveryInfo}>
                  {t('apiKeys.rotationReplayNoSecret')}
                </div>
              )}
            </div>
            <div className={styles.modalActions}>
              <Button variant="primary" onClick={handleClose}>
                {t('common.close')}
              </Button>
            </div>
          </div>
        )}
    </Dialog>
  );
}

function CapabilitySelector({
  capabilities,
  onChange,
  disabled = false,
}: {
  capabilities: string[];
  onChange: (capabilities: string[]) => void;
  disabled?: boolean;
}) {
  const { t } = useTranslation();
  const readOnly = capabilities.length === 1 && capabilities[0] === 'RAG_READ';
  return (
    <fieldset className={styles.scopeFieldset}>
      <legend className={styles.label}>{t('apiKeys.capabilities')}</legend>
      <label className={styles.scopeOption}>
        <input
          type="radio"
          name="apiCapability"
          aria-label="RAG_READ"
          checked={readOnly}
          disabled={disabled}
          onChange={() => onChange(READ_ONLY_CAPABILITIES)}
        />
        <span>
          <strong>RAG_READ</strong>
          <small>{t('apiKeys.readOnlyHint')}</small>
        </span>
      </label>
      <label className={styles.scopeOption}>
        <input
          type="radio"
          name="apiCapability"
          aria-label="RAG_READ, RAG_WRITE"
          checked={!readOnly}
          disabled={disabled}
          onChange={() => onChange(FULL_CAPABILITIES)}
        />
        <span>
          <strong>RAG_READ, RAG_WRITE</strong>
          <small>{disabled ? t('apiKeys.adminCapabilitiesHint') : t('apiKeys.readWriteHint')}</small>
        </span>
      </label>
    </fieldset>
  );
}
