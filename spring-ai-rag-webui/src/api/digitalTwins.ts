import { apiClient } from './client';

export interface ContextBudgetConfig {
  modelContextWindowTokens: number;
  reservedOutputTokens: number;
  minRetrievedChunksRatio: number;
  maxPinnedRatio: number;
}

export interface PinnedDocumentItem {
  id?: number;
  documentId: number;
  pinRole: 'GUARDRAIL' | 'PERSONA' | 'STATE' | 'EXAMPLE' | 'CUSTOM';
  sortOrder: number;
  enabled: boolean;
}

export interface AssistantProfileItem {
  id: number;
  profileKey: string;
  displayName: string;
  description?: string;
  systemPrompt: string;
  defaultCollectionKeys: string[];
  defaultChatMode: string;
  attributionGuardEnabled: boolean;
  exposeAsOpenAiModel: boolean;
  enabled: boolean;
  contextBudget?: ContextBudgetConfig;
  pinnedDocuments?: PinnedDocumentItem[];
}

export interface AssistantProfilePayload {
  profileKey: string;
  displayName: string;
  description?: string;
  systemPrompt: string;
  defaultCollectionKeys: string[];
  defaultChatMode: string;
  attributionGuardEnabled: boolean;
  exposeAsOpenAiModel: boolean;
  enabled: boolean;
  contextBudget?: ContextBudgetConfig;
}

export interface EmbedWidgetItem {
  id: number;
  widgetKey: string;
  assistantProfileId: number;
  displayName: string;
  allowedOrigins: string[];
  welcomeMessage?: string;
  disclaimerText?: string;
  showCitations: boolean;
  rateLimitPerMinute: number;
  dailyTokenQuota: number;
  visibilityFilter?: string;
  enabled: boolean;
  theme?: { mode?: 'auto' | 'light' | 'dark'; primaryColor?: string };
}

export interface EmbedWidgetPayload {
  widgetKey: string;
  assistantProfileId: number;
  displayName: string;
  allowedOrigins: string[];
  welcomeMessage?: string;
  disclaimerText?: string;
  showCitations: boolean;
  rateLimitPerMinute: number;
  dailyTokenQuota: number;
  visibilityFilter?: string;
  enabled: boolean;
  theme?: { mode?: 'auto' | 'light' | 'dark' };
}

export interface ImportJobItem {
  jobUuid: string;
  status: string;
  fileName?: string;
  collectionKey?: string;
  errorMessage?: string;
  documentId?: number;
}

export const digitalTwinsApi = {
  listProfiles: () => apiClient.get<AssistantProfileItem[]>('/assistant-profiles'),
  getProfile: (profileKey: string) =>
    apiClient.get<AssistantProfileItem>(`/assistant-profiles/${encodeURIComponent(profileKey)}`),
  createProfile: (payload: AssistantProfilePayload) =>
    apiClient.post<AssistantProfileItem>('/assistant-profiles', payload),
  updateProfile: (profileKey: string, payload: AssistantProfilePayload) =>
    apiClient.put<AssistantProfileItem>(
      `/assistant-profiles/${encodeURIComponent(profileKey)}`,
      payload,
    ),
  deleteProfile: (profileKey: string) =>
    apiClient.delete(`/assistant-profiles/${encodeURIComponent(profileKey)}`),

  pinDocument: (
    profileKey: string,
    payload: { documentId: number; pinRole: PinnedDocumentItem['pinRole']; sortOrder: number; enabled: boolean },
  ) =>
    apiClient.post(
      `/assistant-profiles/${encodeURIComponent(profileKey)}/pinned-documents`,
      payload,
    ),
  unpinDocument: (profileKey: string, documentId: number) =>
    apiClient.delete(
      `/assistant-profiles/${encodeURIComponent(profileKey)}/pinned-documents/${documentId}`,
    ),

  uploadImportJob: (collectionKey: string, file: File) => {
    const form = new FormData();
    form.append('collectionKey', collectionKey);
    form.append('file', file);
    form.append('converterStrategy', 'AUTO');
    return apiClient.post<ImportJobItem>('/documents/import-jobs', form);
  },
  getImportJob: (jobUuid: string) =>
    apiClient.get<ImportJobItem>(`/documents/import-jobs/${encodeURIComponent(jobUuid)}`),

  listWidgets: () => apiClient.get<EmbedWidgetItem[]>('/embed-widgets'),
  createWidget: (payload: EmbedWidgetPayload) =>
    apiClient.post<EmbedWidgetItem>('/embed-widgets', payload),
  deleteWidget: (widgetKey: string) =>
    apiClient.delete(`/embed-widgets/${encodeURIComponent(widgetKey)}`),
};
