package com.frank.backend.auth;

public final class AuthContext {
    private static final ThreadLocal<CurrentUser> HOLDER = new ThreadLocal<>();

    private AuthContext() {}

    public static void set(CurrentUser user) {
        HOLDER.set(user);
    }

    public static CurrentUser get() {
        CurrentUser user = HOLDER.get();
        if (user == null) {
            throw new IllegalStateException("当前请求没有登录用户");
        }
        return user;
    }

    public static CurrentUser getNullable() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
