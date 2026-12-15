import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  useEffect,
  useRef,
  useState,
  type ChangeEvent,
  type CompositionEvent,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useSearchParams } from 'react-router-dom';
import { embeddingsApi } from '../api/embeddings';
import type { DerivationRepairPreview } from '../api/embeddings';
import { Dialog } from '../components/Dialog';
import { Card } from '../components/Card';
import { useImeComposition } from '../utils/ime';
import { SHORT_ID_LENGTH, truncate } from '../utils/text';
import { failureMessage } from '../utils/failureReason';
import styles from './Embeddings.module.css';
import { EmptyState, PageHeader, QueryErrorBanner, StatusBadge } from '../components/ui';
import { Button } from '../components/Button';
import { dataTableClassNames } from '../components/ui/DataTable';

function jobStatusTone(status?: string): 'success' | 'info' | 'warning' | 'error' | 'neutral' {
  switch ((status ?? '').toUpperCase()) {
    case 'SUCCEEDED':
    case 'COMPLETED':
      return 'success';
    case 'RUNNING':
      return 'info';
    case 'QUEUED':
      return 'warning';
    case 'FAILED':
      return 'error';
    default:
      return 'neutral';
  }
}

function ImeSafeFilterInput({
  label,
  value,
  placeholder,
  onCommit,
}: {
  label: string;
  value: string;
  placeholder?: string;
  onCommit: (value: string) => void;
}) {
  const [draft, setDraft] = useState(value);
  const ime = useImeComposition();

  useEffect(() => {
    if (!ime.compositionActiveRef.current) {
      setDraft(value);
    }
  }, [ime.compositionActiveRef, value]);

  const handleChange = (event: ChangeEvent<HTMLInputElement>) => {
    const next = event.target.value;
    setDraft(next);
    if (!ime.isComposing(event)) {
      onCommit(next);
    }
  };

  const handleCompositionEnd = (
    event: CompositionEvent<HTMLInputElement>,
  ) => {
    ime.handleCompositionEnd();
    const next = event.currentTarget.value;
    setDraft(next);
    onCommit(next);
  };

  return (
    <label className={styles.field}>
      <span className={styles.fieldLabel}>{label}</span>
      <input
        className={styles.input}
        aria-label={label}
        value={draft}
        onChange={handleChange}
        onCompositionStart={ime.handleCompositionStart}
        onCompositionEnd={handleCompositionEnd}
        placeholder={placeholder}
      />
    </label>
  );
}

