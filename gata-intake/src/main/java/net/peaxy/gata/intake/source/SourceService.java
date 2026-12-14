package net.peaxy.gata.intake.source;

import net.peaxy.gata.intake.ingestion.IngestionService;
import net.peaxy.gata.intake.ingestion.model.ProjectRef;
import net.peaxy.gata.intake.source.SourceApi.SourceRequest;
import net.peaxy.gata.intake.source.SourceApi.SourceView;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Creating, changing and deleting sources, and turning a source row into the config its connector
 * reads. Every change is validated by the connector before it is stored, so a source in the table
 * was usable when it was saved.
 */
@Service
@EnableConfigurationProperties(SourceProperties.class)
public class SourceService {

    private static final Logger LOG = LoggerFactory.getLogger(SourceService.class);
    private static final Pattern SECRET_REF = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");
    private static final Duration MIN_INTERVAL = Duration.ofMinutes(1);
    private static final int MAX_NAME = 200;

    private final SourceRepository repository;
    private final SourceConnectors connectors;
    private final IngestionService ingestion;
    private final Environment environment;

    public SourceService(SourceRepository repository, SourceConnectors connectors, IngestionService ingestion,
                         Environment environment) {
        this.repository = repository;
        this.connectors = connectors;
        this.ingestion = ingestion;
        this.environment = environment;
    }

    public List<SourceView> list(UUID projectId) {
        requireProject(projectId);
        return views(repository.list(projectId));
    }

    public SourceView get(UUID sourceId) {
        return views(List.of(require(sourceId))).getFirst();
    }

    public SourceView create(UUID projectId, SourceRequest request) {
        ProjectRef project = requireProject(projectId);
        SourceType type = type(request.type());
        if (!type.pulled()) {
            throw new SourceException.Misconfigured("The UPLOAD source is created by the first upload to the project");
        }
        Valid valid = validate(project, null, type, request);
        try {
            SourceRow row = repository.insert(projectId, type, valid.name(), valid.config(), valid.secretRef(), valid.interval());
            LOG.info("Source {} ({} {}) created in project {}", row.id(), type, row.name(), projectId);
            return get(row.id());
        } catch (DuplicateKeyException e) {
            throw new SourceException.InvalidState("Project " + projectId + " already has a source named " + valid.name());
        }
    }

    public SourceView update(UUID sourceId, SourceRequest request) {
        SourceRow current = require(sourceId);
        if (!current.type().pulled()) {
            throw new SourceException.InvalidState("The upload source has no settings to change");
        }
        if (request.type() != null && type(request.type()) != current.type()) {
            throw new SourceException.Misconfigured("The type of a source cannot change; create a new source instead");
        }
        Valid valid = validate(requireProject(current.projectId()), sourceId, current.type(), request);
        try {
            repository.update(sourceId, valid.name(), valid.config(), valid.secretRef(), valid.interval())
                    .orElseThrow(() -> new SourceException.NotFound(sourceId));
        } catch (DuplicateKeyException e) {
            throw new SourceException.InvalidState("Project " + current.projectId() + " already has a source named " + valid.name());
        }
        LOG.info("Source {} changed", sourceId);
        return get(sourceId);
    }

    /** Soft deletes a pulled source and retires its documents as MANUAL. Returns the documents retired. */
    public int delete(UUID sourceId) {
        SourceRow current = require(sourceId);
        if (!current.type().pulled()) {
            throw new SourceException.InvalidState("The upload source cannot be deleted; retire its documents instead");
        }
        int retired = repository.softDelete(sourceId).orElseThrow(() -> new SourceException.NotFound(sourceId));
        LOG.info("Source {} deleted; {} documents retired", sourceId, retired);
        return retired;
    }

    public SourceRow require(UUID sourceId) {
        return repository.find(sourceId).orElseThrow(() -> new SourceException.NotFound(sourceId));
    }

