package com.springairag.core.kg;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WP0 可行性探针（纯测试，不修改任何生产代码）：
 *
 * <p>基于自包含 DDDML 多聚合夹具（{@code testdata/dddml-kg-probe/commerce-dddml.yaml}）与
 * 18 条跨聚合/跨事件/Saga/消歧问句（{@code queries-v1.json}），验证：
 * <ol>
 *   <li>仅使用 YAML 中与 JSON 等价的基本数据子集 + SnakeYAML {@code LoaderOptions} 安全防线；</li>
 *   <li>0 LLM 成本的两层语义单元拆解与确定性图谱投射（含 {@code TRIGGERS_METHOD} 因果桥接边）；</li>
 *   <li>1–2 跳有界邻接表展开（{@code maxHops=2, degreeCap=50, maxNodes=200}）接入三通道 RRF 后，
 *       相对纯向量+全文双通道基线的 Recall@K 与 MRR 提升；</li>
 *   <li>ACL 文档可见性下推（别名种子匹配与每跳边展开均阻断不可见文档泄漏）与零权重字节级等价。</li>
 * </ol>
 */
class DddmlKgFeasibilityProbeTest {

    private static final String DDDML_FIXTURE = "/testdata/dddml-kg-probe/commerce-dddml.yaml";
    private static final String QUERIES_FIXTURE = "/testdata/dddml-kg-probe/queries-v1.json";
    private static final int DIMENSIONS = 512;
    private static final double RRF_K = 60.0;
    private static final int MAX_HOPS = 2;
    private static final int DEGREE_CAP = 50;
    private static final int MAX_NODES = 200;

    private static ProbeSpec probeSpec;
    private static ProbeGraph graph;

    @BeforeAll
    static void setUpProbe() throws Exception {
        probeSpec = ProbeSpec.load();
        String yamlText = readResource(DDDML_FIXTURE);
        Map<String, Object> parsed = parseSafeJsonSubsetYaml(yamlText);
        graph = buildUnitsAndGraph(parsed);
    }

    @Test
    @DisplayName("WP0 退出门槛：1–2 跳确定性图展开相对向量+全文基线带来可判定 Recall@K 提升")
    void graphExpansionImprovesCrossAggregateRecallOverBaseline() {
        Set<String> allVisibleDocs = graph.units().keySet();

        EvalMetrics baseline = evaluate(probeSpec, allVisibleDocs, 0.0);
        EvalMetrics withGraph = evaluate(probeSpec, allVisibleDocs, 0.85);

        double recallLift = withGraph.recallAtK() - baseline.recallAtK();
        double mrrLift = withGraph.mrr() - baseline.mrr();

        System.out.printf(Locale.ROOT,
                "[dddml-kg-wp0-probe] queries=%d units=%d entities=%d edges=%d%n",
                probeSpec.queries().size(),
                graph.units().size(),
                graph.entities().size(),
                graph.edges().size());
        System.out.printf(Locale.ROOT,
                "[dddml-kg-wp0-probe] baseline Recall@%d=%.4f MRR=%.4f | graph Recall@%d=%.4f MRR=%.4f | deltaRecall=+%.4f deltaMRR=+%.4f%n",
                probeSpec.recallK(), baseline.recallAtK(), baseline.mrr(),
                probeSpec.recallK(), withGraph.recallAtK(), withGraph.mrr(),
                recallLift, mrrLift);

        assertTrue(recallLift >= probeSpec.minRecallLift(),
                () -> String.format(Locale.ROOT,
                        "WP0 Recall@%d lift %.4f < min threshold %.4f (baseline=%.4f, graph=%.4f)",
                        probeSpec.recallK(), recallLift, probeSpec.minRecallLift(),
                        baseline.recallAtK(), withGraph.recallAtK()));
        assertTrue(withGraph.mrr() > baseline.mrr(),
                () -> String.format(Locale.ROOT,
                        "Expected MRR lift with graph channel (baseline=%.4f, graph=%.4f)",
                        baseline.mrr(), withGraph.mrr()));
    }

