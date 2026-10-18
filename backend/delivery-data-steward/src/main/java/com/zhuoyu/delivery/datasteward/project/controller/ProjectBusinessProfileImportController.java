package com.zhuoyu.delivery.datasteward.project.controller;

import com.zhuoyu.delivery.core.auth.application.SecurityPrincipalAccessor;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportRequest;
import com.zhuoyu.delivery.datasteward.asset.dto.AssetDtos.ProjectBusinessProfileImportResponse;
import com.zhuoyu.delivery.datasteward.project.application.ProjectBusinessProfileApplicationService;
import com.zhuoyu.delivery.shared.api.ApiResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/data-steward/projects/business-profiles")
public class ProjectBusinessProfileImportController {

    private final SecurityPrincipalAccessor securityPrincipalAccessor;
    private final ProjectBusinessProfileApplicationService applicationService;

    public ProjectBusinessProfileImportController(
        SecurityPrincipalAccessor securityPrincipalAccessor,
        ProjectBusinessProfileApplicationService applicationService
    ) {
        this.securityPrincipalAccessor = securityPrincipalAccessor;
        this.applicationService = applicationService;
    }

    @PostMapping("/import-preview")
    public ApiResponse<ProjectBusinessProfileImportResponse> preview(
        @RequestBody ProjectBusinessProfileImportRequest request
    ) {
        return ApiResponse.success(applicationService.previewBusinessProfileImport(currentUserId(), request));
    }

    @PostMapping(path = "/import-preview", consumes = "multipart/form-data")
    public ApiResponse<ProjectBusinessProfileImportResponse> previewMultipart(
        @RequestParam(required = false) String sourceName,
        @RequestParam("file") MultipartFile file
    ) throws IOException {
        return ApiResponse.success(applicationService.previewBusinessProfileImport(
            currentUserId(),
            new ProjectBusinessProfileImportRequest(sourceNameOrFile(sourceName, file), readImportFile(file), false)
        ));
    }

    @PostMapping("/import-apply")
    public ApiResponse<ProjectBusinessProfileImportResponse> apply(
        @RequestBody ProjectBusinessProfileImportRequest request
    ) {
        return ApiResponse.success(applicationService.applyBusinessProfileImport(currentUserId(), request));
    }

    @PostMapping(path = "/import-apply", consumes = "multipart/form-data")
    public ApiResponse<ProjectBusinessProfileImportResponse> applyMultipart(
        @RequestParam(required = false) String sourceName,
        @RequestParam(required = false) Boolean confirmed,
        @RequestParam("file") MultipartFile file
    ) throws IOException {
        return ApiResponse.success(applicationService.applyBusinessProfileImport(
            currentUserId(),
            new ProjectBusinessProfileImportRequest(sourceNameOrFile(sourceName, file), readImportFile(file), confirmed)
        ));
    }

    private Long currentUserId() {
        return securityPrincipalAccessor.requireCurrentPrincipal().userId();
    }

    private static String sourceNameOrFile(String sourceName, MultipartFile file) {
        if (sourceName != null && !sourceName.isBlank()) {
            return sourceName;
        }
        String fileName = file.getOriginalFilename();
        return fileName == null || fileName.isBlank() ? "FEISHU_PROJECT_STATISTICS" : fileName;
    }

    private static String readImportFile(MultipartFile file) throws IOException {
        String name = file.getOriginalFilename();
        if (name != null && name.toLowerCase().endsWith(".xlsx")) {
            return readXlsxFirstSheet(file);
        }
        return new String(file.getBytes(), StandardCharsets.UTF_8);
    }

    private static String readXlsxFirstSheet(MultipartFile file) throws IOException {
        try (Workbook wb = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = wb.getSheetAt(0);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) {
                    continue;
                }
                List<String> cells = new ArrayList<>();
                short lastCellNum = row.getLastCellNum();
                if (lastCellNum < 0) {
                    continue;
                }
                for (int j = 0; j < lastCellNum; j++) {
                    Cell cell = row.getCell(j, Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
                    cells.add(csvEscape(cellValue(cell)));
                }
                sb.append(String.join(",", cells));
                if (i < sheet.getLastRowNum()) {
                    sb.append('\n');
                }
            }
            return sb.toString();
        }
    }

    private static String cellValue(Cell cell) {
        return switch (cell.getCellType()) {
            case STRING -> cell.getStringCellValue();
            case NUMERIC -> {
                double v = cell.getNumericCellValue();
                if (v == Math.floor(v) && !Double.isInfinite(v)) {
                    yield String.valueOf((long) v);
                }
                yield String.valueOf(v);
            }
            case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
            case FORMULA -> cell.getCellFormula();
            default -> "";
        };
    }

    private static String csvEscape(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }
}