    /** The source's config with its credential resolved, as its connector reads it. */
    public SourceConfig config(SourceRow source) {
        return new SourceConfig(source.id(), requireProject(source.projectId()), source.config(), secret(source.secretRef()));
    }

    // ---------------------------------------------------------------- validation

    private record Valid(String name, Map<String, Object> config, @Nullable String secretRef, @Nullable Duration interval) {
    }

    private Valid validate(ProjectRef project, @Nullable UUID sourceId, SourceType type, SourceRequest request) {
        String name = request.name() == null ? "" : request.name().strip();
        if (name.isEmpty()) {
            throw new SourceException.Misconfigured("name is required");
        }
        if (name.length() > MAX_NAME) {
            throw new SourceException.Misconfigured("name is longer than " + MAX_NAME + " characters");
        }
        Map<String, Object> config = request.config() == null ? Map.of() : request.config();
        String secretRef = request.secretRef() == null || request.secretRef().isBlank() ? null : request.secretRef().strip();
        if (secretRef != null && !SECRET_REF.matcher(secretRef).matches()) {
            throw new SourceException.Misconfigured("secretRef must be the name of an environment variable, such as "
                    + "GATA_SOURCE_CONFLUENCE_TOKEN; never the credential itself");
        }
        Duration interval = interval(request.syncInterval());
        SourceConnector connector = connectors.require(type);
        connector.validate(new SourceConfig(sourceId, project, config, secret(secretRef)));
        return new Valid(name, config, secretRef, interval);
    }

    private static SourceType type(@Nullable String value) {
        if (value == null || value.isBlank()) {
            throw new SourceException.Misconfigured("type is required");
        }
        try {
            return SourceType.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new SourceException.Misconfigured("Unknown source type " + value + "; known: " + List.of(SourceType.values()));
        }
    }

    private static @Nullable Duration interval(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Duration interval;
        try {
            interval = Duration.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw new SourceException.Misconfigured("syncInterval must be an ISO-8601 duration such as PT1H, not " + value);
        }
        if (interval.compareTo(MIN_INTERVAL) < 0) {
            throw new SourceException.Misconfigured("syncInterval must be at least " + MIN_INTERVAL + ", not " + interval);
        }
        return interval;
    }

    /** Reads the credential from the environment (or any Spring property source, such as deploy/.env). */
    private @Nullable String secret(@Nullable String secretRef) {
        if (secretRef == null) {
            return null;
        }
        String value = environment.getProperty(secretRef);
        if (value == null || value.isBlank()) {
            throw new SourceException.Misconfigured("secretRef names " + secretRef + ", which is not set in this "
                    + "instance's environment");
        }
        return value;
    }

    private ProjectRef requireProject(UUID projectId) {
        return ingestion.project(projectId).orElseThrow(() -> new SourceException.ProjectNotFound(projectId));
    }

    // ---------------------------------------------------------------- views

    private List<SourceView> views(List<SourceRow> rows) {
        List<UUID> ids = rows.stream().map(SourceRow::id).toList();
        Map<UUID, SourceRepository.DocumentCounts> counts = repository.documentCounts(ids);
        Map<UUID, SyncRow> lastSyncs = repository.lastSyncs(ids);
        Instant now = Instant.now();
        return rows.stream().map(r -> {
            SourceRepository.DocumentCounts c = counts.get(r.id());
            return new SourceView(r.id(), r.projectId(), r.type(), r.name(), location(r), r.config(), r.secretRef(),
                    r.syncInterval() == null ? null : r.syncInterval().toString(), r.nextSyncAt(), r.syncing(now),
                    c.active(), c.retired(), lastSyncs.get(r.id()));
        }).toList();
    }

    /** The connector's location for the source, built without the credential; null when it has none or cannot say. */
    private @Nullable String location(SourceRow source) {
        if (!source.type().pulled()) {
            return null;
        }
        try {
            ProjectRef project = requireProject(source.projectId());
            return connectors.require(source.type()).location(new SourceConfig(source.id(), project, source.config(), null));
        } catch (SourceException e) {
            return null;
        }
    }
}
