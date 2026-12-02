package service.alert.archive;

import com.fasterxml.jackson.databind.ObjectMapper;
import entity.AlertTimelineFrame;
import mapper.AlertBundleMapper;
import mapper.AlertTimelineMapper;
import mapper.AlertVideoEvidenceMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionTemplate;
import service.alert.KeyFrameStore;
import service.alert.evidence.AlertVideoEvidence;
import video.evidence.VideoEvidenceProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AlertBundleEvidenceWorkerTest {
    @TempDir Path upload;

    @Test
    void migratesVideoAndRecordsOnlyAvailableFramesInTheBundle() throws Exception {
        var at = LocalDateTime.of(2026, 12, 1, 9, 0);
        var config = new AlertArchiveProperties();
        config.setFleetDirectory("/fleet-safety/fleets");
        var videoConfig = new VideoEvidenceProperties();
        var location = new AlertBundleMapper.Location(33, 12L, 18L, "F001", "F001D002", at, "alerts/trigger.jpg");

        var frame = new byte[]{1, 2, 3};
        Files.createDirectories(upload.resolve("alerts"));
        Files.write(upload.resolve(location.keyFramePath()), frame);

        var bundles = mock(AlertBundleMapper.class);
        var timeline = mock(AlertTimelineMapper.class);
        var videos = mock(AlertVideoEvidenceMapper.class);
        var transactions = mock(TransactionTemplate.class);
        var hdfs = mock(WebHdfsArchiveClient.class);
        var json = new ObjectMapper();
        when(transactions.execute(any())).thenReturn(location);
        when(timeline.list(33)).thenReturn(List.of(
                new AlertTimelineFrame(-1, at.minusSeconds(1), "alerts/absent.jpg")));
        long captured = at.atZone(AlertArchiveQueue.ZONE).toInstant().toEpochMilli();
        when(videos.find(33)).thenReturn(new AlertVideoEvidence(33, 1, 18, "stream", captured,
                AlertVideoEvidence.Status.PARTIAL, captured - 1000, captured + 1000, 2));
        var legacy = new byte[]{4, 5};
        when(hdfs.readLegacyEvidenceIfPresent(videoConfig.getDirectory(), 33, at.toLocalDate(), 2)).thenReturn(legacy);

        new AlertBundleEvidenceWorker(config, videoConfig, bundles, timeline, videos,
                new KeyFrameStore(upload.toString()), transactions, hdfs, json).runOnce(at.plusMinutes(2));

        var path = location.path(config.getFleetDirectory());
        verify(hdfs).publishBundleFrame(eq(path), eq(0), anyString(), aryEq(frame));
        verify(hdfs).publishBundleVideo(eq(path), anyString(), aryEq(legacy));
        var manifest = ArgumentCaptor.forClass(byte[].class);
        verify(hdfs).publishBundleManifest(eq(path), anyString(), manifest.capture());
        var status = json.readTree(manifest.getValue());
        assertThat(status.path("keyframes").path("02-trigger.jpg").asText()).isEqualTo("READY");
        assertThat(status.path("keyframes").path("01-before.jpg").asText()).isEqualTo("MISSING");
        assertThat(status.path("keyframes").path("03-after.jpg").asText()).isEqualTo("MISSING");
        assertThat(status.path("videoStatus").asText()).isEqualTo("PARTIAL");
        verify(bundles).finish(eq(33L), anyString(), any(), eq(2));
    }
}
