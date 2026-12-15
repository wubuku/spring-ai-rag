import { useEffect, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import {
  collectionsApi,
  type Collection,
  type CollectionPurgePreview,
  type CollectionPurgeResult,
} from '../api/collections';
import { useApiKeyAuth } from '../auth/ApiKeyAuthContext';
import { downloadCollectionExport, isExportAborted, type ExportProgress } from '../api/collectionExport';
import { formatCount } from '../utils/number';
import { useToast } from '../components/Toast';
import { Skeleton } from '../components/Skeleton';
import { ConfirmDialog } from '../components/Dialog/ConfirmDialog';
import { CreateCollectionModal } from '../components/CreateCollectionModal';
import { Dialog } from '../components/Dialog';
import { Card } from '../components/Card';
import styles from './Collections.module.css';
import { EmptyState, PageHeader, Pager, QueryErrorBanner } from '../components/ui';
import { dataTableClassNames } from '../components/ui/DataTable';
import { Button } from '../components/Button';
import { failureMessage, usableReason } from '../utils/failureReason';
import { formatAbsolute } from '../utils/time';
import { STALE_TIME_MS } from '../utils/timing';

/**
 * The text to store alongside a failed purge step.
 *
 * Batch 872. It used to be `error.message`, or `String(error)` for anything
 * else, so a transport-level string or "[object Object]" could reach the panel
 * verbatim. The panel itself is the signal that the step failed — the state
 * being non-empty is what renders it — so the value must never collapse to `''`
 * even when there is no usable reason, hence the explicit fallback.
 */
function errorMessage(error: unknown, fallback: string): string {
  return usableReason(error) || fallback;
}

export function Collections() {
  const PAGE_SIZE = 20;
  const { t, i18n } = useTranslation();
  const [searchParams, setSearchParams] = useSearchParams();
  const rawPage = Number(searchParams.get('page') ?? 0);
  const page = Number.isInteger(rawPage) && rawPage >= 0 ? rawPage : 0;
  const handlePageChange = (nextPage: number) => {
    const params = new URLSearchParams(searchParams);
    if (nextPage > 0) params.set('page', String(nextPage));
    else params.delete('page');
    setSearchParams(params);
  };
  const [showCreateModal, setShowCreateModal] = useState(false);
  const [purgeTarget, setPurgeTarget] = useState<Collection | null>(null);
  // Purge on the same card already opens CollectionPurgeDialog; delete did
  // not, so a mis-click next to a guarded button removed the collection.
  const [deleteTarget, setDeleteTarget] = useState<string | null>(null);
  const createTriggerRef = useRef<HTMLButtonElement>(null);
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { showToast } = useToast();
  const { identity } = useApiKeyAuth();

  // 一次只允许一个导出：并发写两个文件会把进度和取消目标都搅乱。
  const [exportState, setExportState] = useState<
    (ExportProgress & { collectionKey: string }) | null
  >(null);
  const exportAbortRef = useRef<AbortController | null>(null);

  // 页面卸载时中断仍在进行的下载，否则 chunk 会继续读、闭包继续持有 setState。
  useEffect(() => () => exportAbortRef.current?.abort(), []);

  const handleExport = async (collection: Collection) => {
    if (exportAbortRef.current) return;
    const controller = new AbortController();
    exportAbortRef.current = controller;
    setExportState({
      collectionKey: collection.collectionKey,
      bytesReceived: 0,
      totalBytes: null,
    });
    try {
      const result = await downloadCollectionExport({
        collectionKey: collection.collectionKey,
        fileName: `${collection.collectionKey}.json`,
        signal: controller.signal,
        onProgress: progress => setExportState({
          ...progress,
          collectionKey: collection.collectionKey,
        }),
      });
      showToast(t('collections.exportSuccess', {
        bytes: formatCount(result.bytesReceived, i18n.language),
      }), 'success');
    } catch (error) {
      // 取消是用户动作，不是失败；只有真正的传输/服务端错误才需要解释。
      if (!isExportAborted(error)) {
        showToast(failureMessage(t, 'collections.exportError', error), 'error');
      }
    } finally {
      if (exportAbortRef.current === controller) exportAbortRef.current = null;
      setExportState(null);
    }
  };

  const { data, isPending, isError, refetch } = useQuery({
    queryKey: ['collections', page],
    queryFn: () => collectionsApi.list({ page, size: PAGE_SIZE }),
  });

  // Fail-closed: capabilityData 失败时 purgeVisible 保持 false，破坏性操作被
  // 隐藏而不是被误展示。但"按钮不见了"本身也需要一句解释，否则用户会以为
  // 权限被降级或功能被移除。
  const {
    data: capabilityData,
    isError: capabilityError,
    refetch: refetchCapability,
  } = useQuery({
    queryKey: ['integration-capabilities'],
    queryFn: collectionsApi.integrationCapabilities,
    enabled: identity?.principalType === 'ENVIRONMENT_ROOT',
    staleTime: STALE_TIME_MS,
  });

  // Every step is optional: the leading `?.` alone guards `capabilityData`, and
  // a 200 carrying an unexpected envelope then threw on `.data.features`,
  // taking the whole page down over a capability flag. Reading a capability is
  // never worth a crash.
  const purgeVisible =
    identity?.principalType === 'ENVIRONMENT_ROOT'
    && capabilityData?.data?.features?.optional?.collectionPurge === true;
  const deleteMutation = useMutation({
    mutationKey: ['delete-collection'],
    mutationFn: (collectionKey: string) => collectionsApi.deleteByKey(collectionKey),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['collections'] });
      showToast(t('collections.deleteSuccess'), 'success');
    },
    onError: (error) => {
      showToast(failureMessage(t, 'collections.deleteError', error), 'error');
    },
  });

  return (
    <div>
      <PageHeader
        title={t('collections.title')}
        actions={
          <Button
            ref={createTriggerRef}
            onClick={() => setShowCreateModal(true)}
            variant="primary"
          >
            + {t('collections.create')}
          </Button>
        } description={t('collections.subtitle')} />
      {capabilityError && (
        <QueryErrorBanner
          onRetry={() => void refetchCapability()}
          retryLabel={t('common.retry')}
        >
          {t('collections.capabilityLoadFailed')}
        </QueryErrorBanner>
      )}
      {isPending ? (
        <div className={styles.grid}>
          {[1, 2, 3].map(i => (
            <Card key={i}>
              <Skeleton width="60%" height="1.25rem" />
              <Skeleton width="40%" height="0.875rem" />
              <Skeleton width="30%" height="0.75rem" />
              <Skeleton width="80px" height="2rem" />
            </Card>
          ))}
        </div>
      ) : isError ? (
        // 过去的空态判定是 `data?.data?.collections?.length === 0`，失败时
        // data 是 undefined，比较不成立，于是连"暂无集合"都不显示——
        // 整页只剩一个"新建集合"按钮，看不出是没数据还是没连上。
        <QueryErrorBanner onRetry={() => void refetch()} retryLabel={t('common.retry')}>
          {t('collections.loadFailed')}
        </QueryErrorBanner>
      ) : (
        <>
          <div className={`${styles.tableWrapper} ${dataTableClassNames.frame}`}>
            <table className={`${styles.table} ${dataTableClassNames.table}`}>
              <caption className="sr-only">{t('collections.title')}</caption>
              <thead>
                <tr>
                  <th>{t('collections.nameColumn')}</th>
                  <th>{t('collections.documentsColumn')}</th>
                  <th>{t('collections.embeddingColumn')}</th>
                  <th>{t('collections.updatedAt')}</th>
                  <th>{t('common.actions')}</th>
                </tr>
              </thead>
              <tbody>
                {data?.data?.collections?.map(col => (
                  <tr key={col.collectionKey} data-testid="collection-row">
                    <td data-label={t('collections.nameColumn')}>
                      <div className={styles.name}>{col.name}</div>
                      <code className={styles.meta} title={col.collectionKey}>{col.collectionKey}</code>
                      {col.description && <div className={styles.description}>{col.description}</div>}
                    </td>
                    <td data-label={t('collections.documentsColumn')}>
                      {col.documentCount} {t('collections.documentCount')}
                    </td>
                    <td data-label={t('collections.embeddingColumn')}>
                      <div>{col.embeddingModel || '—'}</div>
                      <span className={styles.meta}>{col.dimensions}D</span>
                    </td>
                    <td data-label={t('collections.updatedAt')} className={styles.updatedAt}>
                      {formatAbsolute(col.updatedAt, i18n.language)}
                    </td>
                    <td data-label={t('common.actions')}>
                <div className={styles.actions}>
                  <Button variant="secondary" size="sm"
                    onClick={() => navigate(`/documents?collectionKey=${encodeURIComponent(col.collectionKey)}`)}
                  >
                    {t('collections.viewDocuments')}
                  </Button>
                  <Button variant="secondary" size="sm"
                    onClick={() => navigate(`/embeddings?collectionKey=${encodeURIComponent(col.collectionKey)}`)}
                  >
                    {t('embeddings.openOperations')}
                  </Button>
                  <Button variant="secondary" size="sm"
                    type="button"
                    onClick={() => void handleExport(col)}
                    disabled={exportState !== null}
                  >
                    {exportState?.collectionKey === col.collectionKey
                      ? t('collections.exporting')
                      : t('collections.export')}
                  </Button>
                  <Button variant="link" size="sm"
                    onClick={() => setDeleteTarget(col.collectionKey)}
                    disabled={deleteMutation.isPending}
                  >
                    {t('collections.delete')}
                  </Button>
                  {purgeVisible && (
                    <Button
                      variant="link"
                      size="sm"
                      type="button"
                      onClick={() => setPurgeTarget(col)}
                      className={styles.purgeBtn}
                    >
                      {t('collections.purge.action')}
                    </Button>
                  )}
                </div>
                {exportState?.collectionKey === col.collectionKey && (
                  <div className={styles.exportStatus} role="status" aria-live="polite">
                    <span>
                      {exportState.totalBytes !== null
                        ? t('collections.exportProgressTotal', {
                            bytes: formatCount(exportState.bytesReceived, i18n.language),
                            total: formatCount(exportState.totalBytes, i18n.language),
                          })
                        : t('collections.exportProgress', {
                            bytes: formatCount(exportState.bytesReceived, i18n.language),
                          })}
                    </span>
                    <Button
                      variant="link"
                      size="sm"
                      type="button"
                      onClick={() => exportAbortRef.current?.abort()}
                    >
                      {t('collections.exportCancel')}
                    </Button>
                  </div>
                )}
                    </td>
                  </tr>
                ))}
                {data?.data?.collections?.length === 0 && (
                  <tr><td colSpan={5}><EmptyState>{t('collections.noCollections')}</EmptyState></td></tr>
                )}
              </tbody>
            </table>
          </div>
          {(data?.data?.total ?? 0) > 0 && (
            <Pager
              page={page}
              hasNext={(page + 1) * PAGE_SIZE < (data?.data?.total ?? 0)}
              onChange={handlePageChange}
              summary={t('common.pageOf', {
                page: page + 1,
                total: Math.max(1, Math.ceil((data?.data?.total ?? 0) / PAGE_SIZE)),
              })}
              previousLabel={t('common.previous')}
              nextLabel={t('common.next')}
              label={t('collections.title')}
            />
          )}
        </>
      )}
      <CreateCollectionModal
        isOpen={showCreateModal}
        onClose={() => setShowCreateModal(false)}
        returnFocusRef={createTriggerRef}
      />
      {purgeTarget && (
        <CollectionPurgeDialog
          collection={purgeTarget}
          onClose={() => setPurgeTarget(null)}
        />
      )}
      <ConfirmDialog
        open={deleteTarget !== null}
        title={t('collections.delete')}
        description={t('collections.deleteConfirm')}
        confirmLabel={t('common.delete')}
        cancelLabel={t('common.cancel')}
        danger
        pending={deleteMutation.isPending}
        onConfirm={() => {
          if (deleteTarget !== null) deleteMutation.mutate(deleteTarget);
          setDeleteTarget(null);
        }}
        onClose={() => setDeleteTarget(null)}
      />
    </div>
  );
}

