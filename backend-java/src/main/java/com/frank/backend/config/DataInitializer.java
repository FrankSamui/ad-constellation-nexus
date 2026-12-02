package com.frank.backend.config;

import com.frank.backend.auth.AuthService;
import com.frank.backend.model.ModelService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(10)
public class DataInitializer implements ApplicationRunner {
    private static final Logger LOGGER = LoggerFactory.getLogger(DataInitializer.class);
    private final AuthService authService;
    private final ModelService modelService;
    private final String username;
    private final String password;

    public DataInitializer(AuthService authService, ModelService modelService,
                           @Value("${adnc.bootstrap.admin-username}") String username,
                           @Value("${adnc.bootstrap.admin-password}") String password) {
        this.authService = authService;
        this.modelService = modelService;
        this.username = username;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        authService.ensureAdmin(username, password);
        try {
            modelService.synchronize(false);
        } catch (Exception exception) {
            LOGGER.warn("模型清单同步暂不可用", exception);
        }
    }
}
