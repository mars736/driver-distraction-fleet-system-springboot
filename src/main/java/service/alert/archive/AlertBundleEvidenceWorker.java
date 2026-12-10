package service.alert.archive;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mapper.AlertBundleMapper;
import mapper.AlertTimelineMapper;
import mapper.AlertVideoEvidenceMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import service.alert.KeyFrameStore;
import service.alert.evidence.AlertVideoEvidence.Status;
import video.evidence.VideoEvidenceProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "alert.archive.enabled", havingValue = "true")
class AlertBundleEvidenceWorker {
    private final AlertArchiveProperties archive;
    private final VideoEvidenceProperties videoProperties;
    private final AlertBundleMapper bundles;
    private final AlertTimelineMapper timeline;
    private final AlertVideoEvidenceMapper videos;
    private final KeyFrameStore frames;
    private final TransactionTemplate transactions;
    private final WebHdfsArchiveClient hdfs;
    private final ObjectMapper json;
    private ScheduledExecutorService executor;

    @PostConstruct
    void start() {
        if (archive.getFleetDirectory() == null) { return; }
        executor = Executors.newSingleThreadScheduledExecutor(task -> {
            var thread = new Thread(task, "alert-hdfs-bundle-evidence");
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
            runOnce(LocalDateTime.now(AlertArchiveQueue.ZONE));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ex) {
            log.warn("告警证据归档扫描失败，异常类型={}", ex.getClass().getSimpleName());
        }
    }

    void runOnce(LocalDateTime at) throws InterruptedException {
        String token = UUID.randomUUID().toString();
        var location = transactions.execute(tx -> {
            var candidate = bundles.lockDue(at);
            if (candidate != null) { bundles.lease(candidate.alertId(), token, at.plusMinutes(2)); }
            return candidate;
        });
        if (location == null) { return; }

        long id = location.alertId();
        try {
            var video = videos.find(id);
            var path = location.path(archive.getFleetDirectory());
            int mask = archiveFrame(path, token, 0, location.keyFramePath());
            for (var item : timeline.list(id)) {
                mask |= archiveFrame(path, token, item.frameOffset(), item.keyFramePath());
            }

            if (video != null && video.status() == Status.PROCESSING) {
                bundles.retry(id, token, at.plusSeconds(15));
                return;
            }

            String videoStatus = video == null ? "UNAVAILABLE" : video.status().name();
            if (video != null && (video.status() == Status.READY || video.status() == Status.PARTIAL)) {
                if (video.byteSize() == null || video.byteSize() <= 0 || video.byteSize() > 16 * 1024 * 1024) {
                    throw new IOException("视频证据元数据长度无效");
                }
                if (hdfs.readBundleVideo(path, video.byteSize()) == null) {
                    byte[] old = hdfs.readNumericBundleVideo(path, video.byteSize());
                    if (old == null) {
                        old = hdfs.readLegacyEvidenceIfPresent(videoProperties.getDirectory(), id,
                                path.date(), video.byteSize());
                    }
                    if (old == null) {
                        videoStatus = "MISSING";
                    } else {
                        hdfs.publishBundleVideo(path, token, old);
                    }
                }
            }
            var manifest = json.createObjectNode();
            manifest.put("alertId", id);
            manifest.put("videoStatus", videoStatus);
            var frameStatus = manifest.putObject("keyframes");
            for (int offset = -1; offset <= 1; offset++) {
                frameStatus.put(AlertBundlePath.frameFile(offset),
                        AlertBundleAccess.hasFrame(mask, offset) ? "READY" : "MISSING");
            }
            hdfs.publishBundleManifest(path, token, json.writeValueAsBytes(manifest));
            bundles.finish(id, token, LocalDateTime.now(AlertArchiveQueue.ZONE), mask);
        } catch (IOException | RuntimeException ex) {
            bundles.retry(id, token, LocalDateTime.now(AlertArchiveQueue.ZONE).plusMinutes(1));
            log.warn("告警证据归档等待重试，alertId={}，异常类型={}", id, ex.getClass().getSimpleName());
        }
    }

    private int archiveFrame(AlertBundlePath path, String token, int offset, String relative)
            throws IOException, InterruptedException {
        var file = frames.findReadable(relative);
        if (file == null) {
            if (hdfs.readBundleFrame(path, offset) != null) { return 1 << (offset + 1); }
            byte[] old = hdfs.readNumericBundleFrame(path, offset);
            if (old == null) { return 0; }
            hdfs.publishBundleFrame(path, offset, token, old);
            return 1 << (offset + 1);
        }
        long length = Files.size(file);
        if (length <= 0 || length > 1024 * 1024) { return 0; }
        hdfs.publishBundleFrame(path, offset, token, Files.readAllBytes(file));
        return 1 << (offset + 1);
    }
}
