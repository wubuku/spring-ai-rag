import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useSearchParams } from 'react-router-dom';
import { evaluationApi, type EvaluationRunSnapshot } from '../api/evaluation';
import { Card } from '../components/Card';
import { Button } from '../components/Button/Button';
import styles from './Evaluation.module.css';
import { EmptyState, PageHeader, Pager, QueryErrorBanner, Tabs, tabDomIds } from '../components/ui';
import { dataTableClassNames } from '../components/ui/DataTable';
import { failureMessage } from '../utils/failureReason';
import { resolveTabParam, tabSearchParams, toTabItems } from '../utils/urlParams';

/**
 * The tab vocabulary, declared once.
 *
 * `Tab` is `keyof typeof EVALUATION_TABS`, so a tab exists exactly when it has a label.
 * That is the whole point of the shape: the previous code carried a `type Tab` union, a
 * label table and a hand-written validation chain as three separate lists, and editing
 * only the union compiled clean while leaving the new tab unreachable.
 */
const EVALUATION_TABS = {
  report: 'evaluation.tabReport',
  history: 'evaluation.tabHistory',
  feedback: 'evaluation.tabFeedback',
  judge: 'evaluation.tabJudge',
  suites: 'evaluation.tabSuites',
  runs: 'evaluation.tabRuns',
  citations: 'evaluation.tabCitations',
} as const;

type Tab = keyof typeof EVALUATION_TABS;

const EVALUATION_DEFAULT_TAB: Tab = 'report';

function fmt(n: unknown): string {
  if (typeof n === 'number' && Number.isFinite(n)) {
    return n.toFixed(3);
  }
  return '—';
}

type EvaluationCaseSnapshot = NonNullable<EvaluationRunSnapshot['cases']>[number];

function isKnowledgeQaCase(item: EvaluationCaseSnapshot): boolean {
  return item.metrics?.task === 'KNOWLEDGE_QA';
}

function QaRunSummary({ run }: { run: EvaluationRunSnapshot }) {
  const { t } = useTranslation();
  const qaCases = (run.cases ?? []).filter(isKnowledgeQaCase);
  if (qaCases.length === 0) return null;

  const aggregate = run.aggregateMetrics ?? {};
  const judgeCount = qaCases.filter(item => item.metrics?.judge).length;
  const judgePassed = qaCases.filter(item => {
    const judge = item.metrics?.judge;
    return judge && typeof judge === 'object' && (judge as { pass?: unknown }).pass === true;
  }).length;

  return (
    <div className={styles.qaSummary} aria-label={t('evaluation.qaSummary')}>
      <strong>{t('evaluation.qaSummary')}</strong>
      <dl className={styles.qaMetrics}>
        <div>
          <dt>{t('evaluation.qaHardGate')}</dt>
          <dd>{fmt(aggregate.qaPassRate)}</dd>
        </div>
        <div>
          <dt>{t('evaluation.qaCases')}</dt>
          <dd>{qaCases.length}</dd>
        </div>
        <div>
          <dt>{t('evaluation.qaLatency')}</dt>
          <dd>{fmt(aggregate.avgLatencyMs)} ms</dd>
        </div>
        <div>
          <dt>{t('evaluation.qaTokens')}</dt>
          <dd>{typeof aggregate.totalTokens === 'number' ? aggregate.totalTokens : '—'}</dd>
        </div>
        <div>
          <dt>{t('evaluation.qaJudge')}</dt>
          <dd>{judgeCount === 0 ? '—' : `${judgePassed}/${judgeCount}`}</dd>
        </div>
      </dl>
      <p className={styles.muted}>{t('evaluation.qaHardGateHint')}</p>
    </div>
  );
}

