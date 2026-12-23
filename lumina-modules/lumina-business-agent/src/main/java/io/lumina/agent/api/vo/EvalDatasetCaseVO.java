package io.lumina.agent.api.vo;

import lombok.Data;

/**
 * 数据集追加用例的结果 VO（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class EvalDatasetCaseVO {

    private Long datasetId;
    private String caseId;
    private Integer caseCount;
}
