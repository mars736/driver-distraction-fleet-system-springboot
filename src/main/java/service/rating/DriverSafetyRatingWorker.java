package service.rating;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mapper.DriverSafetyRatingMapper;
import mapper.TransportOrderMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import service.alert.archive.AlertArchiveProperties;
import service.alert.archive.WebHdfsArchiveClient;
import service.rating.DriverSafetyRating.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static service.rating.DriverSafetyRating.RULE_VERSION;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "driver-safety-rating.enabled", havingValue = "true")
public class DriverSafetyRatingWorker {
    private static final int MAX_DATA_BYTES = 16 * 1024 * 1024;
    private final DriverSafetyRatingStore store;
    private final DriverSafetyRatingMapper mapper;
    private final DriverSafetyRatingProperties properties;
    private final AlertArchiveProperties archive;
    private final WebHdfsArchiveClient hdfs;
    private final ObjectMapper json;
    private final TransportOrderMapper orders;
    private ScheduledExecutorService executor;

    @PostConstruct
    void start() {
        if (properties.getDirectory() == null || !properties.getDirectory().matches("(?:/[A-Za-z0-9_-]+)+")) {
            throw new IllegalArgumentException("HDFS 评级工作目录无效");
        }
        executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "driver-safety-rating");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::tick, 3, 3, TimeUnit.SECONDS);
    }

    @PreDestroy
    void stop() {
        if (executor != null) { executor.shutdownNow(); }
    }

    private void tick() {
        try {
            runOnce(DriverSafetyRatingStore.now());
            migrateDispatchHistory();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException ex) {
            log.warn("长期安全评级任务等待下一轮，异常类型={}", ex.getClass().getSimpleName());
        }
    }

    void migrateDispatchHistory() throws IOException, InterruptedException {
        for (var row : orders.legacyDispatchRatings()) {
            String path = "dispatch-history/legacy/task-" + String.format(java.util.Locale.ROOT, "%08d", row.taskId()) + ".json";
            hdfs.publishRatingDocument(properties.getDirectory(), path, json.writeValueAsBytes(row.rating()));
            orders.registerLegacyDispatchRating(row.taskId(), path);
        }
    }

    void runOnce(LocalDateTime now) throws IOException, InterruptedException {
        Batch batch = store.next(now);
        if (batch == null) { return; }
        if (!now.isBefore(batch.dataAsOf().plusHours(6))) {
            store.fail(batch.id(), "评级批次超时，请检查告警归档或 YARN 后手动重算");
            return;
        }
        try {
            if (batch.status() == Status.PENDING) {
                if (store.freeze(batch, now)) { export(store.get(batch.id())); }
                return;
            }
            complete(batch, now);
        } catch (IllegalArgumentException ex) {
            store.fail(batch.id(), "评级快照或 YARN 结果校验失败");
            log.warn("长期评级数据校验失败，batchId={}，说明={}", batch.id(), ex.getMessage());
        }
    }

    private void export(Batch batch) throws IOException, InterruptedException {
        String id = batch.id();
        String manifest = mapper.loadFiles(id).stream().map(file -> archive.getDirectory() + "/date="
                + file.partitionDate() + "/batch-" + file.id() + ".jsonl").collect(Collectors.joining("\n"));
        String roster = mapper.loadRoster(id).stream().map(driver -> driver.driverId() + "\t" + driver.registeredAt()
                + "\t" + driver.hasDrivingHistory() + "\t" + RatingPaths.component(driver.fleetNo())
                + "\t" + RatingPaths.component(driver.username()) + "\t" + driver.inputVersion())
                .collect(Collectors.joining("\n"));
        String path = batch.hdfsPath();
        write(path, "source-manifest.txt", manifest);
        write(path, "roster.tsv", roster);
        write(path, "request.json", """
                {"batchId":"%s","dataAsOf":"%s","ruleVersion":"%s","scope":"%s"}"""
                .formatted(id, batch.dataAsOf(), RULE_VERSION, batch.targetDriverId() == null ? "FULL" : "DRIVER"));
        write(path, "ready.ok", "ready");
        mapper.running(id);
    }

    private void complete(Batch batch, LocalDateTime now) throws IOException, InterruptedException {
        String id = batch.id();
        String path = batch.hdfsPath();
        if (path == null) {
            store.fail(id, "旧版批次需使用新格式重新发起");
            return;
        }
        String outcome = read(path, "outcome.json", 1024);
        if (outcome == null) {
            String one = application(read(path, "stage1-job.txt", 128));
            String two = application(read(path, "stage2-job.txt", 128));
            if (one != null || two != null) { mapper.progress(id, one, two); }
            return;
        }
        var row = json.readTree(outcome);
        if (!row.path("attempt").asText().matches("attempt-[0-9]{3,}")) {
            throw new IllegalArgumentException("作业状态文件格式无效");
        }
        String one = application(row.path("stage1ApplicationId").asText());
        String two = application(row.path("stage2ApplicationId").asText());
        if ("FAILED".equals(row.path("status").asText())) {
            mapper.progress(id, one, two);
            store.fail(id, "YARN 评级作业失败，请按作业 ID 检查日志后手动重算");
            return;
        }
        if (!"SUCCEEDED".equals(row.path("status").asText()) || one == null || two == null) {
            throw new IllegalArgumentException("作业成功状态或作业 ID 缺失");
        }
        store.publish(id, one, two, now);
    }

    private static String application(String raw) {
        if (raw == null || "-".equals(raw.strip())) { return null; }
        String id = raw.strip();
        if (!id.matches("application_[0-9]+_[0-9]+")) { throw new IllegalArgumentException("YARN 作业编号无效"); }
        return id;
    }

    private void write(String id, String name, String content) throws IOException, InterruptedException {
        byte[] payload = (content.isEmpty() ? content : content + "\n").getBytes(StandardCharsets.UTF_8);
        if (payload.length > MAX_DATA_BYTES) { throw new IllegalArgumentException("单个评级快照文件超限"); }
        hdfs.publishRatingDocument(properties.getDirectory(), id + "/" + name, payload);
    }

    private String read(String id, String name, int limit) throws IOException, InterruptedException {
        byte[] bytes = hdfs.readRatingDocument(properties.getDirectory(), id + "/" + name, limit);
        return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
    }
}