function CollectionPurgeDialog({
  collection,
  onClose,
}: {
  collection: Collection;
  onClose: () => void;
}) {
  const { t, i18n } = useTranslation();
  const queryClient = useQueryClient();
  const { showToast } = useToast();
  const [preview, setPreview] = useState<CollectionPurgePreview | null>(null);
  const [result, setResult] = useState<CollectionPurgeResult | null>(null);
  const [confirmation, setConfirmation] = useState('');
  const [previewError, setPreviewError] = useState<string | null>(null);
  const [applyError, setApplyError] = useState<string | null>(null);

  const previewMutation = useMutation({
    mutationKey: ['preview-collection-purge', collection.collectionKey],
    mutationFn: () => collectionsApi.previewPurge(collection.collectionKey),
    onSuccess: (response) => {
      setPreview(response.data);
      setPreviewError(null);
      setApplyError(null);
      setConfirmation('');
    },
    onError: (error) => {
      setPreviewError(errorMessage(error, t('common.unknownError')));
    },
  });

  const applyMutation = useMutation({
    mutationKey: ['apply-collection-purge', collection.collectionKey],
    mutationFn: () => {
      if (!preview) {
        throw new Error(t('collections.purge.previewRequired'));
      }
      return collectionsApi.applyPurge({
        collectionKey: preview.collectionKey,
        previewId: preview.previewId,
        confirmationToken: preview.confirmationToken,
        fingerprint: preview.fingerprint,
        expectedCollectionVersion: preview.collectionVersion,
        expectedChatCommitFenceVersion: preview.chatCommitFenceVersion,
      });
    },
    onSuccess: (response) => {
      setResult(response.data);
      setApplyError(null);
      queryClient.invalidateQueries({ queryKey: ['collections'] });
      showToast(t('collections.purge.success'), 'success');
    },
    onError: (error) => {
      // The block below keeps the bare reason under a bold label, which is the
      // right shape for a reason standing on its own. The toast is the other
      // question — "did applying it work?" — and gets the shared phrasing.
      setApplyError(errorMessage(error, t('common.unknownError')));
      showToast(failureMessage(t, 'collections.purge.applyError', error), 'error');
    },
  });

  useEffect(() => {
    previewMutation.mutate();
    // A new dialog instance is mounted for each selected Collection.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [collection.collectionKey]);

  const canApply =
    preview !== null
    && confirmation === collection.collectionKey
    && !applyMutation.isPending;

  const metrics = preview ? [
    [t('collections.purge.metrics.documents'), preview.documentCount],
    [t('collections.purge.metrics.localDocuments'), preview.localDocumentCount],
    [t('collections.purge.metrics.externalDocuments'), preview.externalDocumentCount],
    [t('collections.purge.metrics.embeddings'), preview.embeddingCount],
    [t('collections.purge.metrics.embeddingJobs'), preview.embeddingJobCount],
    [t('collections.purge.metrics.versions'), preview.versionCount],
    [t('collections.purge.metrics.keywordChunks'), preview.keywordChunkCount],
    [t('collections.purge.metrics.derivedRows'), preview.derivedRowCount],
    [t('collections.purge.metrics.feedback'), preview.feedbackCount],
    [t('collections.purge.metrics.affectedSessions'), preview.affectedChatSessionCount],
    [t('collections.purge.metrics.chatRows'),
      preview.chatHistoryCount
      + preview.chatMemoryCount
      + preview.chatSummaryCount
      + preview.chatTurnOperationCount],
    [t('collections.purge.metrics.auditRows'),
      preview.documentAuditCount + preview.collectionAuditCount],
  ] as const : [];

  const closeDialog = () => {
    if (!applyMutation.isPending) {
      onClose();
    }
  };

  return (
    <Dialog
      open
      title={t('collections.purge.title')}
      description={t('collections.purge.description', {
        collectionKey: collection.collectionKey,
      })}
      onClose={closeDialog}
      closeDisabled={applyMutation.isPending}
      size="large"
      actions={(
        <>
          <button
            type="button"
            className={styles.secondaryBtn}
            onClick={closeDialog}
            disabled={applyMutation.isPending}
          >
            {result ? t('common.close') : t('common.cancel')}
          </button>
          {preview && !result && (
            <button
              type="button"
              className={styles.purgeConfirmBtn}
              onClick={() => applyMutation.mutate()}
              disabled={!canApply}
            >
              {applyMutation.isPending
                ? t('collections.purge.applying')
                : t('collections.purge.confirmAction')}
            </button>
          )}
        </>
      )}
    >
        <div className={styles.purgeBody}>
          {previewMutation.isPending && (
            <p role="status">{t('collections.purge.previewLoading')}</p>
          )}

          {previewError && (
            <div className={styles.errorPanel} role="alert">
              <strong>{t('collections.purge.previewError')}</strong>
              <span>{previewError}</span>
              <button
                type="button"
                className={styles.secondaryBtn}
                onClick={() => previewMutation.mutate()}
                disabled={previewMutation.isPending}
              >
                {t('collections.purge.retryPreview')}
              </button>
            </div>
          )}

          {result && (
            <div className={styles.successPanel} role="status">
              <strong>{t('collections.purge.resultTitle')}</strong>
              <span>
                {t('collections.purge.resultSummary', {
                  collectionKey: result.collectionKey,
                  count: result.purgedDocumentCount,
                })}
              </span>
              <span>
                {t('collections.purge.resultVersion', {
                  version: result.collectionVersion,
                })}
              </span>
            </div>
          )}

          {preview && !result && (
            <>
              <div className={styles.warningPanel} role="note">
                <strong>{t('collections.purge.warningTitle')}</strong>
                <span>{t('collections.purge.warning')}</span>
              </div>

              <dl className={styles.purgeMetrics}>
                {metrics.map(([label, value]) => (
                  <div key={label} className={styles.purgeMetric}>
                    <dt>{label}</dt>
                    <dd>{value}</dd>
                  </div>
                ))}
              </dl>

              <div className={styles.expiry}>
                {t('collections.purge.expiresAt', {
                  time: formatAbsolute(preview.previewExpiresAt, i18n.language),
                })}
              </div>

              <label className={styles.confirmLabel} htmlFor="collection-purge-confirmation">
                {t('collections.purge.confirmLabel', {
                  collectionKey: collection.collectionKey,
                })}
              </label>
              <input
                id="collection-purge-confirmation"
                className={styles.confirmInput}
                value={confirmation}
                onChange={event => setConfirmation(event.target.value)}
                autoComplete="off"
                spellCheck={false}
                autoFocus
              />

              {applyError && (
                <div className={styles.errorPanel} role="alert">
                  <strong>{t('collections.purge.applyError')}</strong>
                  <span>{applyError}</span>
                </div>
              )}
            </>
          )}
        </div>
    </Dialog>
  );
}
