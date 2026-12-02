package com.frank.backend.common;

import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<?> handleBusiness(BusinessException exception) {
        return ResponseEntity.status(exception.status()).body(error(exception.getMessage()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class})
    public ResponseEntity<?> handleValidation(Exception exception) {
        String message = exception instanceof MethodArgumentNotValidException valid
                ? valid.getBindingResult().getFieldErrors().stream().findFirst().map(error -> error.getField() + ": " + error.getDefaultMessage()).orElse("参数校验失败")
                : exception.getMessage();
        return ResponseEntity.badRequest().body(error(message));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<?> handleUpload(MaxUploadSizeExceededException exception) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(error("上传文件超过大小限制"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<?> handleUnexpected(Exception exception) {
        if (isClientDisconnect(exception)) {
            LOGGER.debug("Client disconnected while a response was being written: {}", exception.getMessage());
            return ResponseEntity.noContent().build();
        }
        String errorId = UUID.randomUUID().toString();
        LOGGER.error("Unhandled server error, errorId={}", errorId, exception);
        Map<String, Object> body = new LinkedHashMap<>(error("服务器内部错误，请联系管理员并提供错误编号 " + errorId));
        body.put("errorId", errorId);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }

    private boolean isClientDisconnect(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            String type = current.getClass().getSimpleName();
            String message = String.valueOf(current.getMessage()).toLowerCase();
            if (type.contains("ClientAbort") || type.contains("AsyncRequestNotUsable")
                    || message.contains("broken pipe") || message.contains("connection reset")
                    || message.contains("forcibly closed") || message.contains("远程主机强迫关闭")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private Map<String, Object> error(String message) {
        return Map.of("success", false, "message", message == null ? "未知错误" : message, "timestamp", LocalDateTime.now());
    }
}
