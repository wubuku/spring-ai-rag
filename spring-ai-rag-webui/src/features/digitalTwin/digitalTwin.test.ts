import { describe, expect, it } from 'vitest';
import {
  DIGITAL_TWIN_STARTER_PACKS,
  buildEmbedWidgetSnippet,
  buildMcpMemorySnippet,
  buildOpenAiAdvisorSnippet,
  isDigitalTwinStudioEnabled,
} from './starterPacks';

describe('Digital Twin Studio Starter Packs & Snippet Generators (WP9)', () => {
  it('defaults feature flag to disabled when neither env nor server capability enables it', () => {
    expect(isDigitalTwinStudioEnabled(undefined, undefined)).toBe(false);
    expect(isDigitalTwinStudioEnabled('false', false)).toBe(false);
    expect(isDigitalTwinStudioEnabled('true', false)).toBe(true);
    expect(isDigitalTwinStudioEnabled(undefined, true)).toBe(true);
  });

  it('enforces >= 40% retrieved chunks floor across all starter packs', () => {
    expect(DIGITAL_TWIN_STARTER_PACKS.length).toBe(3);
    for (const pack of DIGITAL_TWIN_STARTER_PACKS) {
      expect(pack.contextBudget.minRetrievedChunksRatio).toBeGreaterThanOrEqual(0.4);
      expect(pack.recommendedPinnedRoles[0]).toBe('GUARDRAIL');
    }
  });

  it('generates clean OpenAI, MCP, and Embed Widget snippets without trailing slash bugs', () => {
    const base = '/rag-gateway/';
    const oai = JSON.parse(buildOpenAiAdvisorSnippet(base, 'twin-ludi'));
    expect(oai.base_url).toBe('/rag-gateway/v1');
    expect(oai.model).toBe('twin-ludi');

    const mcp = JSON.parse(buildMcpMemorySnippet(base));
    expect(mcp.mcpServers['spring-ai-rag'].url).toBe('/rag-gateway/mcp');

    const embed = buildEmbedWidgetSnippet(base, 'wgt-ludi');
    expect(embed).toContain('data-widget-key="wgt-ludi"');
    expect(embed).toContain('/rag-gateway/webui/widget.js');
  });
});
