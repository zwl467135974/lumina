package io.lumina.agent.rag;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.RetrieveConfig;

/**
 * 带范围的检索：先按候选池取数，再按范围过滤，最后截到 limit
 *
 * <p>向量库的 top-K 发生在过滤之前——按 limit 直接取，前 K 个候选落在范围之外（别的知识库 / 别的租户里相近的片段）时，
 * 过滤后剩下的不足 K 个甚至为 0。两个租户装同一个行业包、同一个租户装两个相近的包，都会这样：
 * 内容相同的片段得分一样，谁先入库存谁排在前面。Agent 的检索按挂载的知识库过滤（{@code scopedKnowledge}），
 * 知识库页的检索按租户过滤（{@code KnowledgeServiceImpl.search}），都要走这里
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Slf4j
public final class ScopedRetrieval {

    /** 范围过滤前的默认候选数（配置里没有给时用） */
    public static final int DEFAULT_POOL_SIZE = 50;

    private ScopedRetrieval() {
    }

    /**
     * @param knowledge 被包一层范围的知识对象（SimpleKnowledge / HybridKnowledge）
     * @param query     查询
     * @param config    调用方要的 limit / scoreThreshold（只放大 limit，其余不变）
     * @param poolSize  过滤前的候选数，小于 limit 时按 limit
     * @param inScope   范围判断
     * @return 范围内、按得分倒序、最多 limit 条
     */
    public static Mono<List<Document>> retrieve(Knowledge knowledge, String query, RetrieveConfig config,
                                                int poolSize, Predicate<Document> inScope) {
        int limit = Math.max(1, config.getLimit());
        int pool = Math.max(limit, poolSize);
        return knowledge.retrieve(query, config.mutate().limit(pool).build())
                .map(candidates -> narrow(candidates, limit, pool, inScope));
    }

    static List<Document> narrow(List<Document> candidates, int limit, int pool, Predicate<Document> inScope) {
        List<Document> hits = new ArrayList<>();
        if (candidates == null) {
            return hits;
        }
        for (Document candidate : candidates) {
            if (inScope.test(candidate)) {
                hits.add(candidate);
                if (hits.size() >= limit) {
                    break;
                }
            }
        }
        if (hits.size() < limit && candidates.size() >= pool) {
            // 候选池取满了范围内还不够：范围外的片段占满了候选池，调大 pool-size 才能捞到更靠后的
            log.debug("范围内命中 {} 个（要求 {} 个），候选池 {} 个已取满", hits.size(), limit, pool);
        }
        return hits;
    }
}
