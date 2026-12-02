package com.frank.backend.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Configuration
public class AppConfig {
    @Bean
    @Primary
    public RestClient pythonRestClient(
            @Value("${adnc.python.base-url}") String baseUrl,
            @Value("${adnc.prediction.timeout-seconds}") int timeoutSeconds) {
        return restClient(baseUrl, Duration.ofSeconds(15), Duration.ofSeconds(timeoutSeconds));
    }

    @Bean("pythonProgressRestClient")
    public RestClient pythonProgressRestClient(@Value("${adnc.python.base-url}") String baseUrl) {
        return restClient(baseUrl, Duration.ofSeconds(2), Duration.ofSeconds(2));
    }


    @Bean("pythonHealthRestClient")
    public RestClient pythonHealthRestClient(@Value("${adnc.python.base-url}") String baseUrl) {
        return restClient(baseUrl, Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    @Bean(name = "aiDoctorExecutor", destroyMethod = "close")
    public ExecutorService aiDoctorExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean(name = "predictionExecutor")
    public TaskExecutor predictionExecutor(@Value("${adnc.prediction.max-concurrency}") int concurrency) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(concurrency);
        executor.setMaxPoolSize(concurrency);
        executor.setQueueCapacity(Integer.MAX_VALUE);
        executor.setThreadNamePrefix("prediction-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }

    private RestClient restClient(String baseUrl, Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }
}
