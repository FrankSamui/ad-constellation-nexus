package com.frank.backend.audit;

import com.frank.backend.auth.AuthContext;
import com.frank.backend.auth.CurrentUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class AuditService {
    private final JdbcTemplate jdbcTemplate;

    public AuditService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void record(String action, String objectType, Object objectId, boolean success, String detail) {
        CurrentUser user = AuthContext.getNullable();
        jdbcTemplate.update("INSERT INTO operation_log(user_id,username,action,object_type,object_id,success,detail) VALUES(?,?,?,?,?,?,?)",
                user == null ? null : user.id(), user == null ? "system" : user.username(), action, objectType,
                objectId == null ? null : String.valueOf(objectId), success, detail);
    }
}
