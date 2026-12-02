package com.frank.backend.model;

import com.frank.backend.common.ApiResponse;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/models")
public class ModelController {
    private final ModelService modelService;

    public ModelController(ModelService modelService) {
        this.modelService = modelService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(@RequestParam(defaultValue = "false") boolean includeDisabled) {
        return ApiResponse.ok(modelService.list(includeDisabled));
    }

    @GetMapping("/{id}")
    public ApiResponse<Map<String, Object>> detail(@PathVariable long id) {
        return ApiResponse.ok(modelService.detail(id));
    }

    @PostMapping("/sync")
    public ApiResponse<Map<String, Object>> synchronize() throws Exception {
        return ApiResponse.ok(modelService.synchronize(true));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        modelService.delete(id);
        return ApiResponse.ok(null);
    }

    @PutMapping("/{id}")
    public ApiResponse<Map<String, Object>> update(@PathVariable long id, @RequestBody ModelService.ModelUpdateRequest request) {
        return ApiResponse.ok(modelService.update(id, request));
    }
}
