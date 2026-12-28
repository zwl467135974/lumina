package io.lumina.agent.service;

import io.lumina.agent.api.dto.EvaluationDatasetDTO;
import io.lumina.agent.api.dto.EvaluationRunDTO;
import io.lumina.agent.api.dto.BatchRegressionDTO;
import io.lumina.agent.evaluation.model.EvaluationDataset;
import io.lumina.agent.evaluation.model.RunReport;
import io.lumina.agent.infrastructure.entity.EvaluationRunDO;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * Agent 评估服务
 *
 * @author Lumina Team
 * @since 2.0.0
 */
public interface EvaluationService {

    EvaluationDataset createDataset(EvaluationDatasetDTO dto);

    EvaluationDataset getDataset(Long id);

    List<EvaluationDataset> listDatasets(String name);

    void deleteDataset(Long id);

    /**
     * 删除一次评估运行记录：连同这次运行的门禁结论一起删，把它当基线的结论去掉基线引用；
     * 正在执行的、还被门禁 / 回归规则当作基线的运行不能删（抛业务异常）
     */
    void deleteRun(Long runId);

    /**
     * 从上传的 YAML 文件导入数据集
     */
    EvaluationDataset importDataset(MultipartFile file, String name, String agentType, String description);

    RunReport runEvaluation(Long datasetId, EvaluationRunDTO dto);

    /**
     * 异步执行评估，立即返回运行 ID（状态 RUNNING），后台完成后更新记录
     */
    Long runEvaluationAsync(Long datasetId, EvaluationRunDTO dto);

    RunReport getRunReport(Long runId);

    /**
     * 对比两次评估结果（按用例 ID 对齐，显示分数变化）
     */
    Map<String, Object> compareRuns(Long runIdA, Long runIdB);

    List<EvaluationRunDO> listRuns(Long datasetId);

    /**
     * 查询同一数据集的历史评估趋势（按时间正序，用于折线图）
     */
    List<EvaluationRunDO> getRunTrend(Long datasetId);

    /**
     * 标记某次 run 为基线（用于回归对比）
     *
     * @since 3.3.0
     */
    void markBaseline(Long runId);

    /**
     * 批量回归测试（对多个数据集跑同一组参数，聚合报告）
     *
     * @since 3.3.0
     */
    Map<String, Object> runBatchRegression(BatchRegressionDTO dto);

    /**
     * 对比两个 Prompt 版本的内容差异（行级 diff）
     *
     * @since 3.3.0
     */
    Map<String, Object> comparePromptVersions(String name, int versionA, int versionB);
}
