package io.lumina.agent.api.controller;

import io.lumina.common.annotation.RequirePermission;
import io.lumina.agent.api.vo.KnowledgeDocumentVO;
import io.lumina.agent.infrastructure.entity.KnowledgeDocumentDO;
import io.lumina.agent.service.KnowledgeService;
import io.lumina.common.core.PageResult;
import io.lumina.common.core.R;
import io.lumina.framework.audit.annotation.Audit;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.Operation;

@Slf4j
@Tag(name = "知识文档", description = "知识文档上传、状态查询与向量检索")
@RestController
@RequirePermission("knowledge:list")
@RequestMapping("/api/v1/knowledge")
@Validated
@RequiredArgsConstructor
public class KnowledgeController {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_SEARCH_LIMIT = 20;

    private final KnowledgeService knowledgeService;

    @Audit(module = "knowledge", action = "CREATE", description = "上传知识文档")
    @Operation(summary = "上传知识文档")
    @PostMapping("/documents")
    @RequirePermission("knowledge:upload")
    public R<String> upload(@RequestParam("file") MultipartFile file,
                            @RequestParam(value = "agentId", required = false) Long agentId,
                            @RequestParam(value = "kbId", required = false) Long kbId) {
        if (file.isEmpty()) {
            return R.fail("文件不能为空");
        }
        String originalFilename = file.getOriginalFilename();
        if (originalFilename != null) {
            String lowerName = originalFilename.toLowerCase();
            if (!lowerName.endsWith(".pdf") && !lowerName.endsWith(".docx")
                    && !lowerName.endsWith(".txt") && !lowerName.endsWith(".md")) {
                return R.fail("仅支持 PDF、DOCX、TXT、MD 格式文件");
            }
        }
        String uuid = knowledgeService.uploadDocument(file, agentId, kbId);
        return R.success(uuid);
    }

    @Operation(summary = "分页查询知识文档")

    @GetMapping("/documents")
    public R<PageResult<KnowledgeDocumentVO>> list(
            @RequestParam(value = "agentId", required = false) Long agentId,
            @RequestParam(value = "kbId", required = false) Long kbId,
            @RequestParam(value = "pageNum", defaultValue = "1") @Min(1) Integer pageNum,
            @RequestParam(value = "pageSize", defaultValue = "20") @Min(1) Integer pageSize) {
        if (pageSize > MAX_PAGE_SIZE) {
            pageSize = MAX_PAGE_SIZE;
        }
        PageResult<KnowledgeDocumentDO> result = knowledgeService.listDocuments(agentId, kbId, pageNum, pageSize);
        List<KnowledgeDocumentVO> voList = result.getList().stream()
                .map(KnowledgeDocumentVO::from)
                .toList();
        return R.success(new PageResult<>(voList, result.getTotal(), result.getPageNum(), result.getPageSize()));
    }

    @Operation(summary = "查询文档处理状态")

    @GetMapping("/documents/{uuid}/status")
    public R<KnowledgeDocumentVO> status(@PathVariable("uuid") String uuid) {
        return R.success(KnowledgeDocumentVO.from(knowledgeService.getDocumentStatus(uuid)));
    }

    @Audit(module = "knowledge", action = "DELETE", description = "删除知识文档")
    @Operation(summary = "删除知识文档")
    @DeleteMapping("/documents/{uuid}")
    @RequirePermission("knowledge:delete")
    public R<Void> delete(@PathVariable("uuid") String uuid) {
        knowledgeService.deleteDocument(uuid);
        return R.success();
    }

    @Operation(summary = "向量+关键词混合检索")

    @Audit(module = "retrieval", action = "EXECUTE", description = "知识库检索")
    @PostMapping("/search")
    public R<List<Map<String, Object>>> search(
            @RequestParam("query") @Size(min = 1, max = 500, message = "搜索内容长度须在 1-500 之间") String query,
            @RequestParam(value = "limit", defaultValue = "5") @Min(1) Integer limit) {
        if (limit > MAX_SEARCH_LIMIT) {
            limit = MAX_SEARCH_LIMIT;
        }
        return R.success(knowledgeService.search(query, limit));
    }
}
