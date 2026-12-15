import { useState, type FormEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useNavigate, useParams } from 'react-router-dom';
import {
  ArrowLeft,
  Bot,
  Copy,
  KeyRound,
  Plus,
  Send,
  Trash2,
  Upload,
} from 'lucide-react';
import {
  digitalTwinsApi,
  type AssistantProfileItem,
  type PinnedDocumentItem,
} from '../api/digitalTwins';
import { collectionsApi } from '../api/collections';
import { apiKeysApi } from '../api/apikeys';
import { chatApi } from '../api/chat';
import { Card } from '../components/Card';
import { Dialog } from '../components/Dialog';
import { ConfirmDialog } from '../components/Dialog/ConfirmDialog';
import { useToast } from '../components/Toast';
import {
  EmptyState,
  PageHeader,
  QueryErrorBanner,
  StatusBadge,
  Tabs,
  tabDomIds,
} from '../components/ui';
import { Button } from '../components/Button';
import {
  DIGITAL_TWIN_STARTER_PACKS,
  buildEmbedWidgetSnippet,
  buildMcpMemorySnippet,
  buildOpenAiAdvisorSnippet,
  type DigitalTwinStarterPack,
} from '../features/digitalTwin/starterPacks';
import { copyText } from '../utils/clipboard';
import { failureMessage } from '../utils/failureReason';
import styles from './DigitalTwins.module.css';

type StudioTab = 'knowledge' | 'persona' | 'playground' | 'publish';

function slugifyKey(input: string): string {
  const cleaned = input
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9-]+/g, '-')
    .replace(/^-+|-+$/g, '');
  return cleaned || 'my-twin';
}

