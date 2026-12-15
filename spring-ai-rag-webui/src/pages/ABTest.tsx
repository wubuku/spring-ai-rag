import { useState } from 'react';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useNavigate, useParams } from 'react-router-dom';
import {
  BarChart, Bar, XAxis, YAxis, CartesianGrid, Tooltip, Legend,
  ResponsiveContainer,
} from 'recharts';
import { abtestApi, type CreateExperimentRequest } from '../api/abtest';
import { useChartTheme } from '../hooks/useChartTheme';
import { PageHeader } from '../components/ui';
import { Dialog } from '../components/Dialog';
import { ImeSafeForm } from '../components/ImeSafeForm';
import { useToast } from '../components/Toast';
import { failureMessage } from '../utils/failureReason';
import { Button } from '../components/Button';
import { EmptyState, QueryErrorBanner, StatusBadge } from '../components/ui';
import { dataGridClassNames } from '../components/ui/DataTable';
import type { StatusTone } from '../components/ui';
import styles from './ABTest.module.css';
import { ArrowLeft, Check, X } from 'lucide-react';

// Experiment states map to semantic tones rather than to raw colours, so the
// badge follows the theme and keeps a readable contrast in both modes. The
// previous inline `background` overrode the palette and forced a white label
// on the warning tone.
const STATUS_TONES: Record<string, StatusTone> = {
  DRAFT: 'neutral',
  RUNNING: 'success',
  PAUSED: 'warning',
  STOPPED: 'neutral',
  COMPLETED: 'primary',
};

export function ABTest() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { experimentId } = useParams();
  const selectedId = experimentId && /^\d+$/.test(experimentId)
    ? Number(experimentId)
    : null;
  const [showCreate, setShowCreate] = useState(false);

  return (
    <div>
      <PageHeader
        title={t('abtest.title')}
        description={t('abtest.subtitle')}
        actions={selectedId === null ? (
          <Button variant="primary" onClick={() => setShowCreate(true)}>
            {t('abtest.createExperiment')}
          </Button>
        ) : undefined}
      />
      {selectedId === null && (
        <ExperimentList onSelect={id => navigate(`/abtest/${id}`)} />
      )}
      {selectedId !== null && (
        <ExperimentDetail
          experimentId={selectedId}
          onBack={() => navigate('/abtest')}
        />
      )}
      {showCreate && <CreateExperimentModal onClose={() => setShowCreate(false)} />}
    </div>
  );
}

// ==================== Experiment List ====================

function ExperimentList({ onSelect }: { onSelect: (id: number) => void }) {
  const { t } = useTranslation();
  const { data, isPending, isError, refetch } = useQuery({
    queryKey: ['abtest', 'experiments'],
    queryFn: () => abtestApi.listExperiments({ size: 100 }),
  });

  return (
    <div>
      {isPending ? (
        <div className={styles.loading}>{t('common.loading')}</div>
      ) : isError ? (
        // 过去失败会落进下面的"暂无实验"：一个网络错误被讲成了"你还没有实验"。
        <QueryErrorBanner onRetry={() => void refetch()} retryLabel={t('common.retry')}>
          {t('abtest.experimentsLoadFailed')}
        </QueryErrorBanner>
      ) : !data?.data?.items?.length ? (
        <div className={styles.emptyPanel}>
          <EmptyState>{t('abtest.noExperiments')}</EmptyState>
        </div>
      ) : (
        <div className={`${styles.table} ${dataGridClassNames.table}`}>
          <div className={`${styles.tableHead} ${dataGridClassNames.header}`}>
            <span>{t('abtest.name')}</span>
            <span>{t('abtest.status')}</span>
            <span>{t('abtest.targetMetric')}</span>
            <span>{t('abtest.samples')}</span>
            <span>{t('abtest.winner')}</span>
            <span>{t('abtest.actions')}</span>
          </div>
          {data.data.items.map(exp => (
            <div key={exp.id} className={`${styles.tableRow} ${dataGridClassNames.row}`}>
              <span className={styles.name}>{exp.experimentName}</span>
              <span>
                <StatusBadge tone={STATUS_TONES[exp.status] ?? 'neutral'}>
                  {exp.status}
                </StatusBadge>
              </span>
              <span>{exp.targetMetric ?? '—'}</span>
              {/* Batch 932: this used to be `sampleCount ?? 0`, against a field
                  the server never had. It is a required number now, and a
                  regression shows up as a type error rather than a plausible
                  zero. */}
              <span>{exp.sampleCount}</span>
              <span>{exp.winner ?? '—'}</span>
              <span>
                <Button
                  variant="link"
                  onClick={() => onSelect(exp.id)}
                >
                  {t('abtest.viewDetails')}
                </Button>
              </span>
            </div>
          ))}
          {/* The envelope knows how many experiments exist beyond this page.
              A bare array could not say so, and a list that quietly stops at
              the page size reads as "that is all of them". */}
          {data.data.totalElements > data.data.items.length && (
            <p className={styles.tableFoot}>
              {t('abtest.showingCount', {
                shown: data.data.items.length,
                total: data.data.totalElements,
              })}
            </p>
          )}
        </div>
      )}

    </div>
  );
}

