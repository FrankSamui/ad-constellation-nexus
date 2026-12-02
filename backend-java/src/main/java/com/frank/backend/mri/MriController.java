package com.frank.backend.mri;

import com.frank.backend.common.ApiResponse;
import com.frank.backend.auth.AdminGuard;
import jakarta.validation.constraints.NotNull;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/mri")
public class MriController {
    private final MriService mriService;
    private final AdminGuard adminGuard;
    private final JdbcTemplate jdbcTemplate;

    public MriController(MriService mriService, JdbcTemplate jdbcTemplate, AdminGuard adminGuard) {
        this.mriService = mriService;
        this.adminGuard = adminGuard;
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam long patientId) {
        return ApiResponse.ok(jdbcTemplate.queryForList(
                "SELECT e.*,(SELECT COUNT(*) FROM mri_file f WHERE f.exam_id=e.id) file_count FROM mri_exam e " +
                        "WHERE e.patient_id=? ORDER BY e.exam_date DESC,e.id DESC", patientId));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable long id) {
        return ApiResponse.ok(mriService.getExam(id));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> create(@RequestParam long patientId,
                                                    @RequestParam @NotNull LocalDate examDate,
                                                    @RequestParam(defaultValue = "") String notes,
                                                    @RequestPart MultipartFile original,
                                                    @RequestPart MultipartFile gm,
                                                    @RequestPart MultipartFile deformation) throws Exception {
        return ApiResponse.ok(mriService.createExam(patientId, examDate, notes, original, gm, deformation));
    }

    @PutMapping("/{id}")
    public ApiResponse<Void> updateMetadata(@PathVariable long id, @RequestBody Map<String, Object> request) {
        Object examDate = request.get("examDate");
        mriService.updateMetadata(id, examDate == null || String.valueOf(examDate).isBlank()
                ? null : LocalDate.parse(String.valueOf(examDate)), String.valueOf(request.getOrDefault("notes", "")));
        return ApiResponse.ok();
    }

    @PutMapping(value = "/{id}/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> replaceFiles(@PathVariable long id,
                                                          @RequestPart MultipartFile original,
                                                          @RequestPart MultipartFile gm,
                                                          @RequestPart MultipartFile deformation) throws Exception {
        return ApiResponse.ok(mriService.replaceFiles(id, original, gm, deformation));
    }

    @GetMapping("/files/{fileId}/view")
    public ResponseEntity<Resource> view(@PathVariable long fileId) throws Exception {
        Map<String, Object> file = mriService.getViewableFile(fileId);
        return fileResponse(file, true);
    }

    @GetMapping("/files/{fileId}")
    public ResponseEntity<Resource> download(@PathVariable long fileId, @RequestParam(defaultValue = "false") boolean inline) throws Exception {
        Map<String, Object> file = inline ? mriService.getViewableFile(fileId) : mriService.getFile(fileId);
        return fileResponse(file, inline);
    }

    private ResponseEntity<Resource> fileResponse(Map<String, Object> file, boolean inline) throws Exception {
        Path path = (Path) file.get("path");
        String originalName = String.valueOf(file.get("original_name"));
        ContentDisposition disposition = (inline ? ContentDisposition.inline() : ContentDisposition.attachment())
                .filename(originalName, java.nio.charset.StandardCharsets.UTF_8).build();
        return ResponseEntity.ok()
                .contentLength(Files.size(path))
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(path));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        adminGuard.requireAdmin();
        mriService.deleteExam(id);
        return ApiResponse.ok();
    }
}