export function Evaluation() {
  const PAGE_SIZE = 20;
  const { t } = useTranslation();
  const qc = useQueryClient();
  const [searchParams, setSearchParams] = useSearchParams();
  const tabParam = searchParams.get('tab');
  const tab = resolveTabParam(tabParam, EVALUATION_TABS, EVALUATION_DEFAULT_TAB);
  const [historyPage, setHistoryPage] = useState(0);
  const [feedbackPage, setFeedbackPage] = useState(0);

  const reportQ = useQuery({
    queryKey: ['evaluation-report'],
    queryFn: async () => (await evaluationApi.getReport()).data,
  });

  const historyQ = useQuery({
    queryKey: ['evaluation-history', historyPage],
    queryFn: async () => (await evaluationApi.getHistory({
      page: historyPage,
      size: PAGE_SIZE,
    })).data,
    enabled: tab === 'history',
  });

  const feedbackStatsQ = useQuery({
    queryKey: ['feedback-stats'],
    queryFn: async () => (await evaluationApi.getFeedbackStats()).data,
    enabled: tab === 'feedback' || tab === 'report',
  });

  const feedbackHistoryQ = useQuery({
    queryKey: ['feedback-history', feedbackPage],
    queryFn: async () => (await evaluationApi.getFeedbackHistory({
      page: feedbackPage,
      size: PAGE_SIZE,
    })).data,
    enabled: tab === 'feedback',
  });

  const [evalForm, setEvalForm] = useState({
    query: '',
    retrieved: '',
    relevant: '',
  });
  const evaluateM = useMutation({
    mutationFn: () =>
      evaluationApi.evaluate({
        query: evalForm.query,
        retrievedDocIds: evalForm.retrieved.split(/[,\s]+/).filter(Boolean),
        relevantDocIds: evalForm.relevant.split(/[,\s]+/).filter(Boolean),
      }),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['evaluation-report'] });
      qc.invalidateQueries({ queryKey: ['evaluation-history'] });
    },
  });

  const [judgeForm, setJudgeForm] = useState({ query: '', context: '', answer: '' });
  const judgeM = useMutation({
    mutationFn: () => evaluationApi.answerQuality(judgeForm),
  });

  const cards = useMemo(() => {
    const r = reportQ.data ?? {};
    return [
      { label: t('evaluation.avgMrr'), value: fmt(r.avgMrr ?? r.mrr) },
      { label: t('evaluation.avgNdcg'), value: fmt(r.avgNdcg ?? r.ndcg) },
      { label: t('evaluation.avgHitRate'), value: fmt(r.avgHitRate ?? r.hitRate) },
      { label: t('evaluation.avgPrecision'), value: fmt(r.avgPrecision ?? r.precisionAtK) },
      { label: t('evaluation.total'), value: String(r.totalEvaluations ?? r.total ?? '—') },
    ];
  }, [reportQ.data, t]);

  return (
    <div>
      <PageHeader title={t('evaluation.title')} description={t('evaluation.subtitle')} />

      <Tabs
        idPrefix="evaluation-tabs"
        ariaLabel={t('evaluation.title')}
        items={toTabItems(EVALUATION_TABS, t)}
        activeId={tab}
        onChange={next => setSearchParams(
          tabSearchParams(next as Tab, EVALUATION_DEFAULT_TAB),
        )}
      />

      <div
        role="tabpanel"
        id={tabDomIds('evaluation-tabs', tab).panelId}
        aria-labelledby={tabDomIds('evaluation-tabs', tab).tabId}
        tabIndex={0}
      >
        {tab === 'report' && (
          <section className={styles.section}>
            {reportQ.isPending ? (
              <div className={styles.muted}>{t('common.loading')}</div>
            ) : reportQ.isError ? (
              // 之前这里直接落进 else：用 data ?? {} 渲染出一张全是 — 的
              // "正常"报告，看起来像真数据。失败必须自己说出来。
              <QueryErrorBanner>{t('evaluation.reportLoadFailed')}</QueryErrorBanner>
            ) : (
              <div className={styles.cards}>
                {cards.map(c => (
                  <Card key={c.label}>
                    <div className={styles.cardLabel}>{c.label}</div>
                    <div className={styles.cardValue}>{c.value}</div>
                  </Card>
                ))}
              </div>
            )}

            {feedbackStatsQ.isError && (
              <QueryErrorBanner>{t('evaluation.feedbackStatsLoadFailed')}</QueryErrorBanner>
            )}
            {feedbackStatsQ.data && (
              <div className={styles.subSection}>
                <h2>{t('evaluation.feedbackStats')}</h2>
                <div className={styles.cards}>
                  {Object.entries(feedbackStatsQ.data as Record<string, unknown>).map(
                    ([key, val]) => (
                      <Card key={key}>
                        <div className={styles.cardLabel}>
                          {key === 'thumbsUp'
                            ? t('evaluation.thumbsUp')
                            : key === 'thumbsDown'
                              ? t('evaluation.thumbsDown')
                              : key}
                        </div>
                        <div className={styles.cardValue}>
                          {typeof val === 'number' || typeof val === 'string'
                            ? String(val)
                            : JSON.stringify(val)}
                        </div>
                      </Card>
                    ),
                  )}
                </div>
              </div>
            )}

            <div className={styles.subSection}>
              <h2>{t('evaluation.manualEvaluate')}</h2>
              <div className={styles.form}>
                <label>
                  {t('evaluation.query')}
                  <input
                    value={evalForm.query}
                    onChange={e => setEvalForm({ ...evalForm, query: e.target.value })}
                  />
                </label>
                <label>
                  {t('evaluation.retrievedIds')}
                  <input
                    value={evalForm.retrieved}
                    onChange={e => setEvalForm({ ...evalForm, retrieved: e.target.value })}
                    placeholder="doc1, doc2"
                  />
                </label>
                <label>
                  {t('evaluation.relevantIds')}
                  <input
                    value={evalForm.relevant}
                    onChange={e => setEvalForm({ ...evalForm, relevant: e.target.value })}
                    placeholder="doc1"
                  />
                </label>
                <Button
                  type="button"
                  variant="primary"
                  disabled={evaluateM.isPending || !evalForm.query.trim()}
                  onClick={() => evaluateM.mutate()}
                >
                  {evaluateM.isPending ? t('common.loading') : t('evaluation.runEvaluate')}
                </Button>
                {evaluateM.isSuccess && (
                  <pre className={styles.pre}>{JSON.stringify(evaluateM.data?.data, null, 2)}</pre>
                )}
                {evaluateM.isError && (
                  <QueryErrorBanner>
                    {failureMessage(t, 'evaluation.evaluateFailed', evaluateM.error)}
                  </QueryErrorBanner>
                )}
              </div>
            </div>
          </section>
        )}

        {tab === 'history' && (
          <section className={styles.section}>
            {historyQ.isPending ? (
              <div className={styles.muted}>{t('common.loading')}</div>
            ) : historyQ.isError ? (
              // 失败时原来会显示"暂无历史记录"，把请求失败说成了没有数据。
              <QueryErrorBanner>{t('evaluation.historyLoadFailed')}</QueryErrorBanner>
            ) : (
              <>
                <div className={`${styles.tableWrap} ${dataTableClassNames.frame}`}>
                  <table
                    className={`${styles.table} ${dataTableClassNames.table}`}
                    data-mobile-cards="true"
                  >
                    <caption className="sr-only">{t('evaluation.tabHistory')}</caption>
                    <thead>
                      <tr>
                        <th>ID</th>
                        <th>{t('evaluation.query')}</th>
                        <th>MRR</th>
                        <th>nDCG</th>
                        <th>{t('evaluation.hit')}</th>
                        <th>{t('evaluation.time')}</th>
                      </tr>
                    </thead>
                    <tbody>
                      {(historyQ.data ?? []).map((row, i) => (
                        <tr key={row.id ?? i}>
                          <td data-label="ID">{row.id ?? '—'}</td>
                          <td data-label={t('evaluation.query')} className={styles.ellipsis}>{row.query ?? '—'}</td>
                          <td data-label="MRR">{fmt(row.mrr)}</td>
                          <td data-label="nDCG">{fmt(row.ndcg)}</td>
                          <td data-label={t('evaluation.hit')}>{fmt(row.hitRate)}</td>
                          <td data-label={t('evaluation.time')}>{row.createdAt ?? '—'}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                  {(historyQ.data ?? []).length === 0 && (
                    <EmptyState>{t('evaluation.emptyHistory')}</EmptyState>
                  )}
                </div>
                {(historyQ.data ?? []).length > 0 && (
                  <Pager
                    page={historyPage}
                    hasNext={(historyQ.data ?? []).length === PAGE_SIZE}
                    onChange={setHistoryPage}
                    summary={t('common.page', { page: historyPage + 1 })}
                    previousLabel={t('common.previous')}
                    nextLabel={t('common.next')}
                    label={t('evaluation.tabHistory')}
                  />
                )}
              </>
            )}
          </section>
        )}

        {tab === 'feedback' && (
          <section className={styles.section}>
            {feedbackStatsQ.isError && (
              <QueryErrorBanner>{t('evaluation.feedbackStatsLoadFailed')}</QueryErrorBanner>
            )}
            {feedbackStatsQ.data && (
              <pre className={styles.pre}>{JSON.stringify(feedbackStatsQ.data, null, 2)}</pre>
            )}
            {feedbackHistoryQ.isError && (
              <QueryErrorBanner>{t('evaluation.feedbackHistoryLoadFailed')}</QueryErrorBanner>
            )}
            <div className={`${styles.tableWrap} ${dataTableClassNames.frame}`}>
              <table className={`${styles.table} ${dataTableClassNames.table}`}>
                <caption className="sr-only">{t('evaluation.tabFeedback')}</caption>
                <thead>
                  <tr>
                    <th>ID</th>
                    <th>{t('evaluation.query')}</th>
                    <th>{t('evaluation.feedbackType')}</th>
                    <th>{t('evaluation.time')}</th>
                  </tr>
                </thead>
                <tbody>
                  {(feedbackHistoryQ.data ?? []).map((row, i) => (
                    <tr key={row.id ?? i}>
                      <td>{row.id ?? '—'}</td>
                      <td className={styles.ellipsis}>{row.query ?? '—'}</td>
                      <td>{row.feedbackType ?? '—'}</td>
                      <td>{row.createdAt ?? '—'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {(feedbackHistoryQ.data ?? []).length > 0 && (
              <Pager
                page={feedbackPage}
                hasNext={(feedbackHistoryQ.data ?? []).length === PAGE_SIZE}
                onChange={setFeedbackPage}
                summary={t('common.page', { page: feedbackPage + 1 })}
                previousLabel={t('common.previous')}
                nextLabel={t('common.next')}
                label={t('evaluation.tabFeedback')}
              />
            )}
          </section>
        )}

        {tab === 'judge' && (
          <section className={styles.section}>
            <div className={styles.form}>
              <label>
                {t('evaluation.query')}
                <textarea
                  rows={2}
                  value={judgeForm.query}
                  onChange={e => setJudgeForm({ ...judgeForm, query: e.target.value })}
                />
              </label>
              <label>
                {t('evaluation.context')}
                <textarea
                  rows={4}
                  value={judgeForm.context}
                  onChange={e => setJudgeForm({ ...judgeForm, context: e.target.value })}
                />
              </label>
              <label>
                {t('evaluation.answer')}
                <textarea
                  rows={4}
                  value={judgeForm.answer}
                  onChange={e => setJudgeForm({ ...judgeForm, answer: e.target.value })}
                />
              </label>
              <Button
                type="button"
                variant="primary"
                disabled={judgeM.isPending || !judgeForm.query.trim()}
                onClick={() => judgeM.mutate()}
              >
                {judgeM.isPending ? t('common.loading') : t('evaluation.runJudge')}
              </Button>
              {judgeM.isSuccess && (
                <pre className={styles.pre}>{JSON.stringify(judgeM.data?.data, null, 2)}</pre>
              )}
              {judgeM.isError && (
                <QueryErrorBanner>
                  {failureMessage(t, 'evaluation.judgeFailed', judgeM.error)}
                </QueryErrorBanner>
              )}
            </div>
          </section>
        )}

        {tab === 'suites' && <SuitesPanel />}
        {tab === 'runs' && <RunsPanel />}
        {tab === 'citations' && <CitationsPanel />}
      </div>
    </div>
  );
}

function SuitesPanel() {
  const { t } = useTranslation();
  const [suiteKey, setSuiteKey] = useState('');
  const [name, setName] = useState('');
  const [definition, setDefinition] = useState('{"cases":[]}');
  const suitesQ = useQuery({
    queryKey: ['evaluation-suites'],
    queryFn: async () => (await evaluationApi.listSuites()).data,
  });
  const createM = useMutation({
    mutationFn: () => evaluationApi.createSuite({ suiteKey, name }),
  });
  const versionM = useMutation({
    mutationFn: () => evaluationApi.createVersion(suiteKey, JSON.parse(definition)),
  });
  return (
    <section className={styles.section} aria-label={t('evaluation.tabSuites')}>
      {suitesQ.isError && (
        <QueryErrorBanner>{t('evaluation.suitesFailed')}</QueryErrorBanner>
      )}
      <div className={styles.muted}>{t('evaluation.suitesHint')}</div>
      <ul>
        {(Array.isArray(suitesQ.data) ? suitesQ.data : []).map(suite => (
          <li key={suite.id}>
            {suite.suiteKey} — {suite.name}
          </li>
        ))}
      </ul>
      <div className={styles.form}>
        <label>
          {t('evaluation.suiteKey')}
          <input value={suiteKey} onChange={e => setSuiteKey(e.target.value)} />
        </label>
        <label>
          {t('evaluation.suiteName')}
          <input value={name} onChange={e => setName(e.target.value)} />
        </label>
        <Button
          type="button"
          variant="primary"
          onClick={() => createM.mutate()}
          disabled={createM.isPending}
        >
          {t('evaluation.createSuite')}
        </Button>
        {createM.isError && (
          <QueryErrorBanner>
            {failureMessage(t, 'evaluation.createSuiteFailed', createM.error)}
          </QueryErrorBanner>
        )}
        <label>
          {t('evaluation.definition')}
          <textarea rows={8} value={definition} onChange={e => setDefinition(e.target.value)} />
        </label>
        <Button
          type="button"
          variant="primary"
          onClick={() => versionM.mutate()}
          disabled={versionM.isPending}
        >
          {t('evaluation.importVersion')}
        </Button>
        {versionM.isError && (
          <QueryErrorBanner>
            {failureMessage(t, 'evaluation.importVersionFailed', versionM.error)}
          </QueryErrorBanner>
        )}
      </div>
    </section>
  );
}

function RunsPanel() {
  const { t } = useTranslation();
  const [suiteKey, setSuiteKey] = useState('');
  const [runId, setRunId] = useState('');
  const startM = useMutation({
    mutationFn: () => evaluationApi.createRun({ suiteKey }),
  });
  const runQ = useQuery({
    queryKey: ['evaluation-run', runId],
    queryFn: async () => (await evaluationApi.getRun(runId)).data,
    enabled: runId.length > 0,
    refetchInterval: query => {
      const status = query.state.data?.status;
      return status === 'QUEUED' || status === 'RUNNING' ? 2000 : false;
    },
  });
  return (
    <section className={styles.section} aria-label={t('evaluation.tabRuns')}>
      <div className={styles.form}>
        <label>
          {t('evaluation.suiteKey')}
          <input value={suiteKey} onChange={e => setSuiteKey(e.target.value)} />
        </label>
        <Button
          type="button"
          variant="primary"
          onClick={() => startM.mutate()}
          disabled={startM.isPending}
        >
          {t('evaluation.startRun')}
        </Button>
        {startM.isError && (
          <QueryErrorBanner>
            {failureMessage(t, 'evaluation.startRunFailed', startM.error)}
          </QueryErrorBanner>
        )}
        {startM.data?.data?.id && (
          <div>
            {t('evaluation.runStatus')}: {startM.data.data.status}
          </div>
        )}
        <label>
          {t('evaluation.runId')}
          <input value={runId} onChange={e => setRunId(e.target.value)} />
        </label>
        {runQ.isError && (
          <QueryErrorBanner>{t('evaluation.runLoadFailed')}</QueryErrorBanner>
        )}
        {runQ.data && (
          <>
            <QaRunSummary run={runQ.data} />
            <pre className={styles.pre}>{JSON.stringify(runQ.data, null, 2)}</pre>
          </>
        )}
      </div>
    </section>
  );
}

function CitationsPanel() {
  const { t } = useTranslation();
  const tracesQ = useQuery({
    queryKey: ['retrieval-traces-citations'],
    queryFn: async () => (await evaluationApi.listCitationTraces()).data,
  });
  return (
    <section className={styles.section} aria-label={t('evaluation.tabCitations')}>
      <p className={styles.muted}>{t('evaluation.citationsHint')}</p>
      {tracesQ.isPending && <div className={styles.muted}>{t('common.loading')}</div>}
      {tracesQ.isError && (
        <QueryErrorBanner>{t('evaluation.citationsFailed')}</QueryErrorBanner>
      )}
      <div className={`${styles.tableWrap} ${dataTableClassNames.frame}`}>
        <table className={`${styles.table} ${dataTableClassNames.table}`}>
          <caption className="sr-only">{t('evaluation.tabCitations')}</caption>
          <thead>
            <tr>
              <th>{t('evaluation.traceId')}</th>
              <th>{t('evaluation.citationStatus')}</th>
              <th>{t('evaluation.outcome')}</th>
            </tr>
          </thead>
          <tbody>
            {(tracesQ.data?.items ?? []).map(item => (
              <tr key={item.traceId}>
                <td>{item.traceId}</td>
                <td>{item.citationStatus ?? '—'}</td>
                <td>{item.outcomeCode ?? '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