// ==================== Experiment Detail ====================

function ExperimentDetail({ experimentId, onBack }: { experimentId: number; onBack: () => void }) {
  const { t } = useTranslation();
  const palette = useChartTheme();
  const qc = useQueryClient();
  const { showToast } = useToast();

  const { data: exp, isPending: expPending, isError: expError, refetch: refetchExp } = useQuery({
    queryKey: ['abtest', 'experiment', experimentId],
    queryFn: () => abtestApi.getExperiment(experimentId),
  });

  const {
    data: analysis,
    isError: analysisError,
    refetch: refetchAnalysis,
  } = useQuery({
    queryKey: ['abtest', 'analysis', experimentId],
    queryFn: () => abtestApi.getAnalysis(experimentId),
    enabled: exp?.data?.status === 'COMPLETED' || exp?.data?.status === 'STOPPED',
    retry: false,
  });

  const startMut = useMutation({
    mutationFn: () => abtestApi.startExperiment(experimentId),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['abtest'] }); showToast(t('abtest.started'), 'success'); },
    onError: (error) => showToast(failureMessage(t, 'abtest.startError', error), 'error'),
  });

  const pauseMut = useMutation({
    mutationFn: () => abtestApi.pauseExperiment(experimentId),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['abtest'] }); showToast(t('abtest.paused'), 'success'); },
    onError: (error) => showToast(failureMessage(t, 'abtest.pauseError', error), 'error'),
  });

  const stopMut = useMutation({
    mutationFn: () => abtestApi.stopExperiment(experimentId),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['abtest'] }); showToast(t('abtest.stopped'), 'success'); },
    onError: (error) => showToast(failureMessage(t, 'abtest.stopError', error), 'error'),
  });

  if (expPending) return <div className={styles.loading}>{t('common.loading')}</div>;
  // 顺序很重要：失败必须排在"不存在"之前。过去这两行挨着，用户点开一个
  // 刚被别处删掉的实验，网络失败也会被报成"该实验不存在"——一个把
  // "我读不到" 说成 "它没了" 的误报。
  if (expError) {
    return (
      <QueryErrorBanner onRetry={() => void refetchExp()} retryLabel={t('common.retry')}>
        {t('abtest.experimentLoadFailed')}
      </QueryErrorBanner>
    );
  }
  if (!exp) return <EmptyState>{t('abtest.notFound')}</EmptyState>;

  return (
    <div>
      <button type="button" className={styles.btnBack} onClick={onBack}>
        <ArrowLeft size={16} aria-hidden="true" />
        {t('abtest.back')}
      </button>

      <div className={styles.header}>
        <div>
          <h2>{exp.data.experimentName}</h2>
          <p className={styles.desc}>{exp.data.description}</p>
        </div>
        <StatusBadge tone={STATUS_TONES[exp.data.status] ?? 'neutral'}>
          {exp.data.status}
        </StatusBadge>
      </div>

      {/* Actions */}
      <div className={styles.actions}>
        {exp.data.status === 'DRAFT' && (
          <Button
            variant="primary"
            onClick={() => startMut.mutate()}
            disabled={startMut.isPending}
          >
            {startMut.isPending ? t('common.loading') : t('abtest.start')}
          </Button>
        )}
        {exp.data.status === 'RUNNING' && (
          <Button
            variant="secondary"
            onClick={() => pauseMut.mutate()}
            disabled={pauseMut.isPending}
          >
            {pauseMut.isPending ? t('common.loading') : t('abtest.pause')}
          </Button>
        )}
        {exp.data.status === 'PAUSED' && (
          <Button
            variant="primary"
            onClick={() => startMut.mutate()}
            disabled={startMut.isPending}
          >
            {startMut.isPending ? t('common.loading') : t('abtest.resume')}
          </Button>
        )}
        {(exp.data.status === 'RUNNING' || exp.data.status === 'PAUSED') && (
          <Button
            variant="danger"
            onClick={() => stopMut.mutate()}
            disabled={stopMut.isPending}
          >
            {stopMut.isPending ? t('common.loading') : t('abtest.stop')}
          </Button>
        )}
      </div>

      {/* Stats Summary */}
      <div className={styles.statsGrid}>
        <StatCard label={t('abtest.targetMetric')} value={exp.data.targetMetric ?? '—'} />
        <StatCard label={t('abtest.samples')} value={String(exp.data.sampleCount)} />
        <StatCard label={t('abtest.winner')} value={exp.data.winner ?? t('abtest.noWinner')} />
        <StatCard label={t('abtest.confidence')} value={analysis ? `${(analysis.data.confidenceLevel * 100).toFixed(1)}%` : '—'} />
      </div>

      {/* Analysis Charts */}
      {(exp.data.status === 'COMPLETED' || exp.data.status === 'STOPPED') && analysisError && (
        // `&& analysis &&` 过去让失败的分析整段消失：实验跑完了、结论却没有，
        // 而界面上看不出是"还没算出来"还是"算失败了"。
        <div className={styles.section}>
          <QueryErrorBanner onRetry={() => void refetchAnalysis()} retryLabel={t('common.retry')}>
            {t('abtest.analysisLoadFailed')}
          </QueryErrorBanner>
        </div>
      )}
      {(exp.data.status === 'COMPLETED' || exp.data.status === 'STOPPED') && analysis && (
        <div className={styles.section}>
          <h3>{t('abtest.analysis')}</h3>

          {analysis.data.isSignificant ? (
            <div className={styles.significanceBadge}>
              <Check size={16} aria-hidden="true" /> {t('abtest.statisticallySignificant')} — {analysis.data.recommendation}
            </div>
          ) : (
            <div className={styles.notSignificant}>
              <X size={16} aria-hidden="true" /> {t('abtest.notSignificant')} — {analysis.data.recommendation}
            </div>
          )}

          {analysis.data.variantStats && Object.keys(analysis.data.variantStats).length > 0 && (
            <div className={styles.chartContainer}>
              <ResponsiveContainer width="100%" height={300}>
                <BarChart data={Object.entries(analysis.data.variantStats).map(([name, stats]) => ({
                  name,
                  samples: stats.sampleSize,
                  mean: stats.meanValue,
                  conversion: stats.conversionRate != null ? (stats.conversionRate * 100).toFixed(1) : undefined,
                }))}>
                  <CartesianGrid strokeDasharray="3 3" />
                  <XAxis dataKey="name" />
                  <YAxis />
                  <Tooltip
                    formatter={(v, key) => [v, key]}
                    itemStyle={{ color: 'var(--color-text)' }}
                  />
                  <Legend />
                  <Bar dataKey="samples" fill={palette.primary} name={t('abtest.samples')} />
                  <Bar dataKey="mean" fill={palette.success} name={t('abtest.meanValue')} />
                </BarChart>
              </ResponsiveContainer>
            </div>
          )}

          {/* Variant Table */}
          {analysis.data.variantStats && (
            <div className={`${styles.table} ${dataGridClassNames.table}`}>
              <div className={`${styles.tableHead} ${dataGridClassNames.header}`}>
                <span>{t('abtest.variant')}</span>
                <span>{t('abtest.samples')}</span>
                <span>{t('abtest.meanValue')}</span>
                <span>{t('abtest.stdDeviation')}</span>
                <span>{t('abtest.conversionRate')}</span>
                <span>{t('abtest.confidenceInterval')}</span>
              </div>
              {Object.entries(analysis.data.variantStats).map(([name, stats]) => (
                <div key={name} className={`${styles.tableRow} ${dataGridClassNames.row}`}>
                  <span className={styles.name}>{name}</span>
                  <span>{stats.sampleSize}</span>
                  <span>{stats.meanValue.toFixed(4)}</span>
                  <span>{stats.stdDeviation.toFixed(4)}</span>
                  <span>{stats.conversionRate != null ? `${(stats.conversionRate * 100).toFixed(2)}%` : '—'}</span>
                  <span>
                    {stats.confidenceInterval
                      ? `[${stats.confidenceInterval[0].toFixed(4)}, ${stats.confidenceInterval[1].toFixed(4)}]`
                      : '—'}
                  </span>
                </div>
              ))}
            </div>
          )}
        </div>
      )}
    </div>
  );
}

