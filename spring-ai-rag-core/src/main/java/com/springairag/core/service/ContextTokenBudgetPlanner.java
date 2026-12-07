package com.springairag.core.service;

import com.springairag.core.entity.PinRole;
import com.springairag.core.properties.RagAssistantProfileProperties;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 分项 Token 预算治理规划器（WP2）。
 *
 * <p>将有效输入窗口拆分为：System + Pinned Budget、Retrieved Chunks 保底预算、History 预算。
 * 强制保障 Retrieved Chunks 最低占比（默认 >= 40%）；当 Pinned 内容超限时按优先级逆序裁剪
 * （CUSTOM -> EXAMPLE -> STATE -> PERSONA），GUARDRAIL 永不静默丢弃。</p>
 */
public final class ContextTokenBudgetPlanner {

    private final RagAssistantProfileProperties defaults;

    public ContextTokenBudgetPlanner(RagAssistantProfileProperties defaults) {
        this.defaults = defaults != null ? defaults : new RagAssistantProfileProperties();
    }

    public record PinnedItem(
            Long documentId,
            String title,
            PinRole role,
            int sortOrder,
            String content,
            Integer maxTokensOverride) {
    }

    public record BudgetConfig(
            int modelContextWindowTokens,
            int reservedOutputTokens,
            double minRetrievedChunksRatio,
            double maxPinnedRatio) {
    }

    public record PlannedPinnedSection(
            Long documentId,
            String title,
            PinRole role,
            String content,
            int estimatedTokens,
            boolean truncated) {
    }

