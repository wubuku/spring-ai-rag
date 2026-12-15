import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { ArrowRight, Bot, KeyRound, Search, Upload } from 'lucide-react';
import { documentsApi } from '../api/documents';
import { collectionsApi } from '../api/collections';
import { healthApi } from '../api/health';
import { quotaApi } from '../api/quota';
import { PageHeader } from '../components/ui';
import { Skeleton } from '../components/Skeleton';
import { Card } from '../components/Card';
import { QueryErrorBanner } from '../components/ui';
import { dataTableClassNames } from '../components/ui/DataTable';
import styles from './Dashboard.module.css';
import { formatAbsolute } from '../utils/time';
import { POLL_INTERVAL_MS } from '../utils/timing';

export function Dashboard() {
  const { t, i18n } = useTranslation();

  const { data: health, isPending: healthPending, isError: healthError, refetch: refetchHealth } = useQuery({
    queryKey: ['health'],
    queryFn: () => healthApi.get(),
    refetchInterval: POLL_INTERVAL_MS,
  });

  const { data: docs, isPending: docsPending, isError: docsError, refetch: refetchDocs } = useQuery({
    queryKey: ['documents', 'stats'],
    queryFn: () => documentsApi.list({ page: 0, size: 1 }),
  });

  const { data: quota, isError: quotaError, refetch: refetchQuota } = useQuery({
    queryKey: ['tenant-quota'],
    queryFn: () => quotaApi.current(),
    refetchInterval: POLL_INTERVAL_MS,
  });

  const {
    data: collections,
    isPending: collectionsPending,
    isError: collectionsError,
    refetch: refetchCollections,
  } = useQuery({
    queryKey: ['collections', 'stats'],
    queryFn: () => collectionsApi.list({ page: 0, size: 6 }),
  });

  const isHealthy = health?.data?.status === 'UP';

  return (
    <div>
      <PageHeader title={t('dashboard.title')} description={t('dashboard.subtitle')} />

      {/* 连不上健康端点和"服务不健康"是两件事。过去两者都渲染
          "系统异常"：偏袒方向没错（绝不误报健康），但把"我不知道"说成
          "它坏了"会让人去查一个根本没坏的数据库。 */}
      {healthError && (
        <QueryErrorBanner onRetry={() => void refetchHealth()} retryLabel={t('common.retry')}>
          {t('dashboard.healthLoadFailed')}
        </QueryErrorBanner>
      )}

      {quota?.data?.enabled === true && (
        <div className={styles.grid} data-testid="tenant-quota-cards">
          <Metric
            label={t('dashboard.quotaDaily')}
            failed={quotaError}
            onRetry={() => void refetchQuota()}
            value={`${quota.data.day?.settledTokens ?? 0} / ${quota.data.dailyTokenLimit ?? '—'}`}
          />
          <Metric
            label={t('dashboard.quotaMonthly')}
            failed={quotaError}
            onRetry={() => void refetchQuota()}
            value={`${quota.data.month?.settledTokens ?? 0} / ${quota.data.monthlyTokenLimit ?? '—'}`}
          />
        </div>
      )}

      <div className={styles.statusBanner} data-healthy={isHealthy}>
        {healthPending ? (
          <Skeleton width="200px" height="1.5rem" />
        ) : healthError ? (
          <span>{t('dashboard.systemUnreachable')}</span>
        ) : (
          <>
            <span>
              {isHealthy ? t('dashboard.systemHealthy') : t('dashboard.systemUnhealthy')}
            </span>
            {health?.data && (
              <span className={styles.components}>
                {t('dashboard.db')}: {health.data.components?.database} | {t('dashboard.vector')}:{' '}
                {health.data.components?.pgvector}
              </span>
            )}
          </>
        )}
      </div>

      <div className={styles.grid}>
        <Metric
          label={t('dashboard.documents')}
          failed={docsError}
          pending={docsPending}
          onRetry={() => void refetchDocs()}
          value={docs?.data?.total}
        />
        <Metric
          label={t('dashboard.collections')}
          failed={collectionsError}
          pending={collectionsPending}
          onRetry={() => void refetchCollections()}
          value={collections?.data?.total}
        />
        <Metric
          label={t('dashboard.cache')}
          failed={healthError}
          pending={healthPending}
          onRetry={() => void refetchHealth()}
          value={health?.data?.components?.cache}
        />
        <Metric
          label={t('dashboard.lastCheck')}
          compact
          failed={healthError}
          pending={healthPending}
          onRetry={() => void refetchHealth()}
          value={health?.data?.timestamp ? formatAbsolute(health.data.timestamp, i18n.language) : undefined}
        />
      </div>

      <div className={styles.dashboardGrid}>
        <Card className={styles.healthPanel}>
          <div className={styles.panelHeader}>
            <div>
              <h2>{t('dashboard.collectionHealth')}</h2>
              <p>{t('dashboard.collectionHealthHint')}</p>
            </div>
            <Link to="/collections">{t('dashboard.viewAllCollections')} <ArrowRight size={14} aria-hidden="true" /></Link>
          </div>
          {collections?.data?.collections?.length ? (
            <div className={styles.tableScroll}>
              <table className={dataTableClassNames.table}>
                <caption className="sr-only">{t('dashboard.collectionHealth')}</caption>
                <thead>
                  <tr>
                    <th>{t('collections.name')}</th>
                    <th>{t('dashboard.documents')}</th>
                    <th>{t('dashboard.embeddingProfile')}</th>
                    <th>{t('collections.updatedAt')}</th>
                    <th>{t('common.actions')}</th>
                  </tr>
                </thead>
                <tbody>
                  {collections.data.collections.map(collection => (
                    <tr key={collection.collectionKey}>
                      <td>
                        <strong className={styles.collectionName}>{collection.name || collection.collectionKey}</strong>
                        <code className={styles.collectionKey}>{collection.collectionKey}</code>
                      </td>
                      <td>{collection.documentCount}</td>
                      <td>
                        <span>{collection.embeddingModel || '—'}</span>
                        <small className={styles.dimension}>{collection.dimensions}D</small>
                      </td>
                      <td className={styles.updatedAt}>{formatAbsolute(collection.updatedAt, i18n.language)}</td>
                      <td>
                        <Link className={styles.tableAction} to={`/documents?collectionKey=${encodeURIComponent(collection.collectionKey)}`}>
                          {t('collections.viewDocuments')}
                        </Link>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          ) : (
            <p className={styles.emptyHint}>{t('dashboard.noCollectionSummary')}</p>
          )}
        </Card>

        <aside className={styles.sideColumn}>
          <Card>
            <div className={styles.panelTitle}>
              <h2>{t('dashboard.quickWorkflows')}</h2>
            </div>
            <nav className={styles.quickLinks} aria-label={t('dashboard.quickWorkflows')}>
              <Link to="/documents"><Upload size={17} aria-hidden="true" /><span>{t('dashboard.uploadDocument')}</span><ArrowRight size={15} aria-hidden="true" /></Link>
              <Link to="/digital-twins"><Bot size={17} aria-hidden="true" /><span>{t('dashboard.createDigitalTwin')}</span><ArrowRight size={15} aria-hidden="true" /></Link>
              <Link to="/search"><Search size={17} aria-hidden="true" /><span>{t('dashboard.testSearch')}</span><ArrowRight size={15} aria-hidden="true" /></Link>
              <Link to="/api-keys"><KeyRound size={17} aria-hidden="true" /><span>{t('dashboard.createApiKey')}</span><ArrowRight size={15} aria-hidden="true" /></Link>
            </nav>
          </Card>

          <Card>
            <div className={styles.panelTitle}>
              <h2>{t('dashboard.runtimeInfo')}</h2>
            </div>
            <dl className={styles.runtimeList}>
              <div><dt>{t('dashboard.db')}</dt><dd>{health?.data?.components?.database ?? '—'}</dd></div>
              <div><dt>{t('dashboard.vector')}</dt><dd>{health?.data?.components?.pgvector ?? '—'}</dd></div>
              <div><dt>{t('dashboard.cache')}</dt><dd>{health?.data?.components?.cache ?? '—'}</dd></div>
              <div><dt>{t('dashboard.embeddingProfile')}</dt><dd>{collections?.data?.collections?.[0]?.embeddingModel ?? '—'}</dd></div>
            </dl>
          </Card>
        </aside>
      </div>
    </div>
  );
}

/**
 * A single dashboard tile.
 *
 * The old inline `?? '—'` was ambiguous in the worst way: a dash standing for
 * "the server said nothing" looks identical to a dash standing for "we never
 * got an answer", and those two call for opposite responses — one is fine, the
 * other means the page is lying to you. Marking the failed state in the DOM
 * keeps the number honest without turning the whole dashboard into an error
 * page, which is what the `?? '—'` was reaching for.
 */
function Metric({
  label,
  value,
  failed,
  pending,
  compact,
  onRetry,
}: {
  label: string;
  value: string | number | undefined;
  failed: boolean;
  pending?: boolean;
  compact?: boolean;
  onRetry?: () => void;
}) {
  const { t } = useTranslation();
  return (
    <Card>
      {pending ? (
        <Skeleton width="60px" height="2rem" />
      ) : (
        <>
          <div
            className={`${styles.metric} ${compact ? styles.metricCompact : ''}`}
            data-unavailable={failed || undefined}
            title={failed ? t('dashboard.metricUnavailable') : undefined}
          >
            {value ?? '—'}
          </div>
          {failed && onRetry && (
            <button type="button" className={styles.metricRetry} onClick={onRetry}>
              {t('common.retry')}
            </button>
          )}
        </>
      )}
      <div className={styles.label}>{label}</div>
    </Card>
  );
}