export function Embeddings() {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const [searchParams, setSearchParams] = useSearchParams();
  const status = searchParams.get('status') ?? '';
  const collectionKey = searchParams.get('collectionKey') ?? '';
  const batchId = searchParams.get('batchId') ?? '';
  const selectedId = searchParams.get('jobId') ?? '';
  const [repairPreview, setRepairPreview] =
    useState<DerivationRepairPreview | null>(null);
  const repairTriggerRef = useRef<HTMLButtonElement>(null);

  const jobsQ = useQuery({
    queryKey: ['embedding-jobs', status, collectionKey, batchId],
    queryFn: async () =>
      (await embeddingsApi.listJobs({
        page: 0,
        size: 50,
        status: status || undefined,
        collectionKey: collectionKey || undefined,
        batchId: batchId || undefined,
      })).data,
  });

  const readinessQ = useQuery({
    queryKey: ['embedding-readiness', collectionKey],
    queryFn: async () => (await embeddingsApi.readiness(collectionKey)).data,
    enabled: collectionKey.length > 0,
  });

  const derivationQ = useQuery({
    queryKey: ['derivation-readiness', collectionKey],
    queryFn: async () => (await embeddingsApi.derivationReadiness(collectionKey)).data,
    enabled: collectionKey.length > 0,
  });

  const detailQ = useQuery({
    queryKey: ['embedding-job', selectedId],
    queryFn: async () => (await embeddingsApi.getJob(selectedId)).data,
    enabled: selectedId.length > 0,
  });

  const cancelM = useMutation({
    mutationFn: (id: string) => embeddingsApi.cancelJob(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['embedding-jobs'] }),
  });
  const retryM = useMutation({
    mutationFn: (id: string) => embeddingsApi.retryJob(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['embedding-jobs'] }),
  });
  const previewRepairM = useMutation({
    mutationFn: () => embeddingsApi.previewRepair(collectionKey),
    onSuccess: response => setRepairPreview(response.data),
  });
  const applyRepairM = useMutation({
    mutationFn: (preview: DerivationRepairPreview) => embeddingsApi.applyRepair(preview),
    onSuccess: () => {
      setRepairPreview(null);
      qc.invalidateQueries({ queryKey: ['derivation-readiness', collectionKey] });
      qc.invalidateQueries({ queryKey: ['embedding-jobs'] });
    },
  });

  const setFilter = (key: string, value: string) => {
    const next = new URLSearchParams(searchParams);
    if (value) next.set(key, value);
    else next.delete(key);
    setSearchParams(next);
  };

  const hasFilters = Boolean(status || collectionKey || batchId);
  const detailRecord = detailQ.data as
    | (typeof detailQ.data & {
        model?: string;
        batchId?: string;
        createdAt?: string;
        updatedAt?: string;
        progress?: {
          stage?: string;
          percent?: number;
          processedChunks?: number;
          totalChunks?: number;
        };
      })
    | undefined;

  return (
    <div className={styles.page}>
      <PageHeader title={t('embeddings.title')} description={t('embeddings.subtitle')} />

      <section className={styles.section} aria-label={t('embeddings.filters')}>
        <Card>
          <div className={styles.filterCard}>
            <div className={styles.filterGrid}>
              <ImeSafeFilterInput
                label={t('embeddings.status')}
                value={status}
                placeholder="QUEUED"
                onCommit={value => setFilter('status', value)}
              />
              <ImeSafeFilterInput
                label={t('embeddings.collectionKey')}
                value={collectionKey}
                onCommit={value => setFilter('collectionKey', value)}
              />
              <ImeSafeFilterInput
                label={t('embeddings.batchId')}
                value={batchId}
                onCommit={value => setFilter('batchId', value)}
              />
              {hasFilters && (
                <Button
                  variant="secondary"
                  type="button"
                  onClick={() => setSearchParams(new URLSearchParams())}
                >
                  {t('embeddings.clearFilters')}
                </Button>
              )}
            </div>
          </div>
        </Card>
      </section>

      {readinessQ.isError && (
        <QueryErrorBanner>{t('embeddings.readinessLoadFailed')}</QueryErrorBanner>
      )}
      {readinessQ.data && (
        <section className={styles.section} aria-label={t('embeddings.readiness')}>
          <div className={styles.sectionHeader}>
            <h2>{t('embeddings.readiness')}</h2>
          </div>
          <div className={styles.cards}>
            {[
              ['enabled', readinessQ.data.enabledDocuments],
              ['fresh', readinessQ.data.freshDocuments],
              ['queued', readinessQ.data.queuedDocuments],
              ['running', readinessQ.data.runningDocuments],
              ['failed', readinessQ.data.failedDocuments],
              ['stale', readinessQ.data.staleOrMissingDocuments],
            ].map(([label, value]) => (
              <Card key={String(label)}>
                <div className={styles.cardLabel}>{t(`embeddings.${label}`)}</div>
                <div className={styles.cardValue}>{String(value)}</div>
              </Card>
            ))}
          </div>
        </section>
      )}

      {derivationQ.isError && (
        <QueryErrorBanner>{t('embeddings.derivationLoadFailed')}</QueryErrorBanner>
      )}
      {derivationQ.data && (
        <section className={styles.section} aria-label={t('embeddings.derivationIntegrity')}>
          <div className={styles.sectionHeader}>
            <h2>{t('embeddings.derivationIntegrity')}</h2>
            <Button
              variant="primary"
              ref={repairTriggerRef}
              type="button"
              disabled={previewRepairM.isPending}
              onClick={() => previewRepairM.mutate()}
            >
              {t('embeddings.previewRepair')}
            </Button>
          </div>
          <div className={styles.cards}>
            {[
              ['readyDocuments', derivationQ.data.readyDocuments],
              ['keywordOnlyDocuments', derivationQ.data.keywordOnlyDocuments],
              ['indexingDocuments', derivationQ.data.indexingDocuments],
              ['localUnavailableDocuments', derivationQ.data.localUnavailableDocuments],
              ['corruptDocuments', derivationQ.data.corruptDocuments],
              ['vectorRepairNeededDocuments', derivationQ.data.vectorRepairNeededDocuments],
            ].map(([label, value]) => (
              <Card key={String(label)}>
                <div className={styles.cardLabel}>{t(`embeddings.${label}`)}</div>
                <div className={styles.cardValue}>{String(value)}</div>
              </Card>
            ))}
          </div>
          {previewRepairM.isError && (
            <QueryErrorBanner>
              {failureMessage(t, 'embeddings.repairFailed', previewRepairM.error)}
            </QueryErrorBanner>
          )}
        </section>
      )}

      <Dialog
        open={Boolean(repairPreview)}
        title={t('embeddings.repairPreview')}
        onClose={() => setRepairPreview(null)}
        closeDisabled={applyRepairM.isPending}
        returnFocusRef={repairTriggerRef}
        size="large"
        actions={repairPreview ? (
          <>
            <Button
              variant="secondary"
              type="button"
              onClick={() => setRepairPreview(null)}
              disabled={applyRepairM.isPending}
            >
              {t('common.cancel')}
            </Button>
            <Button
              variant="primary"
              type="button"
              disabled={applyRepairM.isPending}
              onClick={() => applyRepairM.mutate(repairPreview)}
            >
              {t('embeddings.applyRepair')}
            </Button>
          </>
        ) : undefined}
      >
        {repairPreview && (
          <section className={styles.section}>
            {applyRepairM.isError && (
              <QueryErrorBanner>
                {failureMessage(t, 'embeddings.applyRepairFailed', applyRepairM.error)}
              </QueryErrorBanner>
            )}
            <p className={styles.muted}>
              {t('embeddings.repairDocuments', { count: repairPreview.items.length })}
            </p>
            <div className={`${styles.tableWrap} ${dataTableClassNames.frame}`}>
              <table className={`${styles.table} ${dataTableClassNames.table}`}>
                <caption className="sr-only">{t('embeddings.repairPreview')}</caption>
                <thead>
                  <tr>
                    <th>{t('embeddings.documentId')}</th>
                    <th>{t('embeddings.actions')}</th>
                    <th>{t('embeddings.reason')}</th>
                  </tr>
                </thead>
                <tbody>
                  {repairPreview.items.map(item => (
                    <tr key={item.documentId}>
                      <td className={styles.mono}>{item.documentId}</td>
                      <td>{item.action}</td>
                      <td>{item.reasonCode}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </section>
        )}
      </Dialog>

      <section className={styles.section} aria-label={t('embeddings.jobs')}>
        {(cancelM.isError || retryM.isError) && (
          <QueryErrorBanner>
            {cancelM.isError
              ? failureMessage(t, 'embeddings.cancelFailed', cancelM.error)
              : failureMessage(t, 'embeddings.retryFailed', retryM.error)}
          </QueryErrorBanner>
        )}
        {jobsQ.isPending ? (
          <div className={styles.muted}>{t('common.loading')}</div>
        ) : jobsQ.isError ? (
          <QueryErrorBanner>{t('embeddings.loadFailed')}</QueryErrorBanner>
        ) : !jobsQ.data?.items?.length ? (
          <EmptyState>{t('embeddings.empty')}</EmptyState>
        ) : (
          <div className={`${styles.tableWrap} ${dataTableClassNames.frame}`}>
            <table className={`${styles.table} ${dataTableClassNames.table}`}>
              <caption className="sr-only">{t('embeddings.jobs')}</caption>
              <thead>
                <tr>
                  <th>{t('embeddings.jobId')}</th>
                  <th>{t('embeddings.status')}</th>
                  <th>{t('embeddings.origin')}</th>
                  <th>{t('embeddings.documentId')}</th>
                  <th>{t('embeddings.attempt')}</th>
                  <th>{t('embeddings.progress')}</th>
                  <th>{t('embeddings.error')}</th>
                  <th>{t('embeddings.actions')}</th>
                </tr>
              </thead>
              <tbody>
                {jobsQ.data.items.map(job => (
                  <tr key={job.id} data-selected={selectedId === job.id ? 'true' : undefined}>
                    <td>
                      <button
                        type="button"
                        className={styles.jobIdBtn}
                        title={job.id}
                        onClick={() => setFilter('jobId', job.id)}
                      >
                        {truncate(job.id, SHORT_ID_LENGTH)}
                      </button>
                    </td>
                    <td>
                      <StatusBadge tone={jobStatusTone(job.status)}>{job.status}</StatusBadge>
                    </td>
                    <td>{job.origin ?? '—'}</td>
                    <td className={styles.mono}>{job.documentId ?? '—'}</td>
                    <td className={styles.mono}>
                      {job.attemptCount}/{job.maxAttempts}
                    </td>
                    <td>{job.progress?.stage ?? '—'}</td>
                    <td className={styles.ellipsis} title={job.lastError ?? undefined}>
                      {job.lastError ?? '—'}
                    </td>
                    <td>
                      <div className={styles.actionGroup}>
                        <Button
                          variant="secondary"
                          size="sm"
                          type="button"
                          className={styles.dangerBtn}
                          onClick={() => cancelM.mutate(job.id)}
                          disabled={cancelM.isPending}
                        >
                          {t('embeddings.cancel')}
                        </Button>
                        <Button
                          variant="secondary"
                          size="sm"
                          type="button"
                          onClick={() => retryM.mutate(job.id)}
                          disabled={retryM.isPending}
                        >
                          {t('embeddings.retry')}
                        </Button>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {detailQ.isError && (
        <QueryErrorBanner>{t('embeddings.detailLoadFailed')}</QueryErrorBanner>
      )}
      {detailRecord && (
        <section className={styles.section} aria-label={t('embeddings.detail')}>
          <Card>
            <div className={styles.section}>
              <div className={styles.sectionHeader}>
                <div className={styles.actionGroup}>
                  <h2>{t('embeddings.detail')}</h2>
                  <span className={styles.cardMeta}>{truncate(detailRecord.id, SHORT_ID_LENGTH)}</span>
                </div>
                <div className={styles.actionGroup}>
                  <Link className={styles.backLink} to="/documents">
                    {t('embeddings.backToDocuments')}
                  </Link>
                  <Button
                    variant="secondary"
                    type="button"
                    onClick={() => setFilter('jobId', '')}
                  >
                    {t('embeddings.closeDetail')}
                  </Button>
                </div>
              </div>

              {detailRecord.lastError && (
                <QueryErrorBanner>{detailRecord.lastError}</QueryErrorBanner>
              )}

              {typeof detailRecord.progress?.percent === 'number' && (
                <div className={styles.section}>
                  <div className={styles.sectionHeader}>
                    <span className={styles.fieldLabel}>{t('embeddings.chunksProgress')}</span>
                    <span className={styles.mono}>
                      {detailRecord.progress.processedChunks ?? 0} /{' '}
                      {detailRecord.progress.totalChunks ?? 0} ({detailRecord.progress.percent}%)
                    </span>
                  </div>
                  <div className={styles.progressTrack}>
                    <div
                      className={styles.progressFill}
                      style={{ width: `${Math.min(100, Math.max(0, detailRecord.progress.percent))}%` }}
                    />
                  </div>
                </div>
              )}

              <dl className={styles.detailGrid}>
                <div className={styles.detailItem}>
                  <dt>{t('embeddings.jobId')}</dt>
                  <dd className={styles.mono}>{detailRecord.id}</dd>
                </div>
                <div className={styles.detailItem}>
                  <dt>{t('embeddings.documentId')}</dt>
                  <dd className={styles.mono}>{detailRecord.documentId ?? '—'}</dd>
                </div>
                <div className={styles.detailItem}>
                  <dt>{t('embeddings.origin')}</dt>
                  <dd>{detailRecord.origin ?? '—'}</dd>
                </div>
                <div className={styles.detailItem}>
                  <dt>{t('embeddings.attempt')}</dt>
                  <dd className={styles.mono}>
                    {detailRecord.attemptCount}/{detailRecord.maxAttempts}
                  </dd>
                </div>
                <div className={styles.detailItem}>
                  <dt>{t('embeddings.progress')}</dt>
                  <dd>{detailRecord.progress?.stage ?? '—'}</dd>
                </div>
                {detailRecord.model && (
                  <div className={styles.detailItem}>
                    <dt>{t('embeddings.model')}</dt>
                    <dd className={styles.mono}>{detailRecord.model}</dd>
                  </div>
                )}
                {detailRecord.batchId && (
                  <div className={styles.detailItem}>
                    <dt>{t('embeddings.batchId')}</dt>
                    <dd className={styles.mono}>{detailRecord.batchId}</dd>
                  </div>
                )}
              </dl>

              <details className={styles.rawDetails}>
                <summary>{t('embeddings.rawJson')}</summary>
                <pre className={styles.pre}>{JSON.stringify(detailRecord, null, 2)}</pre>
              </details>
            </div>
          </Card>
        </section>
      )}
    </div>
  );
}
