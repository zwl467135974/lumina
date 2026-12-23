package io.lumina.agent.api.vo;

import lombok.Data;

import java.util.List;

/**
 * 轨迹抽样评分结果 VO（D3）
 *
 * @author Lumina Team
 * @since 3.15.0
 */
@Data
public class TraceSampleVO {

    /** 本次评了几条 */
    private int sampled;
    /** 跳过（已评过 / 没有输出可评） */
    private int skipped;
    /** 评审调用失败的条数 */
    private int failed;
    private List<TraceScoreVO> scores;
}
