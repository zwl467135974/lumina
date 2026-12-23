package io.lumina.agent.service;

import io.lumina.agent.api.dto.TraceSampleDTO;
import io.lumina.agent.api.dto.TraceToDatasetDTO;
import io.lumina.agent.api.vo.EvalDatasetCaseVO;
import io.lumina.agent.api.vo.TraceSampleVO;
import io.lumina.agent.api.vo.TraceScoreVO;
import io.lumina.common.core.PageResult;

/**
 * 轨迹抽样评分（D3）：对生产执行做 LLM 评审打分，低分样本转成数据集用例（bad case → 数据集）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface TraceScoreService {

    /** 抽最近没评过的执行来评（同一条轨迹只评一次） */
    TraceSampleVO sample(TraceSampleDTO dto);

    PageResult<TraceScoreVO> page(Long agentId, Boolean passed, int pageNum, int pageSize);

    /** 把一条评分样本转成数据集用例（追加到数据集的用例列表，期望回答由调用方给出） */
    EvalDatasetCaseVO toDataset(Long scoreId, TraceToDatasetDTO dto);
}
