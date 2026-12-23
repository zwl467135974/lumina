package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.EvalGateDO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 评测门禁规则 Mapper（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Mapper
public interface EvalGateMapper extends BaseMapper<EvalGateDO> {
}