export function DigitalTwins() {
  const { t } = useTranslation();
  const { profileKey } = useParams();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const { showToast } = useToast();

  const [wizardOpen, setWizardOpen] = useState(false);
  const [starterId, setStarterId] = useState<DigitalTwinStarterPack['id']>('expert-advisor');
  const [displayName, setDisplayName] = useState('');
  const [newProfileKey, setNewProfileKey] = useState('');
  const [description, setDescription] = useState('');
  const [collectionKey, setCollectionKey] = useState('');
  const [systemPrompt, setSystemPrompt] = useState('');
  const [autoCreateCollection, setAutoCreateCollection] = useState(true);
  const [exposeAsOpenAi, setExposeAsOpenAi] = useState(true);
  const [attributionGuard, setAttributionGuard] = useState(true);
  const [deleteTarget, setDeleteTarget] = useState<AssistantProfileItem | null>(null);

  const profilesQ = useQuery({
    queryKey: ['digital-twins'],
    queryFn: async () => (await digitalTwinsApi.listProfiles()).data,
  });

  const createM = useMutation({
    mutationFn: async () => {
      const starter =
        DIGITAL_TWIN_STARTER_PACKS.find(pack => pack.id === starterId) ??
        DIGITAL_TWIN_STARTER_PACKS[0];
      const finalKey = slugifyKey(newProfileKey || displayName);
      const finalCollection = slugifyKey(collectionKey || `${finalKey}-kb`);
      if (autoCreateCollection) {
        try {
          await collectionsApi.create({
            collectionKey: finalCollection,
            name: `${displayName.trim() || finalKey} KB`,
            description: description.trim() || undefined,
          });
        } catch {
          // Existing collection with the same key can be reused safely.
        }
      }
      const res = await digitalTwinsApi.createProfile({
        profileKey: finalKey,
        displayName: displayName.trim() || finalKey,
        description: description.trim() || undefined,
        systemPrompt:
          systemPrompt.trim() ||
          t(`digitalTwins.starterPrompt.${starter.id}`),
        defaultCollectionKeys: [finalCollection],
        defaultChatMode: starter.defaultChatMode,
        attributionGuardEnabled: attributionGuard,
        exposeAsOpenAiModel: exposeAsOpenAi,
        enabled: true,
        contextBudget: starter.contextBudget,
      });
      return res.data;
    },
    onSuccess: created => {
      qc.invalidateQueries({ queryKey: ['digital-twins'] });
      qc.invalidateQueries({ queryKey: ['collections'] });
      setWizardOpen(false);
      setDisplayName('');
      setNewProfileKey('');
      setDescription('');
      setCollectionKey('');
      setSystemPrompt('');
      showToast(t('digitalTwins.created'), 'success');
      navigate(`/digital-twins/${encodeURIComponent(created.profileKey)}`);
    },
  });

  const deleteM = useMutation({
    mutationFn: (key: string) => digitalTwinsApi.deleteProfile(key),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['digital-twins'] });
      setDeleteTarget(null);
      showToast(t('digitalTwins.deleted'), 'success');
    },
  });

  if (profileKey) {
    return <DigitalTwinWorkbench profileKey={profileKey} />;
  }

  const profiles = Array.isArray(profilesQ.data) ? profilesQ.data : [];

  const handleApplyStarter = (pack: DigitalTwinStarterPack) => {
    setStarterId(pack.id);
    setExposeAsOpenAi(pack.exposeAsOpenAiModel);
    setAttributionGuard(pack.attributionGuardEnabled);
    if (!systemPrompt.trim()) {
      setSystemPrompt(t(`digitalTwins.starterPrompt.${pack.id}`));
    }
  };

  const handleWizardSubmit = (event: FormEvent) => {
    event.preventDefault();
    if (!displayName.trim() || createM.isPending) return;
    createM.mutate();
  };

  return (
    <div className={styles.page}>
      <PageHeader
        title={t('digitalTwins.title')}
        description={t('digitalTwins.subtitle')}
        actions={
          <div className={styles.headerActions}>
            <Button
              variant="primary"
              type="button"
              onClick={() => setWizardOpen(true)}
            >
              <Plus size={16} aria-hidden="true" />
              {t('digitalTwins.createBtn')}
            </Button>
          </div>
        }
      />

      {deleteM.isError && (
        <QueryErrorBanner>
          {failureMessage(t, 'digitalTwins.deleteFailed', deleteM.error)}
        </QueryErrorBanner>
      )}

      {profilesQ.isPending ? (
        <div className={styles.muted}>{t('common.loading')}</div>
      ) : profilesQ.isError ? (
        <QueryErrorBanner onRetry={() => void profilesQ.refetch()} retryLabel={t('common.retry')}>
          {t('digitalTwins.loadFailed')}
        </QueryErrorBanner>
      ) : profiles.length === 0 ? (
        <EmptyState>
          <p>{t('digitalTwins.empty')}</p>
          <Button
            variant="primary"
            type="button"
            onClick={() => setWizardOpen(true)}
          >
            <Bot size={16} aria-hidden="true" />
            {t('digitalTwins.createFirst')}
          </Button>
        </EmptyState>
      ) : (
        <div className={styles.grid}>
          {profiles.map(profile => (
            <Card key={profile.profileKey}>
              <div className={styles.profileCard}>
                <div className={styles.cardTop}>
                  <div>
                    <h2 className={styles.cardTitle}>{profile.displayName}</h2>
                    <div className={styles.cardMeta}>{profile.profileKey}</div>
                  </div>
                  <StatusBadge tone={profile.enabled ? 'success' : 'neutral'}>
                    {profile.enabled ? t('digitalTwins.enabled') : t('digitalTwins.disabled')}
                  </StatusBadge>
                </div>
                {profile.description && (
                  <p className={styles.cardDesc}>{profile.description}</p>
                )}
                <div className={styles.tagRow}>
                  {(profile.defaultCollectionKeys ?? []).map(ck => (
                    <span key={ck} className={styles.tag}>
                      {ck}
                    </span>
                  ))}
                  {profile.exposeAsOpenAiModel && (
                    <span className={styles.tag}>{t('digitalTwins.openaiBadge')}</span>
                  )}
                  {profile.attributionGuardEnabled && (
                    <span className={styles.tag}>{t('digitalTwins.attributionBadge')}</span>
                  )}
                </div>
                <div className={styles.cardFooter}>
                  <button
                    type="button"
                    className={styles.primaryBtn}
                    onClick={() =>
                      navigate(`/digital-twins/${encodeURIComponent(profile.profileKey)}`)
                    }
                  >
                    {t('digitalTwins.openStudio')}
                  </button>
                  <button
                    type="button"
                    className={styles.dangerBtn}
                    disabled={deleteM.isPending}
                    onClick={() => setDeleteTarget(profile)}
                  >
                    <Trash2 size={14} aria-hidden="true" />
                    {t('common.delete')}
                  </button>
                </div>
              </div>
            </Card>
          ))}
        </div>
      )}

      <Dialog
        open={wizardOpen}
        title={t('digitalTwins.wizardTitle')}
        onClose={() => setWizardOpen(false)}
        closeDisabled={createM.isPending}
        size="large"
        actions={
          <>
            <button
              type="button"
              className={styles.secondaryBtn}
              disabled={createM.isPending}
              onClick={() => setWizardOpen(false)}
            >
              {t('common.cancel')}
            </button>
            <button
              type="submit"
              form="digital-twin-wizard-form"
              className={styles.primaryBtn}
              disabled={createM.isPending || !displayName.trim()}
            >
              {createM.isPending ? t('common.loading') : t('digitalTwins.wizardSubmit')}
            </button>
          </>
        }
      >
        <form id="digital-twin-wizard-form" className={styles.form} onSubmit={handleWizardSubmit}>
          {createM.isError && (
            <QueryErrorBanner>
              {failureMessage(t, 'digitalTwins.createFailed', createM.error)}
            </QueryErrorBanner>
          )}
          <div className={styles.field}>
            <span className={styles.fieldLabel}>{t('digitalTwins.selectStarter')}</span>
            <div className={styles.starterGrid}>
              {DIGITAL_TWIN_STARTER_PACKS.map(pack => (
                <button
                  key={pack.id}
                  type="button"
                  className={styles.starterBtn}
                  aria-pressed={starterId === pack.id}
                  onClick={() => handleApplyStarter(pack)}
                >
                  <strong>{t(`digitalTwins.starter.${pack.id}.title`)}</strong>
                  <span className={styles.fieldHint}>
                    {t(`digitalTwins.starter.${pack.id}.desc`)}
                  </span>
                </button>
              ))}
            </div>
          </div>

          <div className={styles.formGrid}>
            <label className={styles.field}>
              <span className={styles.fieldLabel}>{t('digitalTwins.displayName')}</span>
              <input
                className={styles.input}
                required
                value={displayName}
                onChange={e => setDisplayName(e.target.value)}
                placeholder={t('digitalTwins.displayNamePlaceholder')}
              />
            </label>
            <label className={styles.field}>
              <span className={styles.fieldLabel}>{t('digitalTwins.profileKey')}</span>
              <input
                className={styles.input}
                value={newProfileKey}
                onChange={e => setNewProfileKey(e.target.value)}
                placeholder={slugifyKey(displayName || 'twin-advisor')}
              />
            </label>
          </div>

          <div className={styles.formGrid}>
            <label className={styles.field}>
              <span className={styles.fieldLabel}>{t('digitalTwins.collectionKey')}</span>
              <input
                className={styles.input}
                value={collectionKey}
                onChange={e => setCollectionKey(e.target.value)}
                placeholder={`${slugifyKey(newProfileKey || displayName || 'twin-advisor')}-kb`}
              />
            </label>
            <label className={styles.field}>
              <span className={styles.fieldLabel}>{t('digitalTwins.description')}</span>
              <input
                className={styles.input}
                value={description}
                onChange={e => setDescription(e.target.value)}
                placeholder={t('digitalTwins.descriptionPlaceholder')}
              />
            </label>
          </div>

          <label className={styles.field}>
            <span className={styles.fieldLabel}>{t('digitalTwins.systemPrompt')}</span>
            <textarea
              className={styles.textarea}
              value={systemPrompt}
              onChange={e => setSystemPrompt(e.target.value)}
              placeholder={t(`digitalTwins.starterPrompt.${starterId}`)}
            />
          </label>

          <div className={styles.checkboxRow}>
            <label className={styles.checkboxLabel}>
              <input
                type="checkbox"
                checked={autoCreateCollection}
                onChange={e => setAutoCreateCollection(e.target.checked)}
              />
              {t('digitalTwins.autoCreateCollection')}
            </label>
            <label className={styles.checkboxLabel}>
              <input
                type="checkbox"
                checked={exposeAsOpenAi}
                onChange={e => setExposeAsOpenAi(e.target.checked)}
              />
              {t('digitalTwins.exposeAsOpenAi')}
            </label>
            <label className={styles.checkboxLabel}>
              <input
                type="checkbox"
                checked={attributionGuard}
                onChange={e => setAttributionGuard(e.target.checked)}
              />
              {t('digitalTwins.attributionGuard')}
            </label>
          </div>
        </form>
      </Dialog>

      <ConfirmDialog
        open={Boolean(deleteTarget)}
        title={t('digitalTwins.deleteTitle')}
        description={t('digitalTwins.deleteConfirm', { name: deleteTarget?.displayName ?? '' })}
        confirmLabel={t('common.delete')}
        cancelLabel={t('common.cancel')}
        danger
        pending={deleteM.isPending}
        onClose={() => setDeleteTarget(null)}
        onConfirm={() => {
          if (deleteTarget) deleteM.mutate(deleteTarget.profileKey);
        }}
      />
    </div>
  );
}

