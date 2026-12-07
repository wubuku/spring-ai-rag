export interface DigitalTwinStarterPack {
  id: 'expert-advisor' | 'product-consultant' | 'architecture-reviewer';
  defaultChatMode: 'KNOWLEDGE' | 'AGENT';
  attributionGuardEnabled: boolean;
  exposeAsOpenAiModel: boolean;
  contextBudget: {
    modelContextWindowTokens: number;
    reservedOutputTokens: number;
    minRetrievedChunksRatio: number;
    maxPinnedRatio: number;
  };
  recommendedPinnedRoles: Array<'GUARDRAIL' | 'PERSONA' | 'STATE' | 'EXAMPLE'>;
}

export const DIGITAL_TWIN_STARTER_PACKS: readonly DigitalTwinStarterPack[] = [
  {
    id: 'expert-advisor',
    defaultChatMode: 'KNOWLEDGE',
    attributionGuardEnabled: true,
    exposeAsOpenAiModel: true,
    contextBudget: {
      modelContextWindowTokens: 32768,
      reservedOutputTokens: 4096,
      minRetrievedChunksRatio: 0.4,
      maxPinnedRatio: 0.35,
    },
    recommendedPinnedRoles: ['GUARDRAIL', 'PERSONA', 'STATE', 'EXAMPLE'],
  },
  {
    id: 'product-consultant',
    defaultChatMode: 'KNOWLEDGE',
    attributionGuardEnabled: false,
    exposeAsOpenAiModel: true,
    contextBudget: {
      modelContextWindowTokens: 32768,
      reservedOutputTokens: 4096,
      minRetrievedChunksRatio: 0.5,
      maxPinnedRatio: 0.25,
    },
    recommendedPinnedRoles: ['GUARDRAIL', 'PERSONA', 'EXAMPLE'],
  },
  {
    id: 'architecture-reviewer',
    defaultChatMode: 'KNOWLEDGE',
    attributionGuardEnabled: true,
    exposeAsOpenAiModel: true,
    contextBudget: {
      modelContextWindowTokens: 65536,
      reservedOutputTokens: 8192,
      minRetrievedChunksRatio: 0.45,
      maxPinnedRatio: 0.3,
    },
    recommendedPinnedRoles: ['GUARDRAIL', 'PERSONA', 'STATE', 'EXAMPLE'],
  },
] as const;

export function buildOpenAiAdvisorSnippet(baseUrl: string, profileKey: string): string {
  const cleanBase = baseUrl.replace(/\/+$/, '');
  return JSON.stringify(
    {
      base_url: `${cleanBase}/v1`,
      model: profileKey,
      api_key: '<YOUR_SCOPED_RAG_API_KEY>',
    },
    null,
    2,
  );
}

export function buildMcpMemorySnippet(baseUrl: string): string {
  const cleanBase = baseUrl.replace(/\/+$/, '');
  return JSON.stringify(
    {
      mcpServers: {
        'spring-ai-rag': {
          url: `${cleanBase}/mcp`,
          headers: {
            'X-API-Key': '<YOUR_SCOPED_RAG_API_KEY>',
          },
        },
      },
    },
    null,
    2,
  );
}

export function buildEmbedWidgetSnippet(baseUrl: string, widgetKey: string): string {
  const cleanBase = baseUrl.replace(/\/+$/, '');
  return `<script src="${cleanBase}/webui/widget.js" data-widget-key="${widgetKey}" data-api-base="${cleanBase}" defer></script>`;
}

export function isDigitalTwinStudioEnabled(
  envFlag: string | undefined,
  serverCapability?: boolean,
): boolean {
  return envFlag === 'true' || serverCapability === true;
}
