package service.rating;

import common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import mapper.DriverSafetyRatingMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import service.alert.archive.AlertArchiveProperties;
import service.rating.DriverSafetyRating.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static service.rating.DriverSafetyRating.RULE_VERSION;

@Service
@RequiredArgsConstructor
public class DriverSafetyRatingStore {
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final int LIMIT = 100_000;
    private final DriverSafetyRatingProperties properties;
    private final AlertArchiveProperties archive;
    private final DriverSafetyRatingMapper mapper;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Batch manual() {
        if (!properties.isEnabled()) { throw new BusinessException(503, "长期安全评级作业未启用"); }
        lock();
        if (mapper.active() != null) { throw new BusinessException(409, "已有长期安全评级批次在执行"); }
        return create(now(), null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Batch next(LocalDateTime now) {
        lock();
        Batch active = mapper.active();
        if (active != null) { return active; }
        mapper.enqueueUnrated(now);
        LocalDate day = dayAt(now);
        if (!mapper.hasDay(day)) { return create(now, day, null); }
        Long driver = mapper.nextRefresh(now, archive.getFleetDirectory() != null);
        return driver == null ? null : create(now, null, driver);
    }

    private Batch create(LocalDateTime at, LocalDate day, Long driver) {
        String id = UUID.randomUUID().toString();
        mapper.create(id, at, day, driver, RULE_VERSION);
        mapper.setActive(id);
        return mapper.find(id);
    }

    public Batch get(String id) {
        Batch batch = mapper.find(id);
        if (batch == null) { throw new BusinessException(404, "长期安全评级批次不存在"); }
        return batch;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public boolean freeze(Batch expected, LocalDateTime now) {
        lock();
        Batch batch = mapper.active();
        if (batch == null || !expected.id().equals(batch.id()) || batch.status() != Status.PENDING) { return false; }
        if (batch.frozenAt() != null) { return true; }
        Long driver = batch.targetDriverId();
        if (!mapper.backfillComplete() || mapper.hasPendingArchive(batch.dataAsOf(), driver)
                || (archive.getFleetDirectory() != null && mapper.hasPendingFleetArchive(batch.dataAsOf(), driver))) {
            return false;
        }

        var roster = mapper.rosterAt(batch.dataAsOf(), driver);
        if (driver != null && roster.isEmpty()) {
            failActive(batch, "本批次的司机已不存在或没有所属车队");
            return false;
        }
        var files = mapper.archivedFiles(batch.dataAsOf(), driver);
        if (roster.size() > LIMIT || files.size() > LIMIT) {
            throw new IllegalArgumentException("评级快照超过 100000 名司机或归档文件");
        }
        forChunks(roster, rows -> mapper.saveRoster(batch.id(), rows));
        forChunks(files, rows -> mapper.saveFiles(batch.id(), rows));
        if (RULE_VERSION.equals(batch.ruleVersion())) {
            var intervals = mapper.taskIntervalsAt(batch.id(), batch.dataAsOf(), LIMIT + 1);
            if (intervals.size() > LIMIT) { throw new IllegalArgumentException("评级快照超过 100000 段运输行驶区间"); }
            forChunks(intervals, rows -> mapper.saveTaskIntervals(batch.id(), rows));
        }
        mapper.freeze(batch.id(), now, RatingPaths.batch(batch.dataAsOf(), driver == null ? null : roster.getFirst()));
        return true;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void publish(String id, String stage1, String stage2, LocalDateTime now) {
        lock();
        Batch batch = mapper.active();
        if (batch == null || !batch.id().equals(id) || batch.status() != Status.RUNNING) { return; }
        mapper.progress(id, stage1, stage2);
        mapper.published(id, now);
        mapper.completeRefresh(id, batch.dataAsOf());
        mapper.setActive(null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void fail(String id, String message) {
        lock();
        Batch batch = mapper.active();
        if (batch == null || !batch.id().equals(id)) { return; }
        failActive(batch, message);
    }

    private void failActive(Batch batch, String message) {
        mapper.failed(batch.id(), message);
        if (batch.targetDriverId() != null) { mapper.postponeRefresh(batch.targetDriverId(), now().plusMinutes(1)); }
        mapper.setActive(null);
    }

    private void lock() {
        if (mapper.lockControl() == null) { throw new IllegalStateException("长期评级控制行尚未迁移"); }
    }

    static LocalDate dayAt(LocalDateTime now) {
        var day = now.toLocalDate();
        return now.isBefore(day.atTime(2, 0)) ? day.minusDays(1) : day;
    }

    static LocalDateTime now() { return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MILLIS); }

    private static <T> void forChunks(List<T> rows, Consumer<List<T>> consumer) {
        for (int start = 0; start < rows.size(); start += 250) {
            consumer.accept(rows.subList(start, Math.min(start + 250, rows.size())));
        }
    }
}