function DigitalTwinWorkbench({ profileKey }: { profileKey: string }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const { showToast } = useToast();
  const [activeTab, setActiveTab] = useState<StudioTab>('knowledge');

  const [uploadFile, setUploadFile] = useState<File | null>(null);
  const [lastImportJobId, setLastImportJobId] = useState('');

  const [pinDocId, setPinDocId] = useState('');
  const [pinRole, setPinRole] = useState<PinnedDocumentItem['pinRole']>('GUARDRAIL');
  const [unpinTarget, setUnpinTarget] = useState<number | null>(null);

  const [question, setQuestion] = useState('');
  const [answer, setAnswer] = useState('');

  const [issuedKey, setIssuedKey] = useState('');
  const [widgetKey, setWidgetKey] = useState(`wgt-${profileKey}`);
  const [widgetOrigins, setWidgetOrigins] = useState(
    typeof window !== 'undefined' ? window.location.origin : 'https://example.com',
  );
  const [widgetTheme, setWidgetTheme] = useState<'auto' | 'light' | 'dark'>('auto');
  const [originError, setOriginError] = useState('');

  const profileQ = useQuery({
    queryKey: ['digital-twin', profileKey],
    queryFn: async () => (await digitalTwinsApi.getProfile(profileKey)).data,
  });

  const widgetsQ = useQuery({
    queryKey: ['digital-twin-widgets'],
    queryFn: async () => (await digitalTwinsApi.listWidgets()).data,
    enabled: activeTab === 'publish',
  });

  const importJobQ = useQuery({
    queryKey: ['digital-twin-import-job', lastImportJobId],
    queryFn: async () => (await digitalTwinsApi.getImportJob(lastImportJobId)).data,
    enabled: lastImportJobId.length > 0,
  });

  const uploadM = useMutation({
    mutationFn: async () => {
      const ck = profileQ.data?.defaultCollectionKeys?.[0];
      if (!ck || !uploadFile) throw new Error('missing file or collection');
      return (await digitalTwinsApi.uploadImportJob(ck, uploadFile)).data;
    },
    onSuccess: job => {
      setLastImportJobId(job.jobUuid);
      setUploadFile(null);
      showToast(t('digitalTwins.uploadAccepted'), 'success');
    },
  });

  const pinM = useMutation({
    mutationFn: async () => {
      const docIdNum = Number(pinDocId);
      if (!Number.isFinite(docIdNum) || docIdNum <= 0) throw new Error('invalid documentId');
      await digitalTwinsApi.pinDocument(profileKey, {
        documentId: docIdNum,
        pinRole,
        sortOrder: 1,
        enabled: true,
      });
    },
    onSuccess: () => {
      setPinDocId('');
      qc.invalidateQueries({ queryKey: ['digital-twin', profileKey] });
      showToast(t('digitalTwins.pinnedSaved'), 'success');
    },
  });

  const unpinM = useMutation({
    mutationFn: (documentId: number) => digitalTwinsApi.unpinDocument(profileKey, documentId),
    onSuccess: () => {
      setUnpinTarget(null);
      qc.invalidateQueries({ queryKey: ['digital-twin', profileKey] });
      showToast(t('digitalTwins.unpinnedSaved'), 'success');
    },
  });

  const chatM = useMutation({
    mutationFn: async () => {
      const res = await chatApi.ask({
        message: question.trim(),
        collectionKeys: profileQ.data?.defaultCollectionKeys ?? [],
      });
      return res.data;
    },
    onSuccess: data => {
      setAnswer(data.answer ?? '');
    },
  });

  const mintKeyM = useMutation({
    mutationFn: async () => {
      const now = new Date();
      const mm = String(now.getUTCMonth() + 1).padStart(2, '0');
      const dd = String(now.getUTCDate()).padStart(2, '0');
      const expiresAt = `${now.getUTCFullYear() + 1}-${mm}-${dd}T23:59:00`;
      const res = await apiKeysApi.createKey({
        name: `twin-${profileKey}`,
        expiresAt,
        allowedCollectionKeys: profileQ.data?.defaultCollectionKeys ?? [],
        capabilities: ['RAG_READ'],
      });
      return res.data;
    },
    onSuccess: created => {
      if (created.rawKey) setIssuedKey(created.rawKey);
      showToast(t('digitalTwins.keyIssued'), 'success');
    },
  });

  const createWidgetM = useMutation({
    mutationFn: async () => {
      const origins = widgetOrigins
        .split(/[,\n]+/)
        .map(s => s.trim())
        .filter(Boolean);
      if (origins.length === 0 || origins.some(o => o === '*' || !/^https?:\/\//i.test(o))) {
        setOriginError(t('digitalTwins.invalidOrigins'));
        throw new Error('invalid origins');
      }
      setOriginError('');
      const profileId = profileQ.data?.id;
      if (!profileId) throw new Error('missing profileId');
      return (
        await digitalTwinsApi.createWidget({
          widgetKey: slugifyKey(widgetKey),
          assistantProfileId: profileId,
          displayName: profileQ.data?.displayName || profileKey,
          allowedOrigins: origins,
          welcomeMessage: t('digitalTwins.defaultWidgetWelcome'),
          disclaimerText: t('digitalTwins.defaultWidgetDisclaimer'),
          showCitations: true,
          rateLimitPerMinute: 20,
          dailyTokenQuota: 100000,
          visibilityFilter: 'public',
          enabled: true,
          theme: { mode: widgetTheme },
        })
      ).data;
    },
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['digital-twin-widgets'] });
      showToast(t('digitalTwins.widgetCreated'), 'success');
    },
  });

  const handleCopy = async (text: string) => {
    const result = await copyText(text);
    showToast(
      result === 'copied' ? t('common.copied') : t('common.copyFailed'),
      result === 'copied' ? 'success' : 'error',
    );
  };

  const baseUrl = typeof window !== 'undefined' ? window.location.origin : 'http://localhost:8081';
  const profile = profileQ.data;
  const pinnedRatio = Math.round((profile?.contextBudget?.maxPinnedRatio ?? 0.35) * 100);
  const retrievedRatio = Math.round((profile?.contextBudget?.minRetrievedChunksRatio ?? 0.4) * 100);
  const outputRatio = Math.max(5, 100 - pinnedRatio - retrievedRatio);

  const tabItems = [
    { id: 'knowledge', label: t('digitalTwins.tabKnowledge') },
    { id: 'persona', label: t('digitalTwins.tabPersona') },
    { id: 'playground', label: t('digitalTwins.tabPlayground') },
    { id: 'publish', label: t('digitalTwins.tabPublish') },
  ];

  const myWidgets = (Array.isArray(widgetsQ.data) ? widgetsQ.data : []).filter(
    w => !profile || w.assistantProfileId === profile.id,
  );

  return (
    <div className={styles.page}>
      <PageHeader
        title={profile?.displayName ?? profileKey}
        description={profile?.description ?? t('digitalTwins.workbenchSubtitle')}
        actions={
          <button
            type="button"
            className={styles.secondaryBtn}
            onClick={() => navigate('/digital-twins')}
          >
            <ArrowLeft size={16} aria-hidden="true" />
            {t('digitalTwins.backToList')}
          </button>
        }
      />

      {profileQ.isError && (
        <QueryErrorBanner onRetry={() => void profileQ.refetch()} retryLabel={t('common.retry')}>
          {t('digitalTwins.loadFailed')}
        </QueryErrorBanner>
      )}

      <Tabs
        idPrefix="digital-twin-tabs"
        ariaLabel={t('digitalTwins.title')}
        items={tabItems}
        activeId={activeTab}
        onChange={next => setActiveTab(next as StudioTab)}
      />

      <div
        role="tabpanel"
        id={tabDomIds('digital-twin-tabs', activeTab).panelId}
        aria-labelledby={tabDomIds('digital-twin-tabs', activeTab).tabId}
      >
        {activeTab === 'knowledge' && (
          <Card>
            <section className={styles.section}>
              <h2 className={styles.sectionTitle}>{t('digitalTwins.uploadTitle')}</h2>
              <p className={styles.muted}>{t('digitalTwins.uploadHint')}</p>
              <label className={styles.field}>
                <span className={styles.fieldLabel}>{t('digitalTwins.selectFile')}</span>
                <input
                  className={styles.input}
                  type="file"
                  accept=".md,.txt,.pdf,.docx,.epub,.pptx,.html,.json,.csv"
                  onChange={e => setUploadFile(e.target.files?.[0] ?? null)}
                />
              </label>
              <div className={styles.btnRow}>
                <button
                  type="button"
                  className={styles.primaryBtn}
                  disabled={!uploadFile || uploadM.isPending}
                  onClick={() => uploadM.mutate()}
                >
                  <Upload size={16} aria-hidden="true" />
                  {uploadM.isPending ? t('common.loading') : t('digitalTwins.uploadSubmit')}
                </button>
              </div>
              {uploadM.isError && (
                <QueryErrorBanner>
                  {failureMessage(t, 'digitalTwins.uploadFailed', uploadM.error)}
                </QueryErrorBanner>
              )}
              {importJobQ.isError && (
                <QueryErrorBanner>{t('digitalTwins.importStatusFailed')}</QueryErrorBanner>
              )}
              {importJobQ.data && (
                <div className={styles.tagRow}>
                  <StatusBadge tone={importJobQ.data.status === 'SUCCEEDED' ? 'success' : 'info'}>
                    {importJobQ.data.status}
                  </StatusBadge>
                  <span className={styles.cardMeta}>{importJobQ.data.jobUuid}</span>
                </div>
              )}
            </section>
          </Card>
        )}

        {activeTab === 'persona' && (
          <div className={styles.section}>
            <Card>
              <section className={styles.section}>
                <h2 className={styles.sectionTitle}>{t('digitalTwins.budgetTitle')}</h2>
                <div className={styles.budgetBar} aria-label={t('digitalTwins.budgetTitle')}>
                  <div className={styles.budgetPinned} style={{ width: `${pinnedRatio}%` }} />
                  <div className={styles.budgetRetrieved} style={{ width: `${retrievedRatio}%` }} />
                  <div className={styles.budgetOutput} style={{ width: `${outputRatio}%` }} />
                </div>
                <div className={styles.budgetLegend}>
                  <span>{t('digitalTwins.budgetPinned', { pct: pinnedRatio })}</span>
                  <span>{t('digitalTwins.budgetRetrieved', { pct: retrievedRatio })}</span>
                  <span>{t('digitalTwins.budgetOutput', { pct: outputRatio })}</span>
                </div>
              </section>
            </Card>

            <Card>
              <section className={styles.section}>
                <h2 className={styles.sectionTitle}>{t('digitalTwins.pinnedTitle')}</h2>
                <div className={styles.formGrid}>
                  <label className={styles.field}>
                    <span className={styles.fieldLabel}>{t('digitalTwins.documentId')}</span>
                    <input
                      className={styles.input}
                      type="number"
                      min={1}
                      value={pinDocId}
                      onChange={e => setPinDocId(e.target.value)}
                      placeholder="101"
                    />
                  </label>
                  <label className={styles.field}>
                    <span className={styles.fieldLabel}>{t('digitalTwins.pinRole')}</span>
                    <select
                      className={styles.select}
                      value={pinRole}
                      onChange={e => setPinRole(e.target.value as PinnedDocumentItem['pinRole'])}
                    >
                      <option value="GUARDRAIL">{t('digitalTwins.role.GUARDRAIL')}</option>
                      <option value="PERSONA">{t('digitalTwins.role.PERSONA')}</option>
                      <option value="STATE">{t('digitalTwins.role.STATE')}</option>
                      <option value="EXAMPLE">{t('digitalTwins.role.EXAMPLE')}</option>
                    </select>
                  </label>
                </div>
                <div className={styles.btnRow}>
                  <button
                    type="button"
                    className={styles.primaryBtn}
                    disabled={!pinDocId.trim() || pinM.isPending}
                    onClick={() => pinM.mutate()}
                  >
                    {pinM.isPending ? t('common.loading') : t('digitalTwins.pinSubmit')}
                  </button>
                </div>
                {pinM.isError && (
                  <QueryErrorBanner>
                    {failureMessage(t, 'digitalTwins.pinFailed', pinM.error)}
                  </QueryErrorBanner>
                )}
                {unpinM.isError && (
                  <QueryErrorBanner>
                    {failureMessage(t, 'digitalTwins.unpinFailed', unpinM.error)}
                  </QueryErrorBanner>
                )}
                {(profile?.pinnedDocuments ?? []).length > 0 && (
                  <div className={styles.tagRow}>
                    {(profile?.pinnedDocuments ?? []).map(item => (
                      <div key={`${item.documentId}-${item.pinRole}`} className={styles.tag}>
                        <span>
                          {item.pinRole} #{item.documentId}
                        </span>
                        <button
                          type="button"
                          className={styles.secondaryBtn}
                          disabled={unpinM.isPending}
                          onClick={() => setUnpinTarget(item.documentId)}
                        >
                          {t('common.delete')}
                        </button>
                      </div>
                    ))}
                  </div>
                )}
              </section>
            </Card>
          </div>
        )}

        {activeTab === 'playground' && (
          <Card>
            <section className={styles.section}>
              <h2 className={styles.sectionTitle}>{t('digitalTwins.playgroundTitle')}</h2>
              <div className={styles.chatBox}>
                <label className={styles.field}>
                  <span className={styles.fieldLabel}>{t('digitalTwins.playgroundPrompt')}</span>
                  <textarea
                    className={styles.textarea}
                    value={question}
                    onChange={e => setQuestion(e.target.value)}
                    placeholder={t('digitalTwins.playgroundPlaceholder')}
                  />
                </label>
                <div className={styles.btnRow}>
                  <button
                    type="button"
                    className={styles.primaryBtn}
                    disabled={!question.trim() || chatM.isPending}
                    onClick={() => chatM.mutate()}
                  >
                    <Send size={16} aria-hidden="true" />
                    {chatM.isPending ? t('common.loading') : t('digitalTwins.playgroundSend')}
                  </button>
                </div>
                {chatM.isError && (
                  <QueryErrorBanner>
                    {failureMessage(t, 'digitalTwins.playgroundFailed', chatM.error)}
                  </QueryErrorBanner>
                )}
                {answer && <div className={styles.answerBox}>{answer}</div>}
              </div>
            </section>
          </Card>
        )}

        {activeTab === 'publish' && (
          <div className={styles.section}>
            <Card>
              <section className={styles.section}>
                <h2 className={styles.sectionTitle}>{t('digitalTwins.openaiPublishTitle')}</h2>
                <div className={styles.btnRow}>
                  <button
                    type="button"
                    className={styles.primaryBtn}
                    disabled={mintKeyM.isPending}
                    onClick={() => mintKeyM.mutate()}
                  >
                    <KeyRound size={16} aria-hidden="true" />
                    {mintKeyM.isPending ? t('common.loading') : t('digitalTwins.mintScopedKey')}
                  </button>
                  <button
                    type="button"
                    className={styles.secondaryBtn}
                    onClick={() =>
                      void handleCopy(buildOpenAiAdvisorSnippet(baseUrl, profileKey))
                    }
                  >
                    <Copy size={14} aria-hidden="true" />
                    {t('digitalTwins.copyOpenAi')}
                  </button>
                  <button
                    type="button"
                    className={styles.secondaryBtn}
                    onClick={() => void handleCopy(buildMcpMemorySnippet(baseUrl))}
                  >
                    <Copy size={14} aria-hidden="true" />
                    {t('digitalTwins.copyMcp')}
                  </button>
                </div>
                {mintKeyM.isError && (
                  <QueryErrorBanner>
                    {failureMessage(t, 'digitalTwins.mintKeyFailed', mintKeyM.error)}
                  </QueryErrorBanner>
                )}
                {issuedKey && (
                  <div className={styles.secretBanner}>
                    <strong>{t('digitalTwins.issuedKeyOnce')}</strong>
                    <pre className={styles.codeBlock}>{issuedKey}</pre>
                    <button
                      type="button"
                      className={styles.secondaryBtn}
                      onClick={() => void handleCopy(issuedKey)}
                    >
                      <Copy size={14} aria-hidden="true" />
                      {t('common.copy')}
                    </button>
                  </div>
                )}
                <pre className={styles.codeBlock}>
                  {buildOpenAiAdvisorSnippet(baseUrl, profileKey)}
                </pre>
              </section>
            </Card>

            <Card>
              <section className={styles.section}>
                <h2 className={styles.sectionTitle}>{t('digitalTwins.widgetPublishTitle')}</h2>
                {widgetsQ.isError && (
                  <QueryErrorBanner>{t('digitalTwins.widgetLoadFailed')}</QueryErrorBanner>
                )}
                <div className={styles.formGrid}>
                  <label className={styles.field}>
                    <span className={styles.fieldLabel}>{t('digitalTwins.widgetKey')}</span>
                    <input
                      className={styles.input}
                      value={widgetKey}
                      onChange={e => setWidgetKey(e.target.value)}
                    />
                  </label>
                  <label className={styles.field}>
                    <span className={styles.fieldLabel}>{t('digitalTwins.widgetTheme')}</span>
                    <select
                      className={styles.select}
                      value={widgetTheme}
                      onChange={e =>
                        setWidgetTheme(e.target.value as 'auto' | 'light' | 'dark')
                      }
                    >
                      <option value="auto">auto</option>
                      <option value="light">light</option>
                      <option value="dark">dark</option>
                    </select>
                  </label>
                </div>
                <label className={styles.field}>
                  <span className={styles.fieldLabel}>{t('digitalTwins.allowedOrigins')}</span>
                  <input
                    className={styles.input}
                    value={widgetOrigins}
                    onChange={e => setWidgetOrigins(e.target.value)}
                    placeholder="https://your-site.example"
                  />
                  {originError && <span className={styles.fieldHint}>{originError}</span>}
                </label>
                <div className={styles.btnRow}>
                  <button
                    type="button"
                    className={styles.primaryBtn}
                    disabled={createWidgetM.isPending}
                    onClick={() => createWidgetM.mutate()}
                  >
                    {createWidgetM.isPending
                      ? t('common.loading')
                      : t('digitalTwins.createWidget')}
                  </button>
                </div>
                {createWidgetM.isError && (
                  <QueryErrorBanner>
                    {failureMessage(t, 'digitalTwins.widgetCreateFailed', createWidgetM.error)}
                  </QueryErrorBanner>
                )}
                {myWidgets.map(widget => {
                  const snippet = buildEmbedWidgetSnippet(baseUrl, widget.widgetKey);
                  return (
                    <div key={widget.widgetKey} className={styles.section}>
                      <div className={styles.cardTop}>
                        <strong>{widget.widgetKey}</strong>
                        <button
                          type="button"
                          className={styles.secondaryBtn}
                          onClick={() => void handleCopy(snippet)}
                        >
                          <Copy size={14} aria-hidden="true" />
                          {t('digitalTwins.copySnippet')}
                        </button>
                      </div>
                      <pre className={styles.codeBlock}>{snippet}</pre>
                    </div>
                  );
                })}
              </section>
            </Card>
          </div>
        )}
      </div>
      <ConfirmDialog
        open={unpinTarget !== null}
        title={t('digitalTwins.unpinTitle')}
        description={t('digitalTwins.unpinConfirm', { id: unpinTarget ?? '' })}
        confirmLabel={t('common.delete')}
        cancelLabel={t('common.cancel')}
        danger
        pending={unpinM.isPending}
        onClose={() => setUnpinTarget(null)}
        onConfirm={() => {
          if (unpinTarget !== null) unpinM.mutate(unpinTarget);
        }}
      />
    </div>
  );
}