    @Test
    @DisplayName("零回归契约：graphWeight=0.0 时三通道 RRF 与双通道基线排序与分数完全一致")
    void zeroGraphWeightIsIdenticalToBaseline() {
        Set<String> allVisibleDocs = graph.units().keySet();
        for (ProbeQuery query : probeSpec.queries()) {
            List<ScoredUnit> baseline = retrieveTwoChannelBaseline(query.query(), allVisibleDocs, 10);
            List<ScoredUnit> zeroGraph = retrieveThreeChannel(query.query(), allVisibleDocs, 10, 0.0);
            assertEquals(baseline, zeroGraph,
                    () -> "graphWeight=0.0 diverged from baseline on query " + query.id());
        }
    }

    @Test
    @DisplayName("ACL 下推安全边界：不可见文档的实体、别名种子与 1–2 跳证据绝不泄漏")
    void invisibleDocumentNeverLeaksViaAliasOrGraphHops() {
        String hiddenUnitId = "dddml:CommerceFulfillment:Method:RefundOrder.ExecuteRefund";
        String hiddenAggregateId = "dddml:CommerceFulfillment:Aggregate:RefundOrder";
        Set<String> restrictedDocs = new LinkedHashSet<>(graph.units().keySet());
        restrictedDocs.remove(hiddenUnitId);
        restrictedDocs.remove(hiddenAggregateId);

        // 查询直接命中上游 CancelOrder 与隐藏聚合的别名“退款单”
        List<ScoredUnit> results = retrieveThreeChannel(
                "CancelOrder 退款单 ExecuteRefund 链路", restrictedDocs, 10, 0.65);

        assertFalse(results.isEmpty(), "visible units should still be returned");
        for (ScoredUnit item : results) {
            assertFalse(item.unitId().equals(hiddenUnitId) || item.unitId().equals(hiddenAggregateId),
                    () -> "ACL leak detected: invisible unit returned: " + item.unitId());
        }
    }

    @Test
    @DisplayName("YAML 安全防线：拒绝 Billion Laughs 锚点别名炸弹")
    void yamlAliasBombIsRejected() {
        String billionLaughs = """
                a: &a ["lol", "lol", "lol", "lol", "lol"]
                b: &b [*a, *a, *a, *a, *a]
                c: &c [*b, *b, *b, *b, *b]
                """;
        assertThrows(YAMLException.class, () -> parseSafeJsonSubsetYaml(billionLaughs));
    }

