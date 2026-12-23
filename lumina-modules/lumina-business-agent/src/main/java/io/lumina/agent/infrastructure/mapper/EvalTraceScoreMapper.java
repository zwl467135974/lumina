package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.EvalTraceScoreDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 轨迹抽样评分 Mapper（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface EvalTraceScoreMapper extends BaseMapper<EvalTraceScoreDO> {
}
