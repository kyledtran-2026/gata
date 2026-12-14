package net.peaxy.gata.intake.source;

import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The connectors in this build, by source type. */
@Component
public class SourceConnectors {

    private final Map<SourceType, SourceConnector> byType = new EnumMap<>(SourceType.class);

    public SourceConnectors(List<SourceConnector> connectors) {
        for (SourceConnector c : connectors) {
            if (c.type() == SourceType.UPLOAD) {
                throw new IllegalStateException("UPLOAD is pushed by the API and has no connector: " + c);
            }
            SourceConnector previous = byType.put(c.type(), c);
            if (previous != null) {
                throw new IllegalStateException("Two connectors for " + c.type() + ": " + previous + ", " + c);
            }
        }
    }

    public SourceConnector require(SourceType type) {
        SourceConnector connector = byType.get(type);
        if (connector == null) {
            throw new SourceException.Misconfigured("No connector for " + type + " in this build; available: " + byType.keySet());
        }
        return connector;
    }

    public Set<SourceType> types() {
        return byType.keySet();
    }
}
