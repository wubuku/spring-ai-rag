import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { metricsApi } from '../api/metrics';
import { MetricsCharts } from '../components/MetricsCharts';
import type {
  LlmUsageResponse,
  LlmUsageTotals,
  UsageNumericValue,
} from '../types/api';
import styles from './Metrics.module.css';
import { EmptyState, PageHeader, QueryErrorBanner } from '../components/ui';
import { dataTableClassNames } from '../components/ui/DataTable';
import { formatCount, formatDecimal } from '../utils/number';
import { POLL_INTERVAL_MS } from '../utils/timing';

function UsageTable({
  label,
  rows,
}: {
  label: string;
  rows: Array<{ key: string; totals: LlmUsageTotals }>;
}) {
  const { t } = useTranslation();
  if (rows.length === 0) return null;

  return (
    <div className={styles.tableWrap}>
      <table className={`${styles.table} ${dataTableClassNames.table}`} aria-label={label}>
        <thead>
          <tr>
            <th>{label}</th>
            <th>{t('metrics.invocations')}</th>
            <th>{t('metrics.tokens')}</th>
            <th>{t('metrics.succeeded')}</th>
            <th>{t('metrics.failed')}</th>
            <th>{t('metrics.cancelled')}</th>
          </tr>
        </thead>
        <tbody>
          {rows.map(row => (
            <tr key={row.key}>
              <th scope="row">{row.key}</th>
              <td>{formatCount(row.totals.invocationCount)}</td>
              <td>{formatCount(row.totals.totalTokens)}</td>
              <td>{formatCount(row.totals.succeededCount)}</td>
              <td>{formatCount(row.totals.failedCount)}</td>
              <td>{formatCount(row.totals.cancelledCount)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function DurableUsage({ usage }: { usage: LlmUsageResponse }) {
  const { t } = useTranslation();
  const isEmpty = usage.totals.invocationCount === 0;

  return (
    <section className={styles.usageSection} aria-labelledby="durable-usage-title">
      <div className={styles.sectionHeader}>
        <div>
          <h2 id="durable-usage-title">{t('metrics.durableUsage')}</h2>
          <p className={styles.range}>
            {t('metrics.utcRange', { from: usage.from, to: usage.to })}
          </p>
        </div>
        <span
          className={styles.recordingStatus}
          data-enabled={usage.recordingEnabled}
        >
          {usage.recordingEnabled
            ? t('metrics.recordingActive')
            : t('metrics.recordingPaused')}
        </span>
      </div>

      {usage.localLostEventsSinceStart > 0 && (
        <div className={styles.warning} role="status">
          {t('metrics.lostEvents', {
            count: usage.localLostEventsSinceStart,
          })}
        </div>
      )}

      {isEmpty ? (
        <EmptyState>{t('metrics.noDurableUsage')}</EmptyState>
      ) : (
        <>
          <div className={styles.summaryGrid}>
            {[
              ['logicalExecutions', usage.totals.logicalExecutionCount],
              ['invocations', usage.totals.invocationCount],
              ['tokens', usage.totals.totalTokens],
              ['failed', usage.totals.failedCount],
            ].map(([key, value]) => (
              <div key={String(key)} className={styles.summaryItem}>
                <span>{t(`metrics.${key}`)}</span>
                <strong>{formatCount(value as UsageNumericValue)}</strong>
              </div>
            ))}
          </div>

          <div className={styles.availability}>
            <span>
              {t('metrics.usageMissing')}: {formatCount(usage.totals.usageUnavailableCount)}
            </span>
            <span>
              {t('metrics.pricingMissing')}: {formatCount(usage.totals.pricingUnavailableCount)}
            </span>
            <span>
              {t('metrics.costMissing')}: {formatCount(usage.totals.costUnavailableCount)}
            </span>
          </div>

          <div className={styles.costs} aria-label={t('metrics.configuredCosts')}>
            <h3>{t('metrics.configuredCosts')}</h3>
            {usage.costs.length === 0 ? (
              <p className={styles.muted}>{t('metrics.noCostData')}</p>
            ) : (
              <ul>
                {usage.costs.map(cost => (
                  <li key={cost.unit}>
                    <strong>{formatDecimal(cost.configuredCost)}</strong>
                    <span>{cost.unit}</span>
                    <small>
                      {t('metrics.costCoverage', {
                        available: cost.costAvailableCount,
                        total: cost.invocationCount,
                      })}
                    </small>
                  </li>
                ))}
              </ul>
            )}
          </div>

          <div className={styles.breakdowns}>
            <UsageTable
              label={t('metrics.models')}
              rows={usage.byModel.map(item => ({
                key: item.modelRef,
                totals: item.totals,
              }))}
            />
            <UsageTable
              label={t('metrics.purposes')}
              rows={usage.byPurpose.map(item => ({
                key: item.purpose,
                totals: item.totals,
              }))}
            />
            <UsageTable
              label={t('metrics.modes')}
              rows={usage.byMode.map(item => ({
                key: item.mode,
                totals: item.totals,
              }))}
            />
            <UsageTable
              label={t('metrics.utcDay')}
              rows={usage.byDay.map(item => ({
                key: item.day,
                totals: item.totals,
              }))}
            />
          </div>
        </>
      )}

      <p className={styles.disclaimer}>{t('metrics.costDisclaimer')}</p>
    </section>
  );
}

export function Metrics() {
  const { t } = useTranslation();

  const metricsQuery = useQuery({
    queryKey: ['metrics'],
    queryFn: () => metricsApi.get(),
    refetchInterval: POLL_INTERVAL_MS,
  });
  const usageQuery = useQuery({
    queryKey: ['llm-usage'],
    queryFn: () => metricsApi.usage(),
    refetchInterval: POLL_INTERVAL_MS,
  });

  return (
    <div>
      <PageHeader title={t('metrics.title')} description={t('metrics.subtitle')} />
      {metricsQuery.isPending ? (
        <div className={styles.loading}>{t('common.loading')}</div>
      ) : metricsQuery.isError ? (
        // 之前这里会落进 EmptyState 告诉用户"暂无数据"——把请求失败
        // 说成了没有指标。紧邻的 usageQuery 本来就处理对了，页面自相矛盾。
        <QueryErrorBanner>{t('metrics.loadFailed')}</QueryErrorBanner>
      ) : metricsQuery.data?.data ? (
        <>
          <MetricsCharts data={metricsQuery.data.data} />
          <details className={styles.raw}>
            <summary>{t('metrics.rawJson')}</summary>
            <pre className={styles.pre}>
              {JSON.stringify(metricsQuery.data.data, null, 2)}
            </pre>
          </details>
        </>
      ) : (
        <EmptyState>{t('metrics.noMetrics')}</EmptyState>
      )}

      {usageQuery.isPending ? (
        <div className={styles.usageLoading} role="status">
          {t('metrics.loadingDurableUsage')}
        </div>
      ) : usageQuery.isError ? (
        <QueryErrorBanner>{t('metrics.usageLoadFailed')}</QueryErrorBanner>
      ) : usageQuery.data?.data ? (
        <DurableUsage usage={usageQuery.data.data} />
      ) : null}
    </div>
  );
}
