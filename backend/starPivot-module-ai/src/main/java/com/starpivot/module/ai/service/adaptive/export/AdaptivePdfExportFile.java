package com.starpivot.module.ai.service.adaptive.export;

import lombok.Data;

/** T59 / FR-49：看板 PDF 导出载荷（文件名 + PDF 字节 + 页数 + 卡片数）。 */
@Data
public class AdaptivePdfExportFile {

    private String fileName;
    private byte[] content;
    private int pageCount;
    private int cardCount;

    public AdaptivePdfExportFile() {
    }

    public AdaptivePdfExportFile(String fileName, byte[] content, int pageCount, int cardCount) {
        this.fileName = fileName;
        this.content = content;
        this.pageCount = pageCount;
        this.cardCount = cardCount;
    }

}
