package com.frank.backend.report;

import com.frank.backend.common.ApiResponse;
import com.frank.backend.auth.AdminGuard;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/reports")
public class ReportController {
    private final ReportService reportService;
    private final AdminGuard adminGuard;
    private final ReportSnapshotService reportSnapshotService;

    public ReportController(ReportService reportService, AdminGuard adminGuard,
                            ReportSnapshotService reportSnapshotService) {
        this.reportService = reportService;
        this.adminGuard = adminGuard;
        this.reportSnapshotService = reportSnapshotService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam(required = false) Long patientId,
                                                       @RequestParam(defaultValue = "") String patientCode) {
        return ApiResponse.ok(reportService.list(patientId, patientCode));
    }


    @GetMapping("/prediction/{taskId}/snapshots")
    public ApiResponse<Map<String, Object>> snapshotStatus(@PathVariable long taskId) {
        return ApiResponse.ok(reportSnapshotService.status(taskId));
    }

    @PostMapping(value = "/prediction/{taskId}/snapshots", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> storeSnapshots(
            @PathVariable long taskId,
            @RequestPart("sourceDigest") String sourceDigest,
            @RequestPart("axial") MultipartFile axial,
            @RequestPart("coronal") MultipartFile coronal,
            @RequestPart("sagittal") MultipartFile sagittal) throws Exception {
        return ApiResponse.ok(reportSnapshotService.store(taskId, sourceDigest, axial, coronal, sagittal));
    }

    @PostMapping("/prediction/{taskId}")
    public ApiResponse<Map<String, Object>> generate(@PathVariable long taskId, java.util.Locale locale) throws Exception {
        return ApiResponse.ok(reportService.generate(taskId, "zh".equals(locale.getLanguage())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        adminGuard.requireAdmin();
        reportService.delete(id);
        return ApiResponse.ok();
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<Resource> file(@PathVariable long id, @RequestParam(defaultValue = "true") boolean inline) throws Exception {
        Path path = reportService.path(id);
        ContentDisposition disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(path.getFileName().toString(), java.nio.charset.StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .contentLength(Files.size(path))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(new FileSystemResource(path));
    }
}
