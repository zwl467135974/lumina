package io.lumina.agent.infrastructure.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.lumina.agent.infrastructure.entity.PromptDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Prompt Mapper
 *
 * @author Lumina Team
 * @since 2.0.0
 */
@Mapper
public interface PromptMapper extends BaseMapper<PromptDO> {

    /**
     * 同名 Prompt 的最大版本号，包含已逻辑删除的行（没有则返回 0）。
     *
     * <p>唯一键 uk_name_version(name, version) 不看删除标记：删除后重建同名 Prompt 时版本号要接着往上走，
     * 否则撞键；唯一键也不分租户，所以这里跨租户取最大值（租户的专属提示词与其他租户的同名提示词共用一个版本序列）。
     */
    @InterceptorIgnore(tenantLine = "true")
    @Select("SELECT COALESCE(MAX(version), 0) FROM lumina_prompt WHERE name = #{name}")
    int selectMaxVersionIncludingDeleted(@Param("name") String name);
}