    public record PlanResult(
            String assembledPinnedPrompt,
            List<PlannedPinnedSection> sections,
            int effectiveInputWindowTokens,
            int systemPromptTokens,
            int pinnedTokens,
            int reservedRetrievedChunksTokens,
            int remainingHistoryTokens,
            List<String> truncatedSections,
            List<String> warnings) {

        public Map<String, Object> diagnostics() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("effectiveInputWindowTokens", effectiveInputWindowTokens);
            map.put("systemPromptTokens", systemPromptTokens);
            map.put("pinnedTokens", pinnedTokens);
            map.put("reservedRetrievedChunksTokens", reservedRetrievedChunksTokens);
            map.put("remainingHistoryTokens", remainingHistoryTokens);
            map.put("pinnedDocumentCount", sections.size());
            map.put("truncatedSections", truncatedSections);
            map.put("warnings", warnings);
            return Map.copyOf(map);
        }
    }

    public BudgetConfig defaultConfig() {
        return new BudgetConfig(
                defaults.getDefaultModelContextWindowTokens(),
                defaults.getDefaultReservedOutputTokens(),
                defaults.getMinRetrievedChunksBudgetRatio(),
                defaults.getMaxPinnedBudgetRatio());
    }

    public PlanResult plan(String baseSystemPrompt, List<PinnedItem> rawItems, BudgetConfig configOverride) {
        BudgetConfig cfg = configOverride != null ? configOverride : defaultConfig();
        int effectiveInput = Math.max(512, cfg.modelContextWindowTokens() - cfg.reservedOutputTokens());
        int systemTokens = estimateTokens(baseSystemPrompt);
        int minRetrievedFloor = (int) Math.ceil(effectiveInput * cfg.minRetrievedChunksRatio());
        int maxPinnedByRatio = (int) Math.floor(effectiveInput * cfg.maxPinnedRatio());
        int maxPinnedByFloor = Math.max(0, effectiveInput - minRetrievedFloor - systemTokens);
        int pinnedBudget = Math.min(maxPinnedByRatio, maxPinnedByFloor);

        List<String> warnings = new ArrayList<>();
        Set<String> truncatedSections = new LinkedHashSet<>();

        if (rawItems == null || rawItems.isEmpty()) {
            int remainingHistory = Math.max(0, effectiveInput - systemTokens - minRetrievedFloor);
            return new PlanResult("", List.of(), effectiveInput, systemTokens, 0,
                    minRetrievedFloor, remainingHistory, List.of(), List.of());
        }

        // 确定性排序：GUARDRAIL -> PERSONA -> STATE -> EXAMPLE -> CUSTOM，同角色按 sortOrder、documentId
        List<PinnedItem> ordered = rawItems.stream()
                .filter(i -> i != null && i.content() != null && !i.content().isBlank())
                .sorted(Comparator
                        .comparingInt((PinnedItem i) -> i.role().assemblyPriority())
                        .thenComparingInt(PinnedItem::sortOrder)
                        .thenComparing(i -> i.documentId() == null ? 0L : i.documentId()))
                .toList();

        // 先按单文档 maxTokensOverride 做局部裁剪
        List<WorkingSection> working = new ArrayList<>();
        for (PinnedItem item : ordered) {
            String text = item.content().strip();
            int tokens = estimateTokens(text);
            boolean truncated = false;
            if (item.maxTokensOverride() != null && tokens > item.maxTokensOverride()) {
                if (item.role() == PinRole.GUARDRAIL) {
                    warnings.add("guardrail_exceeds_override:" + item.title());
                } else {
                    text = truncateToTokens(text, item.maxTokensOverride());
                    tokens = estimateTokens(text);
                    truncated = true;
                    truncatedSections.add(item.role().name() + ":" + item.title());
                }
            }
            working.add(new WorkingSection(item.documentId(), item.title(), item.role(), text, tokens, truncated));
        }

        // 若总量超出 pinnedBudget，按逆序（CUSTOM -> EXAMPLE -> STATE -> PERSONA）裁剪或丢弃，绝不静默丢弃 GUARDRAIL
        int totalPinned = working.stream().mapToInt(s -> s.tokens).sum();
        if (totalPinned > pinnedBudget) {
            List<PinRole> trimOrder = List.of(PinRole.CUSTOM, PinRole.EXAMPLE, PinRole.STATE, PinRole.PERSONA);
            for (PinRole role : trimOrder) {
                if (totalPinned <= pinnedBudget) break;
                for (int i = working.size() - 1; i >= 0 && totalPinned > pinnedBudget; i--) {
                    WorkingSection sec = working.get(i);
                    if (sec.role != role) continue;
                    int overflow = totalPinned - pinnedBudget;
                    if (sec.tokens <= overflow) {
                        totalPinned -= sec.tokens;
                        working.remove(i);
                        truncatedSections.add(sec.role.name() + ":" + sec.title + "(dropped)");
                    } else {
                        int targetTokens = Math.max(32, sec.tokens - overflow);
                        sec.content = truncateToTokens(sec.content, targetTokens);
                        int newTokens = estimateTokens(sec.content);
                        totalPinned -= (sec.tokens - newTokens);
                        sec.tokens = newTokens;
                        sec.truncated = true;
                        truncatedSections.add(sec.role.name() + ":" + sec.title);
                    }
                }
            }
            if (totalPinned > pinnedBudget) {
                warnings.add("guardrail_exceeds_pinned_budget:kept_without_silent_drop");
            }
        }

        int guardrailTokens = working.stream()
                .filter(s -> s.role == PinRole.GUARDRAIL)
                .mapToInt(s -> s.tokens)
                .sum();
        if (guardrailTokens > defaults.getGuardrailWarningTokens()) {
            warnings.add("guardrail_tokens_high:" + guardrailTokens);
        }

        StringBuilder prompt = new StringBuilder();
        List<PlannedPinnedSection> finalSections = new ArrayList<>();
        for (WorkingSection sec : working) {
            finalSections.add(new PlannedPinnedSection(
                    sec.documentId, sec.title, sec.role, sec.content, sec.tokens, sec.truncated));
            if (!prompt.isEmpty()) prompt.append("\n\n");
            prompt.append("[PINNED:").append(sec.role.name()).append(" | ").append(sec.title).append("]\n")
                    .append(sec.content);
        }

        int remainingHistory = Math.max(0, effectiveInput - systemTokens - totalPinned - minRetrievedFloor);
        return new PlanResult(
                prompt.toString(),
                List.copyOf(finalSections),
                effectiveInput,
                systemTokens,
                totalPinned,
                minRetrievedFloor,
                remainingHistory,
                List.copyOf(truncatedSections),
                List.copyOf(warnings));
    }

    /**
     * 轻量保守 Token 估算：中文按 ~1.5 字符/token，ASCII 按 ~4 字符/token（偏保守防超窗）。
     */
    public static int estimateTokens(String text) {
        if (text == null || text.isBlank()) return 0;
        int cjk = 0;
        int ascii = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                cjk++;
            } else {
                ascii++;
            }
        }
        return (int) Math.ceil(cjk / 1.5 + ascii / 4.0);
    }

    private static String truncateToTokens(String text, int maxTokens) {
        if (maxTokens <= 0) return "";
        int current = estimateTokens(text);
        if (current <= maxTokens) return text;
        double ratio = (double) maxTokens / Math.max(1, current);
        int cut = Math.max(16, (int) Math.floor(text.length() * ratio * 0.9));
        cut = Math.min(cut, text.length());
        return text.substring(0, cut).stripTrailing() + "\n...[truncated by context budget]";
    }

    private static final class WorkingSection {
        final Long documentId;
        final String title;
        final PinRole role;
        String content;
        int tokens;
        boolean truncated;

        WorkingSection(Long documentId, String title, PinRole role, String content, int tokens, boolean truncated) {
            this.documentId = documentId;
            this.title = title;
            this.role = role;
            this.content = content;
            this.tokens = tokens;
            this.truncated = truncated;
        }
    }
}