// ==================== Create Experiment Modal ====================

function StatCard({ label, value }: { label: string; value: string }) {
  return (
    <div className={styles.statCard}>
      <div className={styles.statLabel}>{label}</div>
      <div className={styles.statValue}>{value}</div>
    </div>
  );
}

function CreateExperimentModal({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const { showToast } = useToast();
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [targetMetric, setTargetMetric] = useState('retrieval_precision');
  const [variantA, setVariantA] = useState('control');
  const [variantB, setVariantB] = useState('variant_b');
  const [splitA, setSplitA] = useState('50');
  const [splitB, setSplitB] = useState('50');

  const createMut = useMutation({
    mutationFn: (data: CreateExperimentRequest) => abtestApi.createExperiment(data),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['abtest'] });
      showToast(t('abtest.created'), 'success');
      onClose();
    },
    onError: (error) => showToast(failureMessage(t, 'abtest.createError', error), 'error'),
  });

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    if (!name.trim()) return;
    createMut.mutate({
      experimentName: name.trim(),
      description: description.trim() || undefined,
      targetMetric: targetMetric || undefined,
      trafficSplit: { [variantA]: Number(splitA) / 100, [variantB]: Number(splitB) / 100 },
      minSampleSize: 100,
    });
  };

  return (
    <Dialog
      open
      title={t('abtest.createExperiment')}
      onClose={onClose}
      closeDisabled={createMut.isPending}
      actions={(
        <>
          <Button
            type="button"
            variant="secondary"
            onClick={onClose}
            disabled={createMut.isPending}
          >
            {t('common.cancel')}
          </Button>
          <Button
            type="submit"
            form="create-experiment-form"
            variant="primary"
            disabled={createMut.isPending}
          >
            {createMut.isPending ? t('common.loading') : t('abtest.create')}
          </Button>
        </>
      )}
    >
        <ImeSafeForm id="create-experiment-form" onSubmit={handleSubmit}>
          <div className={styles.formGroup}>
            <label htmlFor="abtest-experiment-name">{t('abtest.name')}</label>
            <input
              id="abtest-experiment-name"
              value={name}
              onChange={e => setName(e.target.value)}
              required
              placeholder={t('abtest.namePlaceholder')}
            />
          </div>
          <div className={styles.formGroup}>
            <label htmlFor="abtest-experiment-description">{t('abtest.description')}</label>
            <textarea
              id="abtest-experiment-description"
              value={description}
              onChange={e => setDescription(e.target.value)}
              rows={2}
            />
          </div>
          <div className={styles.formGroup}>
            <label htmlFor="abtest-target-metric">{t('abtest.targetMetric')}</label>
            <select
              id="abtest-target-metric"
              value={targetMetric}
              onChange={e => setTargetMetric(e.target.value)}
            >
              <option value="retrieval_precision">{t('abtest.metricPrecision')}</option>
              <option value="retrieval_recall">{t('abtest.metricRecall')}</option>
              <option value="user_satisfaction">{t('abtest.metricSatisfaction')}</option>
            </select>
          </div>
          <div className={styles.formRow}>
            <div className={styles.formGroup}>
              <label htmlFor="abtest-variant-a">{t('abtest.variant')} A</label>
              <input
                id="abtest-variant-a"
                value={variantA}
                onChange={e => setVariantA(e.target.value)}
              />
            </div>
            <div className={styles.formGroup} style={{ width: 80 }}>
              <label htmlFor="abtest-split-a">{t('abtest.traffic')}%</label>
              <input
                id="abtest-split-a"
                type="number"
                min="0"
                max="100"
                value={splitA}
                onChange={e => setSplitA(e.target.value)}
              />
            </div>
          </div>
          <div className={styles.formRow}>
            <div className={styles.formGroup}>
              <label htmlFor="abtest-variant-b">{t('abtest.variant')} B</label>
              <input
                id="abtest-variant-b"
                value={variantB}
                onChange={e => setVariantB(e.target.value)}
              />
            </div>
            <div className={styles.formGroup} style={{ width: 80 }}>
              <label htmlFor="abtest-split-b">{t('abtest.traffic')}%</label>
              <input
                id="abtest-split-b"
                type="number"
                min="0"
                max="100"
                value={splitB}
                onChange={e => setSplitB(e.target.value)}
              />
            </div>
          </div>
        </ImeSafeForm>
    </Dialog>
  );
}
