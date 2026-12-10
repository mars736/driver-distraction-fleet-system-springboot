package service.rating;

import com.fasterxml.jackson.databind.ObjectMapper;
import common.exception.BusinessException;
import entity.User;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import mapper.DriverSafetyRatingMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import service.alert.archive.WebHdfsArchiveClient;
import service.rating.DriverSafetyRating.MySafetyRatingView;
import service.rating.DriverSafetyRating.PublishedRating;
import service.rating.DriverSafetyRating.RatingOwner;
import service.rating.DriverSafetyRating.SafetyRatingView;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import static service.rating.DriverSafetyRating.LEGACY_RULE_VERSION;
import static service.rating.DriverSafetyRating.RULE_VERSION;

@Slf4j
@Service
@RequiredArgsConstructor
public class HdfsDriverRatings {
    private static final int LIMIT = 8192;
    private final DriverSafetyRatingProperties properties;
    private final DriverSafetyRatingMapper mapper;
    private final ObjectProvider<WebHdfsArchiveClient> hdfs;
    private final ObjectMapper json;
    private final ExecutorService reads = Executors.newFixedThreadPool(12, Thread.ofVirtual().factory());

    public record Reading(PublishedRating rating, boolean updating) {
        public SafetyRatingView view() {
            return rating.view(updating);
        }
    }

    public void attach(List<User> users) {
        var scores = current(users.stream().map(User::getId).toList());
        users.forEach(user -> {
            var reading = scores.get(user.getId());
            user.setSafetyRating(reading == null ? null : reading.view());
        });
    }

    public void refreshIdentity(long driverId) {
        if (properties.isEnabled()) { mapper.requestForDriver(driverId, DriverSafetyRatingStore.now()); }
    }

    public Map<Long, Reading> current(List<Long> ids) {
        if (!properties.isEnabled() || ids.isEmpty()) { return Map.of(); }
        var futures = mapper.ratingOwners(ids).stream()
                .map(owner -> CompletableFuture.supplyAsync(() -> current(owner), reads)).toList();
        return futures.stream().map(CompletableFuture::join)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toMap(row -> row.rating().driverId(), row -> row));
    }

    public Reading current(long driverId) {
        if (!properties.isEnabled()) { return null; }
        return mapper.ratingOwners(List.of(driverId)).stream().findFirst().map(this::current).orElse(null);
    }

    public MySafetyRatingView mine(long driverId) {
        if (!properties.isEnabled()) { return null; }
        return mapper.ratingOwners(List.of(driverId)).stream().findFirst()
                .map(owner -> current(owner, true))
                .map(reading -> reading.rating().myView(reading.updating()))
                .orElse(null);
    }

    private Reading current(RatingOwner owner) {
        return current(owner, false);
    }

    private Reading current(RatingOwner owner, boolean mustRead) {
        try {
            String directory = "drivers/" + RatingPaths.component(owner.fleetNo()) + "/" + RatingPaths.component(owner.username());
            var document = read(directory + "/current.json", PublishedRating.class);
            if (document == null) { return null; }
            if (document.driverId() != owner.driverId() || !owner.fleetNo().equals(document.fleetNo())
                    || !owner.username().equals(document.username()) || document.batchId() == null
                    || document.score() == null || document.level() == null || document.dataAsOf() == null
                    || document.publishedAt() == null || document.score().signum() < 0
                    || document.score().compareTo(BigDecimal.valueOf(100)) > 0
                    || document.historyPath() == null || !document.historyPath().startsWith(directory + "/history/")
                    || !validRule(document)) {
                throw new IOException("评级结果身份或字段无效");
            }
            return new Reading(document, document.inputVersion() < owner.inputVersion());
        } catch (IOException | IllegalArgumentException ex) {
            log.warn("无法读取司机长期评级，driverId={}，异常类型={}", owner.driverId(), ex.getClass().getSimpleName());
            if (mustRead) { throw new BusinessException(503, "长期安全评级暂不可用，请稍后重试"); }
            return null;
        }
    }

    private static boolean validRule(PublishedRating document) {
        if (LEGACY_RULE_VERSION.equals(document.ruleVersion())) { return true; }
        Integer bonus = document.safeDrivingBonus();
        Integer progress = document.safeDrivingProgress();
        return RULE_VERSION.equals(document.ruleVersion()) && bonus != null && bonus >= 0 && bonus <= 10
                && progress != null && progress >= 0 && progress <= 4;
    }

    public SafetyRatingView history(String path) {
        try {
            return read(path, SafetyRatingView.class);
        } catch (IOException | IllegalArgumentException ex) {
            log.warn("无法读取派单评级历史，异常类型={}", ex.getClass().getSimpleName());
            return null;
        }
    }

    private <T> T read(String path, Class<T> type) throws IOException {
        WebHdfsArchiveClient client = hdfs.getIfAvailable();
        if (client == null) { throw new IOException("长期评级存储未连接"); }
        try {
            byte[] data = client.readRatingDocument(properties.getDirectory(), path, LIMIT);
            if (data == null) { return null; }
            T document = json.readerFor(type)
                    .without(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(data);
            if (document == null) { throw new IOException("长期评级文档内容无效"); }
            return document;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("评级读取被中断", ex);
        }
    }

    @PreDestroy
    void close() { reads.shutdownNow(); }
}
