package io.lumina.agent.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 轨迹评分样本转数据集用例的请求（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class TraceToDatasetDTO {

    @NotNull(message = "目标数据集不能为空")
    private Long datasetId;

    /** 这条输入期望的回答（数据集用例的期望输出，参与打分） */
    @NotBlank(message = "期望回答不能为空")
    @Size(max = 4000, message = "期望回答不能超过 4000 个字符")
    private String expected;

    /** 用例分类（默认 bad_case） */
    @Size(max = 100, message = "分类不能超过 100 个字符")
    private String category;
}
