package com.frank.backend.ai;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@RestController
@RequestMapping("/predictions/{predictionId}/ai-doctor")
public class AiDoctorController {
    private final AiDoctorService aiDoctorService;
    private final ExecutorService aiDoctorExecutor;

    public AiDoctorController(AiDoctorService aiDoctorService,
                              @Qualifier("aiDoctorExecutor") ExecutorService aiDoctorExecutor) {
        this.aiDoctorService = aiDoctorService;
        this.aiDoctorExecutor = aiDoctorExecutor;
    }

    @PostMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> chat(@PathVariable long predictionId,
                                           @RequestBody AiDoctorService.ChatRequest request) throws Exception {
        AiDoctorService.PreparedChat prepared = aiDoctorService.prepare(predictionId, request);
        String streamKey = aiDoctorService.acquireStream(predictionId);
        SseEmitter emitter = new SseEmitter(aiDoctorService.emitterTimeoutMillis());
        AtomicReference<Future<?>> taskReference = new AtomicReference<>();
        AtomicBoolean released = new AtomicBoolean(false);
        Runnable release = () -> {
            if (released.compareAndSet(false, true)) {
                aiDoctorService.releaseStream(streamKey);
            }
        };
        Runnable cancel = () -> {
            Future<?> task = taskReference.get();
            if (task != null && !task.isDone()) {
                task.cancel(true);
            }
            release.run();
        };
        emitter.onCompletion(release);
        emitter.onTimeout(() -> {
            cancel.run();
            emitter.complete();
        });
        emitter.onError(error -> cancel.run());
        try {
            taskReference.set(aiDoctorExecutor.submit(() -> {
                try {
                    aiDoctorService.stream(prepared, emitter);
                } finally {
                    release.run();
                }
            }));
        } catch (RuntimeException exception) {
            release.run();
            throw exception;
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }
}
