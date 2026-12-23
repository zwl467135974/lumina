package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.EvalGateVerdictDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 评测门禁结论 Mapper（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface EvalGateVerdictMapper extends BaseMapper<EvalGateVerdictDO> {
}