    // ─── YAML 安全解析（JSON 基本数据子集）──────────────────────────

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseSafeJsonSubsetYaml(String yamlText) {
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(512 * 1024);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(32);
        options.setAllowDuplicateKeys(false);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        Object loaded = yaml.load(yamlText);
        if (!(loaded instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("DDDML root must be a YAML/JSON object");
        }
        return (Map<String, Object>) map;
    }

    // ─── 两层语义单元拆解 + 确定性图谱投射（0 LLM）──────────────────

    @SuppressWarnings("unchecked")
    private static ProbeGraph buildUnitsAndGraph(Map<String, Object> root) {
        String bc = stringValue(root.get("boundedContext"));
        Map<String, SemanticUnit> units = new LinkedHashMap<>();
        Map<String, KgEntity> entities = new LinkedHashMap<>();
        Map<String, Set<String>> aliasToEntityIds = new HashMap<>();
        List<KgEdge> edges = new ArrayList<>();
        Map<String, Set<String>> unitMentions = new HashMap<>();

        String bcEntityId = "BC:" + bc;
        entities.put(bcEntityId, new KgEntity(bcEntityId, "BOUNDED_CONTEXT", bc));

        Map<String, Object> aggregates = asMap(root.get("aggregates"));
        Map<String, List<String>> eventEmitters = new HashMap<>();
        Map<String, List<String>> eventConsumers = new HashMap<>();

        for (Map.Entry<String, Object> aggEntry : aggregates.entrySet()) {
            String aggName = aggEntry.getKey();
            Map<String, Object> aggMap = asMap(aggEntry.getValue());
            String desc = stringValue(aggMap.get("description"));
            List<String> aliases = stringList(aggMap.get("aliases"));
            List<String> doNotConfuseWith = stringList(aggMap.get("doNotConfuseWith"));
            List<String> referencesAggregates = stringList(aggMap.get("referencesAggregates"));

            String aggUnitId = "dddml:" + bc + ":Aggregate:" + aggName;
            String aggEntityId = "AGG:" + aggName;
            entities.put(aggEntityId, new KgEntity(aggEntityId, "AGGREGATE", aggName));
            registerAlias(aliasToEntityIds, aggName, aggEntityId);
            for (String alias : aliases) {
                registerAlias(aliasToEntityIds, alias, aggEntityId);
            }

            // 注意：语义卡片只包含自身定义与别名，不人为塞入下游多跳消费者名称
            String aggCard = "聚合 " + aggName + "（" + String.join(" / ", aliases) + "）：" + desc;
            units.put(aggUnitId, new SemanticUnit(aggUnitId, "Aggregate", aggName, aggCard));
            unitMentions.computeIfAbsent(aggUnitId, k -> new LinkedHashSet<>()).add(aggEntityId);

            edges.add(new KgEdge(aggEntityId, "BELONGS_TO_CONTEXT", bcEntityId, aggUnitId));
            for (String refAgg : referencesAggregates) {
                String targetId = "AGG:" + refAgg;
                entities.putIfAbsent(targetId, new KgEntity(targetId, "AGGREGATE", refAgg));
                edges.add(new KgEdge(aggEntityId, "REFERENCES_AGGREGATE", targetId, aggUnitId));
            }
            for (String otherAgg : doNotConfuseWith) {
                String targetId = "AGG:" + otherAgg;
                entities.putIfAbsent(targetId, new KgEntity(targetId, "AGGREGATE", otherAgg));
                String targetUnitId = "dddml:" + bc + ":Aggregate:" + otherAgg;
                // 对称负约束边，证据指向目标聚合卡片，便于消歧召回
                edges.add(new KgEdge(aggEntityId, "DO_NOT_CONFUSE_WITH", targetId, targetUnitId));
                edges.add(new KgEdge(targetId, "DO_NOT_CONFUSE_WITH", aggEntityId, aggUnitId));
            }

            Map<String, Object> methods = asMap(aggMap.get("methods"));
            for (Map.Entry<String, Object> methodEntry : methods.entrySet()) {
                String methodName = methodEntry.getKey();
                String qualifiedMethod = aggName + "." + methodName;
                Map<String, Object> methodMap = asMap(methodEntry.getValue());
                String methodDesc = stringValue(methodMap.get("description"));
                List<String> emits = stringList(methodMap.get("emitsEvents"));
                List<String> consumes = stringList(methodMap.get("consumedEvents"));

                String methodUnitId = "dddml:" + bc + ":Method:" + qualifiedMethod;
                String methodEntityId = "METHOD:" + qualifiedMethod;
                entities.put(methodEntityId, new KgEntity(methodEntityId, "METHOD", qualifiedMethod));
                registerAlias(aliasToEntityIds, methodName, methodEntityId);
                registerAlias(aliasToEntityIds, qualifiedMethod, methodEntityId);

                String methodCard = "方法 " + qualifiedMethod + "（所属聚合 " + aggName + "）：" + methodDesc;
                units.put(methodUnitId, new SemanticUnit(methodUnitId, "Method", qualifiedMethod, methodCard));
                unitMentions.computeIfAbsent(methodUnitId, k -> new LinkedHashSet<>()).add(methodEntityId);
                unitMentions.get(methodUnitId).add(aggEntityId);

                edges.add(new KgEdge(aggEntityId, "HAS_METHOD", methodEntityId, methodUnitId));

                for (String eventName : emits) {
                    String eventEntityId = "EVENT:" + eventName;
                    entities.putIfAbsent(eventEntityId, new KgEntity(eventEntityId, "DOMAIN_EVENT", eventName));
                    registerAlias(aliasToEntityIds, eventName, eventEntityId);
                    edges.add(new KgEdge(methodEntityId, "EMITS_EVENT", eventEntityId, methodUnitId));
                    eventEmitters.computeIfAbsent(eventName, k -> new ArrayList<>()).add(methodEntityId);
                }
                for (String eventName : consumes) {
                    String eventEntityId = "EVENT:" + eventName;
                    entities.putIfAbsent(eventEntityId, new KgEntity(eventEntityId, "DOMAIN_EVENT", eventName));
                    registerAlias(aliasToEntityIds, eventName, eventEntityId);
                    edges.add(new KgEdge(eventEntityId, "CONSUMED_BY", methodEntityId, methodUnitId));
                    eventConsumers.computeIfAbsent(eventName, k -> new ArrayList<>()).add(methodEntityId);
                }
            }
        }

        // 确定性推导因果桥接边 TRIGGERS_METHOD（由 EMITS_EVENT ∘ CONSUMED_BY 生成，0 LLM），
        // 使 maxHops=2 即可覆盖完整 2 跳跨聚合因果链路
        for (Map.Entry<String, List<String>> entry : eventEmitters.entrySet()) {
            String eventName = entry.getKey();
            List<String> consumers = eventConsumers.getOrDefault(eventName, List.of());
            for (String emitterMethodId : entry.getValue()) {
                for (String consumerMethodId : consumers) {
                    String consumerQualified = consumerMethodId.substring("METHOD:".length());
                    String consumerUnitId = "dddml:" + bc + ":Method:" + consumerQualified;
                    edges.add(new KgEdge(emitterMethodId, "TRIGGERS_METHOD", consumerMethodId, consumerUnitId));
                }
            }
        }

        // Saga 编排投影
        Map<String, Object> sagas = asMap(root.get("sagas"));
        for (Map.Entry<String, Object> sagaEntry : sagas.entrySet()) {
            String sagaName = sagaEntry.getKey();
            Map<String, Object> sagaMap = asMap(sagaEntry.getValue());
            String sagaEntityId = "SAGA:" + sagaName;
            entities.put(sagaEntityId, new KgEntity(sagaEntityId, "SAGA", sagaName));
            registerAlias(aliasToEntityIds, sagaName, sagaEntityId);

            String sagaUnitId = "dddml:" + bc + ":Saga:" + sagaName;
            units.put(sagaUnitId, new SemanticUnit(sagaUnitId, "Saga", sagaName,
                    "编排 " + sagaName + "：" + stringValue(sagaMap.get("description"))));
            unitMentions.computeIfAbsent(sagaUnitId, k -> new LinkedHashSet<>()).add(sagaEntityId);

            List<Map<String, Object>> steps = (List<Map<String, Object>>) sagaMap.getOrDefault("steps", List.of());
            for (Map<String, Object> step : steps) {
                String stepName = stringValue(step.get("name"));
                String targetMethod = stringValue(step.get("targetMethod"));
                String compensatesWith = stringValue(step.get("compensatesWith"));
                String qualifiedStep = sagaName + "." + stepName;
                String stepUnitId = "dddml:" + bc + ":SagaStep:" + qualifiedStep;
                String stepEntityId = "SAGA_STEP:" + qualifiedStep;

                entities.put(stepEntityId, new KgEntity(stepEntityId, "SAGA_STEP", qualifiedStep));
                registerAlias(aliasToEntityIds, stepName, stepEntityId);
                String stepCard = "补偿步骤 " + qualifiedStep + "，调用 " + targetMethod + "，补偿来源 " + compensatesWith;
                units.put(stepUnitId, new SemanticUnit(stepUnitId, "SagaStep", qualifiedStep, stepCard));
                unitMentions.computeIfAbsent(stepUnitId, k -> new LinkedHashSet<>()).add(stepEntityId);

                edges.add(new KgEdge(sagaEntityId, "ORCHESTRATES_STEP", stepEntityId, stepUnitId));
                edges.add(new KgEdge(stepEntityId, "COMPENSATES_WITH", "METHOD:" + compensatesWith, stepUnitId));
            }
        }

        // 建立按源节点分桶的邻接表（模拟 PG 复合部分 B-Tree 索引）
        Map<String, List<KgEdge>> outgoing = new HashMap<>();
        for (KgEdge edge : edges) {
            outgoing.computeIfAbsent(edge.subjectEntityId(), k -> new ArrayList<>()).add(edge);
        }

        return new ProbeGraph(
                Map.copyOf(units),
                Map.copyOf(entities),
                aliasToEntityIds,
                List.copyOf(edges),
                outgoing,
                unitMentions);
    }

    // ─── 检索基线（双通道）与三通道 RRF 融合 ────────────────────────

    private static EvalMetrics evaluate(ProbeSpec spec, Set<String> visibleDocs, double graphWeight) {
        double totalRecall = 0.0;
        double totalMrr = 0.0;
        for (ProbeQuery query : spec.queries()) {
            List<ScoredUnit> ranked = graphWeight == 0.0
                    ? retrieveTwoChannelBaseline(query.query(), visibleDocs, spec.recallK())
                    : retrieveThreeChannel(query.query(), visibleDocs, spec.recallK(), graphWeight);
            Set<String> expected = Set.copyOf(query.expectedUnitIds());
            int hits = 0;
            int firstRank = 0;
            for (int i = 0; i < ranked.size(); i++) {
                if (expected.contains(ranked.get(i).unitId())) {
                    hits++;
                    if (firstRank == 0) {
                        firstRank = i + 1;
                    }
                }
            }
            totalRecall += (double) hits / expected.size();
            if (firstRank > 0) {
                totalMrr += 1.0 / firstRank;
            }
        }
        int n = spec.queries().size();
        return new EvalMetrics(totalRecall / n, totalMrr / n);
    }

    private static List<ScoredUnit> retrieveTwoChannelBaseline(
            String query, Set<String> visibleDocs, int limit) {
        List<ScoredUnit> vector = vectorSearch(query, visibleDocs, limit * 2);
        List<ScoredUnit> fulltext = fulltextSearch(query, visibleDocs, limit * 2);
        return fuseRrf(vector, fulltext, List.of(), limit, 0.7, 0.3, 0.0);
    }

    private static List<ScoredUnit> retrieveThreeChannel(
            String query, Set<String> visibleDocs, int limit, double graphWeight) {
        List<ScoredUnit> vector = vectorSearch(query, visibleDocs, limit * 2);
        List<ScoredUnit> fulltext = fulltextSearch(query, visibleDocs, limit * 2);
        if (graphWeight <= 0.0) {
            return fuseRrf(vector, fulltext, List.of(), limit, 0.7, 0.3, 0.0);
        }
        Set<String> seedEntities = extractAclScopedSeeds(query, vector, fulltext, visibleDocs);
        List<ScoredUnit> graphChannel = expandBoundedSubgraph(seedEntities, visibleDocs, limit * 2);
        return fuseRrf(vector, fulltext, graphChannel, limit, 0.7, 0.3, graphWeight);
    }

    /**
     * 种子提取：从受 ACL 约束的别名精确匹配 + 向量/全文 Top-3 候选 chunk 的 mention 共同提取，
     * 严禁把无可见文档支撑的实体加入种子集。
     */
    private static Set<String> extractAclScopedSeeds(
            String query,
            List<ScoredUnit> vector,
            List<ScoredUnit> fulltext,
            Set<String> visibleDocs) {
        Set<String> seeds = new LinkedHashSet<>();
        String lowerQuery = query.toLowerCase(Locale.ROOT);

        // 1) 别名精确匹配（强制检查实体至少有 1 条可见文档提及或证据）
        for (Map.Entry<String, Set<String>> entry : graph.aliasToEntityIds().entrySet()) {
            if (lowerQuery.contains(entry.getKey())) {
                for (String entityId : entry.getValue()) {
                    if (isEntityVisible(entityId, visibleDocs)) {
                        seeds.add(entityId);
                    }
                }
            }
        }

        // 2) 若查询已显式命中具体 Method/Event/Saga 种子，则优先以其展开，避免泛化聚合种子引入结构噪音；
        //    仅当别名未命中时，回退到 Top-2 向量/全文候选 chunk 的实体提及。
        if (seeds.isEmpty()) {
            int topN = Math.min(2, vector.size());
            for (int i = 0; i < topN; i++) {
                seeds.addAll(graph.unitMentions().getOrDefault(vector.get(i).unitId(), Set.of()));
            }
            int ftN = Math.min(2, fulltext.size());
            for (int i = 0; i < ftN; i++) {
                seeds.addAll(graph.unitMentions().getOrDefault(fulltext.get(i).unitId(), Set.of()));
            }
        }
        return seeds;
    }

    private static boolean isEntityVisible(String entityId, Set<String> visibleDocs) {
        for (Map.Entry<String, Set<String>> entry : graph.unitMentions().entrySet()) {
            if (visibleDocs.contains(entry.getKey()) && entry.getValue().contains(entityId)) {
                return true;
            }
        }
        for (KgEdge edge : graph.edges()) {
            if (visibleDocs.contains(edge.evidenceUnitId())
                    && (edge.subjectEntityId().equals(entityId) || edge.objectEntityId().equals(entityId))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 模拟 1–2 跳非递归有界 CTE 展开（强制每跳 ACL 过滤、degreeCap、maxNodes 与防环）。
     */
    private static List<ScoredUnit> expandBoundedSubgraph(
            Set<String> seedEntities, Set<String> visibleDocs, int limit) {
        Map<String, Double> evidenceScores = new LinkedHashMap<>();
        Set<String> visitedNodes = new HashSet<>(seedEntities);
        Deque<String> frontier = new ArrayDeque<>(seedEntities);

        for (int hop = 1; hop <= MAX_HOPS && !frontier.isEmpty() && visitedNodes.size() < MAX_NODES; hop++) {
            int levelSize = frontier.size();
            double hopDecay = hop == 1 ? 1.0 : 0.7;
            for (int i = 0; i < levelSize; i++) {
                String current = frontier.poll();
                List<KgEdge> outEdges = graph.outgoing().getOrDefault(current, List.of());
                int taken = 0;
                for (KgEdge edge : outEdges) {
                    if (taken >= DEGREE_CAP) {
                        break;
                    }
                    // 谓词白名单过滤：跳过低信息量归属边，保留因果、消费、编排与消歧边
                    if ("BELONGS_TO_CONTEXT".equals(edge.predicate())
                            || "HAS_METHOD".equals(edge.predicate())) {
                        continue;
                    }
                    // 每跳强制 ACL 下推：不可见证据直接跳过
                    if (!visibleDocs.contains(edge.evidenceUnitId())) {
                        continue;
                    }
                    taken++;
                    double edgeWeight = switch (edge.predicate()) {
                        case "TRIGGERS_METHOD", "CONSUMED_BY", "DO_NOT_CONFUSE_WITH", "ORCHESTRATES_STEP" -> 1.0;
                        case "EMITS_EVENT", "COMPENSATES_WITH" -> 0.5;
                        default -> 0.3;
                    };
                    evidenceScores.merge(edge.evidenceUnitId(), hopDecay * edgeWeight, Double::sum);
                    if (visitedNodes.size() < MAX_NODES && visitedNodes.add(edge.objectEntityId())) {
                        frontier.offer(edge.objectEntityId());
                    }
                }
            }
        }

        return evidenceScores.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(limit)
                .map(e -> new ScoredUnit(e.getKey(), e.getValue()))
                .toList();
    }

    private static List<ScoredUnit> vectorSearch(String query, Set<String> visibleDocs, int limit) {
        double[] qv = embed(query);
        return graph.units().values().stream()
                .filter(u -> visibleDocs.contains(u.unitId()))
                .map(u -> new ScoredUnit(u.unitId(), dot(qv, embed(u.retrievalText()))))
                .filter(s -> s.score() > 0.0)
                .sorted(Comparator.comparingDouble(ScoredUnit::score).reversed()
                        .thenComparing(ScoredUnit::unitId))
                .limit(limit)
                .toList();
    }

    private static List<ScoredUnit> fulltextSearch(String query, Set<String> visibleDocs, int limit) {
        Set<String> qTokens = new LinkedHashSet<>(tokens(query));
        return graph.units().values().stream()
                .filter(u -> visibleDocs.contains(u.unitId()))
                .map(u -> {
                    Set<String> dTokens = new LinkedHashSet<>(tokens(u.retrievalText()));
                    long overlap = qTokens.stream().filter(dTokens::contains).count();
                    double score = qTokens.isEmpty() ? 0.0 : (double) overlap / qTokens.size();
                    return new ScoredUnit(u.unitId(), score);
                })
                .filter(s -> s.score() > 0.0)
                .sorted(Comparator.comparingDouble(ScoredUnit::score).reversed()
                        .thenComparing(ScoredUnit::unitId))
                .limit(limit)
                .toList();
    }

    private static List<ScoredUnit> fuseRrf(
            List<ScoredUnit> vector,
            List<ScoredUnit> fulltext,
            List<ScoredUnit> graphResults,
            int limit,
            double vWeight,
            double fWeight,
            double gWeight) {
        Map<String, Double> scores = new LinkedHashMap<>();
        accumulateRrf(scores, vector, vWeight);
        accumulateRrf(scores, fulltext, fWeight);
        if (gWeight > 0.0) {
            accumulateRrf(scores, graphResults, gWeight);
        }
        return scores.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Double>>comparingDouble(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(limit)
                .map(e -> new ScoredUnit(e.getKey(), e.getValue()))
                .toList();
    }

    private static void accumulateRrf(Map<String, Double> target, List<ScoredUnit> list, double weight) {
        if (weight <= 0.0 || list.isEmpty()) {
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            double contribution = weight / (RRF_K + i + 1);
            target.merge(list.get(i).unitId(), contribution, Double::sum);
        }
    }

    // ─── 确定性特征哈希向量与分词 ──────────────────────────────────

    private static double[] embed(String text) {
        double[] vector = new double[DIMENSIONS];
        for (String token : tokens(text)) {
            int hash = fnv1a(token);
            int idx = Math.floorMod(hash, DIMENSIONS);
            vector[idx] += (hash & 1) == 0 ? 1.0 : -1.0;
        }
        double norm = 0.0;
        for (double v : vector) {
            norm += v * v;
        }
        if (norm > 0.0) {
            double scale = 1.0 / Math.sqrt(norm);
            for (int i = 0; i < vector.length; i++) {
                vector[i] *= scale;
            }
        }
        return vector;
    }

    private static List<String> tokens(String text) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        StringBuilder latin = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        int offset = 0;
        while (offset < text.length()) {
            int cp = text.codePointAt(offset);
            offset += Character.charCount(cp);
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) {
                flushLatin(latin, result);
                cjk.appendCodePoint(cp);
            } else if (Character.isLetterOrDigit(cp)) {
                flushCjk(cjk, result);
                latin.appendCodePoint(cp);
            } else {
                flushLatin(latin, result);
                flushCjk(cjk, result);
            }
        }
        flushLatin(latin, result);
        flushCjk(cjk, result);
        return List.copyOf(result);
    }

    private static void flushLatin(StringBuilder sb, LinkedHashSet<String> out) {
        if (!sb.isEmpty()) {
            out.add(sb.toString().toLowerCase(Locale.ROOT));
            sb.setLength(0);
        }
    }

    private static void flushCjk(StringBuilder sb, LinkedHashSet<String> out) {
        if (sb.isEmpty()) {
            return;
        }
        String s = sb.toString();
        sb.setLength(0);
        for (int i = 0; i < s.length(); i++) {
            out.add(s.substring(i, i + 1));
            if (i + 1 < s.length()) {
                out.add(s.substring(i, i + 2));
            }
        }
    }

    private static int fnv1a(String token) {
        int h = 0x811c9dc5;
        for (int i = 0; i < token.length(); i++) {
            h ^= token.charAt(i);
            h *= 0x01000193;
        }
        return h;
    }

    private static double dot(double[] a, double[] b) {
        double sum = 0.0;
        for (int i = 0; i < a.length; i++) {
            sum += a[i] * b[i];
        }
        return sum;
    }

    private static void registerAlias(Map<String, Set<String>> map, String alias, String entityId) {
        if (alias != null && !alias.isBlank()) {
            map.computeIfAbsent(alias.toLowerCase(Locale.ROOT), k -> new LinkedHashSet<>()).add(entityId);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item != null) {
                out.add(String.valueOf(item));
            }
        }
        return out;
    }

    private static String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static String readResource(String path) throws IOException {
        try (InputStream in = DddmlKgFeasibilityProbeTest.class.getResourceAsStream(path)) {
            Objects.requireNonNull(in, "Missing resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ─── 数据记录 ─────────────────────────────────────────────────

    record SemanticUnit(String unitId, String elementType, String elementName, String retrievalText) {
    }

    record KgEntity(String entityId, String entityType, String canonicalName) {
    }

    record KgEdge(String subjectEntityId, String predicate, String objectEntityId, String evidenceUnitId) {
    }

    record ScoredUnit(String unitId, double score) {
    }

    record EvalMetrics(double recallAtK, double mrr) {
    }

    record ProbeGraph(
            Map<String, SemanticUnit> units,
            Map<String, KgEntity> entities,
            Map<String, Set<String>> aliasToEntityIds,
            List<KgEdge> edges,
            Map<String, List<KgEdge>> outgoing,
            Map<String, Set<String>> unitMentions) {
    }

    record ProbeQuery(String id, String query, int hops, List<String> expectedUnitIds) {
    }

    record ProbeSpec(int version, String name, String description,
                     int recallK, double minRecallLift, List<ProbeQuery> queries) {
        static ProbeSpec load() throws IOException {
            try (InputStream in = DddmlKgFeasibilityProbeTest.class.getResourceAsStream(QUERIES_FIXTURE)) {
                Objects.requireNonNull(in, "Missing queries fixture: " + QUERIES_FIXTURE);
                ObjectMapper mapper = new ObjectMapper();
                JsonNode root = mapper.readTree(in);
                return mapper.convertValue(root, ProbeSpec.class);
            }
        }
    }
}
