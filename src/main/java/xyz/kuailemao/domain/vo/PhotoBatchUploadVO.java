package xyz.kuailemao.domain.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 批量上传照片结果VO
 *
 * @author TheEternal
 * @since 2027/1/1
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class PhotoBatchUploadVO {

    // 成功数量
    private Integer successCount;

    // 失败数量
    private Integer failCount;

    // 失败明细
    private List<FailItem> failures;

    /**
     * 单张失败明细
     */
    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    public static class FailItem {
        // 文件名
        private String name;
        // 失败原因
        private String reason;
    }
}
