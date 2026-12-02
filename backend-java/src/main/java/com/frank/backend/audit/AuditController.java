package com.frank.backend.audit;

import com.frank.backend.auth.AdminGuard;
import com.frank.backend.common.ApiResponse;
import com.frank.backend.common.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/admin/audit-logs")
public class AuditController {
    private final JdbcTemplate jdbcTemplate;
    private final AdminGuard adminGuard;

    public AuditController(JdbcTemplate jdbcTemplate, AdminGuard adminGuard) {
        this.jdbcTemplate = jdbcTemplate;
        this.adminGuard = adminGuard;
    }

    @GetMapping
    public ApiResponse<PageResult<Map<String, Object>>> list(@RequestParam(defaultValue = "") String username,
                                                              @RequestParam(defaultValue = "") String action,
                                                              @RequestParam(required = false) LocalDate startDate,
                                                              @RequestParam(required = false) LocalDate endDate,
                                                              @RequestParam(defaultValue = "1") int page,
                                                              @RequestParam(defaultValue = "30") int size) {
        adminGuard.requireAdmin();
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (!username.isBlank()) {
            where.append(" AND username LIKE ?");
            params.add("%" + username.trim() + "%");
        }
        if (!action.isBlank()) {
            where.append(" AND action=?");
            params.add(action.trim());
        }
        if (startDate != null) {
            where.append(" AND created_at>=?");
            params.add(java.sql.Timestamp.valueOf(startDate.atStartOfDay()));
        }
        if (endDate != null) {
            where.append(" AND created_at<?");
            params.add(java.sql.Timestamp.valueOf(endDate.plusDays(1).atStartOfDay()));
        }
        Long total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM operation_log" + where, Long.class, params.toArray());
        params.add(safeSize);
        params.add((safePage - 1) * safeSize);
        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                "SELECT * FROM operation_log" + where + " ORDER BY created_at DESC LIMIT ? OFFSET ?", params.toArray());
        return ApiResponse.ok(new PageResult<>(items, total == null ? 0 : total, safePage, safeSize));
    }
}
