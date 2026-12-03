import { apiClient } from './client';

export interface TenantQuotaWindow {
  reservedTokens: number;
  settledTokens: number;
}

export interface TenantQuotaSelfService {
  tenantId: string;
  enabled: boolean;
  dailyTokenLimit: number | null;
  monthlyTokenLimit: number | null;
  day: TenantQuotaWindow | null;
  month: TenantQuotaWindow | null;
}

export const quotaApi = {
  current: () =>
    apiClient.get<TenantQuotaSelfService>('/tenant/quota'),
};
