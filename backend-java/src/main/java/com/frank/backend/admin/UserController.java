package com.frank.backend.admin;

import com.frank.backend.audit.AuditService;
import com.frank.backend.auth.AdminGuard;
import com.frank.backend.auth.AuthService;
import com.frank.backend.common.ApiResponse;
import com.frank.backend.common.BusinessException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin/users")
public class UserController {
    private final JdbcTemplate jdbcTemplate;
    private final AdminGuard adminGuard;
    private final AuthService authService;
    private final AuditService auditService;

    public UserController(JdbcTemplate jdbcTemplate, AdminGuard adminGuard, AuthService authService, AuditService auditService) {
        this.jdbcTemplate = jdbcTemplate;
        this.adminGuard = adminGuard;
        this.authService = authService;
        this.auditService = auditService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list() {
        adminGuard.requireAdmin();
        return ApiResponse.ok(jdbcTemplate.queryForList(
                "SELECT id,username,display_name,role,enabled,created_at,updated_at FROM sys_user ORDER BY created_at DESC"));
    }

    @PostMapping
    @Transactional
    public ApiResponse<Void> create(@Valid @RequestBody UserRequest request) {
        adminGuard.requireAdmin();
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username=?", Integer.class, request.username().trim());
        if (count != null && count > 0) {
            throw new BusinessException("用户名已存在");
        }
        authService.validatePassword(request.password());
        jdbcTemplate.update("INSERT INTO sys_user(username,password_hash,display_name,role,enabled) VALUES(?,?,?,?,?)",
                request.username().trim(), authService.passwordEncoder().encode(request.password()), request.displayName().trim(),
                normalizeRole(request.role()), request.enabled());
        Long id = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        auditService.record("USER_CREATE", "sys_user", id, true, request.username());
        return ApiResponse.ok();
    }

    @PutMapping("/{id}")
    @Transactional
    public ApiResponse<Void> update(@PathVariable long id, @RequestBody UserUpdateRequest request) {
        adminGuard.requireAdmin();
        if (jdbcTemplate.update("UPDATE sys_user SET display_name=?,role=?,enabled=? WHERE id=?",
                request.displayName(), normalizeRole(request.role()), request.enabled(), id) == 0) {
            throw new BusinessException("用户不存在");
        }
        if (!request.enabled()) {
            jdbcTemplate.update("DELETE FROM auth_session WHERE user_id=?", id);
        }
        auditService.record("USER_UPDATE", "sys_user", id, true, request.displayName());
        return ApiResponse.ok();
    }

    @PostMapping("/{id}/reset-password")
    @Transactional
    public ApiResponse<Void> resetPassword(@PathVariable long id, @RequestBody Map<String, String> request) {
        adminGuard.requireAdmin();
        String password = request.getOrDefault("password", "");
        authService.validatePassword(password);
        if (jdbcTemplate.update("UPDATE sys_user SET password_hash=? WHERE id=?", authService.passwordEncoder().encode(password), id) == 0) {
            throw new BusinessException("用户不存在");
        }
        jdbcTemplate.update("DELETE FROM auth_session WHERE user_id=?", id);
        auditService.record("USER_RESET_PASSWORD", "sys_user", id, true, null);
        return ApiResponse.ok();
    }

    private String normalizeRole(String role) {
        return "ADMIN".equalsIgnoreCase(role) ? "ADMIN" : "USER";
    }

    public record UserRequest(@NotBlank String username, @NotBlank String password, @NotBlank String displayName,
                              String role, boolean enabled) {}
    public record UserUpdateRequest(String displayName, String role, boolean enabled) {}
}
