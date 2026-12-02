package com.frank.backend.auth;

import com.frank.backend.common.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class AdminGuard {
    public void requireAdmin() {
        if (!AuthContext.get().isAdmin()) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "仅管理员可以执行此操作");
        }
    }
}
