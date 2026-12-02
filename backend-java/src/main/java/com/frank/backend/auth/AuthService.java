package com.frank.backend.auth;

import com.frank.backend.common.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AuthService {
    private final JdbcTemplate jdbcTemplate;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final long tokenHours;

    public AuthService(JdbcTemplate jdbcTemplate, @Value("${adnc.auth.token-hours}") long tokenHours) {
        this.jdbcTemplate = jdbcTemplate;
        this.tokenHours = tokenHours;
    }

    @Transactional
    public Map<String, Object> login(String username, String password) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id,username,password_hash,display_name,role,enabled FROM sys_user WHERE username=?", username);
        if (rows.isEmpty() || !Boolean.TRUE.equals(rows.getFirst().get("enabled"))
                || !passwordEncoder.matches(password, String.valueOf(rows.getFirst().get("password_hash")))) {
            recordLogin(username, false, "用户名、密码或账号状态无效");
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "用户名或密码错误，或账号已停用");
        }
        Map<String, Object> row = rows.getFirst();
        CurrentUser user = new CurrentUser(((Number) row.get("id")).longValue(), String.valueOf(row.get("username")),
                String.valueOf(row.get("display_name")), String.valueOf(row.get("role")));
        String token = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", "");
        Instant expiresAt = Instant.now().plus(tokenHours, ChronoUnit.HOURS);
        jdbcTemplate.update("DELETE FROM auth_session WHERE expires_at<?", java.sql.Timestamp.from(Instant.now()));
        jdbcTemplate.update("INSERT INTO auth_session(token_hash,user_id,expires_at) VALUES(?,?,?)",
                hashToken(token), user.id(), java.sql.Timestamp.from(expiresAt));
        recordLogin(username, true, "登录成功");
        return Map.of("token", token, "expiresAt", expiresAt.toString(), "user", user);
    }

    public CurrentUser authenticate(String token) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT u.id,u.username,u.display_name,u.role,u.enabled,s.expires_at " +
                        "FROM auth_session s JOIN sys_user u ON u.id=s.user_id WHERE s.token_hash=?",
                hashToken(token));
        if (rows.isEmpty()) {
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "登录状态已失效");
        }
        Map<String, Object> row = rows.getFirst();
        Instant expiresAt = toInstant(row.get("expires_at"));
        if (!Boolean.TRUE.equals(row.get("enabled")) || expiresAt.isBefore(Instant.now())) {
            jdbcTemplate.update("DELETE FROM auth_session WHERE token_hash=?", hashToken(token));
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "登录状态已失效");
        }
        return new CurrentUser(((Number) row.get("id")).longValue(), String.valueOf(row.get("username")),
                String.valueOf(row.get("display_name")), String.valueOf(row.get("role")));
    }

    public void logout(String token) {
        jdbcTemplate.update("DELETE FROM auth_session WHERE token_hash=?", hashToken(token));
    }

    @Transactional
    public void ensureAdmin(String username, String password) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username=?", Integer.class, username);
        if (count != null && count == 0) {
            validatePassword(password);
            jdbcTemplate.update("INSERT INTO sys_user(username,password_hash,display_name,role,enabled) VALUES(?,?,?,?,1)",
                    username, passwordEncoder.encode(password), "系统管理员", "ADMIN");
        }
    }


    @Transactional
    public void changePassword(CurrentUser user, String currentPassword, String newPassword, String currentToken) {
        validatePassword(newPassword);
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT password_hash FROM sys_user WHERE id=? AND enabled=1", user.id());
        String currentHash = String.valueOf(row.get("password_hash"));
        if (!passwordEncoder.matches(currentPassword, currentHash)) {
            throw new BusinessException("当前密码不正确");
        }
        if (passwordEncoder.matches(newPassword, currentHash)) {
            throw new BusinessException("新密码不能与当前密码相同");
        }
        jdbcTemplate.update("UPDATE sys_user SET password_hash=? WHERE id=?",
                passwordEncoder.encode(newPassword), user.id());
        jdbcTemplate.update("DELETE FROM auth_session WHERE user_id=? AND token_hash<>?",
                user.id(), hashToken(currentToken));
        jdbcTemplate.update(
                "INSERT INTO operation_log(user_id,username,action,object_type,object_id,success,detail) VALUES(?,?,?,?,?,?,?)",
                user.id(), user.username(), "PASSWORD_CHANGE", "sys_user", String.valueOf(user.id()), true,
                "用户修改本人密码，其他登录会话已失效");
    }

    public void validatePassword(String password) {
        if (password == null || password.length() < 8) {
            throw new BusinessException("密码长度至少为 8 位");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException("密码 UTF-8 编码长度不能超过 72 字节");
        }
        boolean hasLetter = password.chars().anyMatch(Character::isLetter);
        boolean hasDigit = password.chars().anyMatch(Character::isDigit);
        if (!hasLetter || !hasDigit) {
            throw new BusinessException("密码必须同时包含字母和数字");
        }
    }

    public BCryptPasswordEncoder passwordEncoder() {
        return passwordEncoder;
    }

    private Instant toInstant(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime.atZone(ZoneId.systemDefault()).toInstant();
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        throw new IllegalStateException("无法识别登录会话过期时间类型：" +
                (value == null ? "null" : value.getClass().getName()));
    }

    private void recordLogin(String username, boolean success, String detail) {
        jdbcTemplate.update("INSERT INTO operation_log(username,action,object_type,success,detail) VALUES(?,?,?,?,?)",
                username, "LOGIN", "auth", success, detail);
    }

    private String hashToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("无法计算登录令牌摘要", exception);
        }
    }
}
