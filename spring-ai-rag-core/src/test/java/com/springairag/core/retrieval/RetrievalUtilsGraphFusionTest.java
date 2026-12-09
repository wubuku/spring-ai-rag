package com.springairag.core.retrieval;

import com.springairag.api.dto.RetrievalResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetrievalUtilsGraphFusionTest {

    @Test
    void zeroGraphWeightIsIdenticalToTwoChannelFusion() {
        List<RetrievalResult> vector = List.of(
                RetrievalUtils.createResult("10", "alpha", 0, 0.9),
                RetrievalUtils.createResult("20", "beta", 0, 0.7));
        List<RetrievalResult> fulltext = List.of(
                RetrievalUtils.createResult("20", "beta", 0, 0.8),
                RetrievalUtils.createResult("30", "gamma", 0, 0.6));
        List<RetrievalResult> graph = List.of(
                RetrievalUtils.createResult("40", "delta", 0, 1.0));

        List<RetrievalResult> twoChannel = RetrievalUtils.fuseResults(
                vector, fulltext, 5, 0.7f, 0.3f);
        List<RetrievalResult> threeChannelZero = RetrievalUtils.fuseResults(
                vector, fulltext, graph, 5, 0.7f, 0.3f, 0.0f);

        assertThat(threeChannelZero)
                .extracting(RetrievalResult::getDocumentId)
                .containsExactlyElementsOf(twoChannel.stream()
                        .map(RetrievalResult::getDocumentId)
                        .toList());
        for (int i = 0; i < twoChannel.size(); i++) {
            assertThat(threeChannelZero.get(i).getScore())
                    .isEqualTo(twoChannel.get(i).getScore());
        }
    }

    @Test
    void positiveGraphWeightBringsInMultiHopGraphOnlyCandidateAndBoostsOverlap() {
        List<RetrievalResult> vector = List.of(
                RetrievalUtils.createResult("10", "order-confirm", 0, 0.85));
        List<RetrievalResult> fulltext = List.of(
                RetrievalUtils.createResult("10", "order-confirm", 0, 0.80));
        List<RetrievalResult> graph = List.of(
                RetrievalUtils.createResult("20", "inventory-reserve", 0, 0.95),
                RetrievalUtils.createResult("10", "order-confirm", 0, 0.50));

        List<RetrievalResult> fused = RetrievalUtils.fuseResults(
                vector, fulltext, graph, 5, 0.5f, 0.3f, 0.2f);

        assertThat(fused)
                .extracting(RetrievalResult::getDocumentId)
                .containsExactly("10", "20");
        // doc 10 gets vector + fulltext + graph rank-2 contribution
        double expectedDoc10 = (61.0 * 0.5f / 61.0) + (61.0 * 0.3f / 61.0) + (61.0 * 0.2f / 62.0);
        assertThat(fused.get(0).getScore()).isCloseTo(expectedDoc10, org.assertj.core.data.Offset.offset(1e-6));
        // doc 20 gets graph rank-1 contribution
        assertThat(fused.get(1).getScore()).isCloseTo(0.2, org.assertj.core.data.Offset.offset(1e-6));
    }

    @Test
    void rejectsInvalidGraphWeight() {
        assertThatThrownBy(() -> RetrievalUtils.fuseResults(
                List.of(), List.of(), List.of(), 5, 0.5f, 0.5f, -0.1f))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetrievalUtils.fuseResults(
                List.of(), List.of(), List.of(), 5, 0.5f, 0.5f, 1.5f))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
