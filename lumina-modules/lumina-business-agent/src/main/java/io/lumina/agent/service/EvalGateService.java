package io.lumina.agent.service;

import io.lumina.agent.api.dto.EvalGateDTO;
import io.lumina.agent.api.vo.EvalGateVerdictVO;
import io.lumina.agent.api.vo.EvalGateVO;
import io.lumina.common.core.PageResult;

import java.util.List;

/**
 * 评测门禁（D3）：把一次数据集评测变成可判定的门禁——通过率不低于要求、回归用例不超过允许
 *
 * <p>每次检查同步执行一次数据集评估（真实调用模型），结论落库（PASS / FAIL + 原因），供页面与 CI 回看。
 *
 * @author Lumina Team
 * @since 3.15.0
 */
public interface EvalGateService {

    List<EvalGateVO> list();

    EvalGateVO create(EvalGateDTO dto);

    EvalGateVO update(Long id, EvalGateDTO dto);

    void delete(Long id);

    /**
     * 执行一次门禁检查：跑数据集 → 算通过率与回归用例数 → 落结论
     *
     * @param gateId 门禁
     * @param source 触发来源（MANUAL / CI / API）
     */
    EvalGateVerdictVO check(Long gateId, String source);

    /** 某个门禁的历史结论（分页，按时间倒序） */
    PageResult<EvalGateVerdictVO> listVerdicts(Long gateId, int pageNum, int pageSize);
}
