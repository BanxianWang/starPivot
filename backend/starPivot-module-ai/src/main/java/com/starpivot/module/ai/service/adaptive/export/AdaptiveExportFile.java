package com.starpivot.module.ai.service.adaptive.export;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 导出文件载荷：文件名 + XLSX 字节 + 命中视图行数。 */
@Data
@AllArgsConstructor
public class AdaptiveExportFile {

    private String fileName;
    private byte[] content;
    /** 全量导出的视图行数（含分组小计，不含合计行）。 */
    private int rowCount;

}
