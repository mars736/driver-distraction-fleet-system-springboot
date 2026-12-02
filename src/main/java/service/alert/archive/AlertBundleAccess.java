package service.alert.archive;

import lombok.RequiredArgsConstructor;
import mapper.AlertBundleMapper;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AlertBundleAccess {
    private final AlertArchiveProperties properties;
    private final AlertBundleMapper mapper;

    public AlertBundlePath location(long alertId) {
        String root = properties.getFleetDirectory();
        if (root == null) { return null; }
        var location = mapper.location(alertId);
        return location == null ? null : location.path(root);
    }

    public int archivedFrames(long alertId) {
        if (properties.getFleetDirectory() == null) { return 0; }
        Integer mask = mapper.archivedFrames(alertId);
        return mask == null ? 0 : mask;
    }

    public static boolean hasFrame(int mask, int offset) {
        return (mask & (1 << (offset + 1))) != 0;
    }
}
