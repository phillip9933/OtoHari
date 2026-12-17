package app.droppedneedle.mobile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One scan's unambiguous endpoints. Keep the shipping transport types package-private. */
public final class SpeakerDirectory {
    final Map<String, DlnaRenderer> rooms;

    SpeakerDirectory(List<DlnaRenderer> found) {
        Map<String, DlnaRenderer> unique = new LinkedHashMap<>();
        for (DlnaRenderer device : DlnaDiscovery.uniqueOutputs(found)) unique.put(device.key, device);
        rooms = Collections.unmodifiableMap(unique);
    }
}
