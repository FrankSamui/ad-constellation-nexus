package com.frank.backend.auth;

public record CurrentUser(long id, String username, String displayName, String role) {
    public boolean isAdmin() {
        return "ADMIN".equalsIgnoreCase(role);
    }
}
