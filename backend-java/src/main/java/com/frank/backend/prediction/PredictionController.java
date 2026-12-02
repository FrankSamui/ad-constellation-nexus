package com.frank.backend.prediction;

import com.frank.backend.common.ApiResponse;
import com.frank.backend.auth.AdminGuard;
import com.frank.backend.common.PageResult;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/predictions")
public class PredictionController {
    private final PredictionService predictionService;
    private final AdminGuard adminGuard;

    public PredictionController(PredictionService predictionService, AdminGuard adminGuard) {
        this.predictionService = predictionService;
        this.adminGuard = adminGuard;
    }

    @GetMapping
    public ApiResponse<PageResult<Map<String, Object>>> list(@RequestParam(required = false) Long patientId,
                                                              @RequestParam(defaultValue = "") String patientCode,
                                                              @RequestParam(defaultValue = "") String status,
                                                              @RequestParam(defaultValue = "1") int page,
                                                              @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(predictionService.list(patientId, patientCode, status, page, size));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable long id) {
        return ApiResponse.ok(predictionService.detail(id));
    }

    @GetMapping("/prepare")
    public ApiResponse<Map<String, Object>> prepare(@RequestParam long patientId,
                                                     @RequestParam long mriExamId,
                                                     @RequestParam long modelId,
                                                     @RequestParam(required = false) Long clinicalRecordId) {
        return ApiResponse.ok(predictionService.prepare(patientId, mriExamId, modelId, clinicalRecordId));
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@RequestBody PredictionService.CreatePredictionRequest request) throws Exception {
        return ApiResponse.ok(predictionService.create(request));
    }

    @PostMapping("/{id}/retry")
    public ApiResponse<Map<String, Object>> retry(@PathVariable long id) throws Exception {
        return ApiResponse.ok(predictionService.retry(id));
    }

    @PostMapping("/{id}/clusters")
    public ApiResponse<Map<String, Object>> refreshClusters(@PathVariable long id,
                                                             @RequestBody PredictionService.ClusterRequest request) throws Exception {
        return ApiResponse.ok(predictionService.refreshClusters(id, request));
    }

    @PostMapping("/{id}/gm-overlay")
    public ApiResponse<Map<String, Object>> prepareGmOverlay(@PathVariable long id) throws Exception {
        return ApiResponse.ok(predictionService.prepareGmOverlay(id));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        adminGuard.requireAdmin();
        predictionService.delete(id);
        return ApiResponse.ok();
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<Void> cancel(@PathVariable long id) {
        predictionService.cancel(id);
        return ApiResponse.ok();
    }
}
