package com.springairag.core.service;

import com.springairag.core.entity.PinRole;
import com.springairag.core.properties.RagAssistantProfileProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("ContextTokenBudgetPlanner Unit Tests")
class ContextTokenBudgetPlannerTest {

    @Test
    @DisplayName("Orders pinned items deterministically: GUARDRAIL -> PERSONA -> STATE -> EXAMPLE -> CUSTOM")
    void ordersPinnedItemsDeterministically() {
        ContextTokenBudgetPlanner planner = new ContextTokenBudgetPlanner(new RagAssistantProfileProperties());
        List<ContextTokenBudgetPlanner.PinnedItem> items = List.of(
                new ContextTokenBudgetPlanner.PinnedItem(5L, "custom", PinRole.CUSTOM, 0, "自定义补充", null),
                new ContextTokenBudgetPlanner.PinnedItem(4L, "examples", PinRole.EXAMPLE, 0, "问答示例", null),
                new ContextTokenBudgetPlanner.PinnedItem(1L, "guardrails", PinRole.GUARDRAIL, 0, "红线原则：绝不编造", null),
                new ContextTokenBudgetPlanner.PinnedItem(3L, "state", PinRole.STATE, 0, "2026 当前关注方向", null),
                new ContextTokenBudgetPlanner.PinnedItem(2L, "profile", PinRole.PERSONA, 0, "核心人格视角", null)
        );

        ContextTokenBudgetPlanner.PlanResult result = planner.plan("系统基础提示词", items, null);

        assertEquals(List.of(PinRole.GUARDRAIL, PinRole.PERSONA, PinRole.STATE, PinRole.EXAMPLE, PinRole.CUSTOM),
                result.sections().stream().map(ContextTokenBudgetPlanner.PlannedPinnedSection::role).toList());
        assertTrue(result.truncatedSections().isEmpty());
        assertTrue(result.reservedRetrievedChunksTokens() >= (int) Math.ceil(result.effectiveInputWindowTokens() * 0.40));
    }

    @Test
    @DisplayName("Trims EXAMPLE and CUSTOM under tight budget while preserving GUARDRAIL and >=40% retrieved floor")
    void trimsLowPriorityFirstAndNeverSilentlyDropsGuardrail() {
        ContextTokenBudgetPlanner planner = new ContextTokenBudgetPlanner(new RagAssistantProfileProperties());
        String hugeExample = "这是一个非常长的风格范例段落，用于模拟超长置顶文档占用大量上下文窗口。".repeat(300);
        String guardrail = "红线护栏：绝对不能泄露内部密钥，也不知道的内容必须拒答。";

        List<ContextTokenBudgetPlanner.PinnedItem> items = List.of(
                new ContextTokenBudgetPlanner.PinnedItem(1L, "guardrails.md", PinRole.GUARDRAIL, 0, guardrail, null),
                new ContextTokenBudgetPlanner.PinnedItem(2L, "examples.md", PinRole.EXAMPLE, 0, hugeExample, null)
        );

        // Tight 4096-token window (1024 reserved output -> 3072 effective input -> max pinned ~1075)
        ContextTokenBudgetPlanner.BudgetConfig tight = new ContextTokenBudgetPlanner.BudgetConfig(4096, 1024, 0.40, 0.35);
        ContextTokenBudgetPlanner.PlanResult result = planner.plan("Base prompt", items, tight);

        assertFalse(result.truncatedSections().isEmpty());
        assertTrue(result.assembledPinnedPrompt().contains(guardrail));
        assertTrue(result.pinnedTokens() <= (int) Math.floor(3072 * 0.35) + 50);
        assertEquals((int) Math.ceil(3072 * 0.40), result.reservedRetrievedChunksTokens());
    }

    @Test
    @DisplayName("Emits warning instead of silently dropping oversized GUARDRAIL")
    void warnsInsteadOfDroppingOversizedGuardrail() {
        ContextTokenBudgetPlanner planner = new ContextTokenBudgetPlanner(new RagAssistantProfileProperties());
        String hugeGuardrail = "极其严格的安全护栏条款。".repeat(600);
        ContextTokenBudgetPlanner.BudgetConfig tight = new ContextTokenBudgetPlanner.BudgetConfig(2048, 512, 0.40, 0.35);

        ContextTokenBudgetPlanner.PlanResult result = planner.plan("Base", List.of(
                new ContextTokenBudgetPlanner.PinnedItem(1L, "guardrails.md", PinRole.GUARDRAIL, 0, hugeGuardrail, null)
        ), tight);

        assertEquals(1, result.sections().size());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("guardrail_exceeds_pinned_budget")));
    }
}
