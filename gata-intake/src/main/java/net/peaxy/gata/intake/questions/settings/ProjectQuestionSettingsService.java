package net.peaxy.gata.intake.questions.settings;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.ingestion.IngestionRepository;
import net.peaxy.gata.intake.questions.settings.QuestionSettings.Layer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A project's question settings: the middle layer between a document family's own settings and the
 * defaults ({@link QuestionSettings#resolve}).
 *
 * <p>Changing them affects runs whose step 600 has not yet recorded settings, and runs refreshed
 * from step 600 with STALE or ALL; a retry or a FAILED refresh keeps the settings it recorded, as it
 * keeps its question profile. Lowering a count trims existing sets on the next refresh without a
 * model call; raising one regenerates them.
 */
@Service
public class ProjectQuestionSettingsService {

    private static final Logger LOG = LoggerFactory.getLogger(ProjectQuestionSettingsService.class);

    /**
     * The project's settings as sent. Every field may be null (not set); PUT replaces all of them,
     * so a field left out falls back to the defaults. Kinds are named as in extraction profiles.
     */
    public record UpdateRequest(@Nullable Integer perChunk, @Nullable Map<String, Integer> perKind,
                                @Nullable List<String> kinds, @Nullable Integer minTokens) {
    }

    /**
     * @param project   what the project sets
     * @param defaults  the built-in defaults
     * @param effective what a document family that sets nothing gets in this project, as every
     *                  built-in profile does; a family's own settings still come first
     * @param sources   where each effective value comes from (PROJECT or DEFAULT)
     */
    public record SettingsResponse(UUID projectId, QuestionOverrides project, QuestionSettings defaults,
                                   QuestionSettings effective, Map<ChunkKind, Integer> counts,
                                   Map<String, Layer> sources) {
    }

    private final ProjectQuestionSettingsRepository repository;
    private final IngestionRepository ingestion;

    public ProjectQuestionSettingsService(ProjectQuestionSettingsRepository repository, IngestionRepository ingestion) {
        this.repository = repository;
        this.ingestion = ingestion;
    }

    @Transactional(readOnly = true)
    public SettingsResponse get(UUID projectId) {
        requireProject(projectId);
        return response(projectId, repository.find(projectId));
    }

    @Transactional
    public SettingsResponse update(UUID projectId, UpdateRequest request) {
        requireProject(projectId);
        QuestionOverrides settings = overrides(request);
        repository.save(projectId, settings);
        LOG.info("Project {} question settings: {}", projectId, settings);
        return response(projectId, settings);
    }

    /** Removes the project's settings, so families that set nothing get the defaults. */
    @Transactional
    public SettingsResponse clear(UUID projectId) {
        requireProject(projectId);
        repository.save(projectId, QuestionOverrides.NONE);
        LOG.info("Project {} question settings removed", projectId);
        return response(projectId, QuestionOverrides.NONE);
    }

    /**
     * Checks the request completely and lists every problem in one 400, as the profile parser does,
     * so one round of fixes is enough.
     */
    static QuestionOverrides overrides(UpdateRequest request) {
        List<String> problems = new ArrayList<>();
        Integer perChunk = count(request.perChunk(), "perChunk", problems);
        Map<ChunkKind, Integer> perKind = new EnumMap<>(ChunkKind.class);
        if (request.perKind() != null) {
            request.perKind().forEach((name, n) -> {
                ChunkKind kind = kind(name, "perKind." + name, problems);
                if (n == null) {
                    problems.add("perKind." + name + ": must be a whole number");
                    return;
                }
                Integer value = count(n, "perKind." + name, problems);
                if (kind != null && value != null) {
                    perKind.put(kind, value);
                }
            });
        }
        Set<ChunkKind> kinds = null;
        if (request.kinds() != null) {
            if (request.kinds().isEmpty()) {
                problems.add("kinds: must name at least one chunk kind; set perChunk to 0 to turn questions off");
            } else {
                kinds = EnumSet.noneOf(ChunkKind.class);
                for (int i = 0; i < request.kinds().size(); i++) {
                    ChunkKind kind = kind(request.kinds().get(i), "kinds[" + i + "]", problems);
                    if (kind != null) {
                        kinds.add(kind);
                    }
                }
            }
        }
        Integer minTokens = request.minTokens();
        if (minTokens != null && (minTokens < 0 || minTokens > QuestionSettings.MAX_MIN_TOKENS)) {
            problems.add("minTokens: must be between 0 and " + QuestionSettings.MAX_MIN_TOKENS);
        }
        if (!problems.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, String.join("; ", problems));
        }
        return new QuestionOverrides(perChunk, perKind, kinds, minTokens);
    }

    private static @Nullable Integer count(@Nullable Integer n, String path, List<String> problems) {
        if (n != null && (n < 0 || n > QuestionSettings.MAX_PER_CHUNK)) {
            problems.add(path + ": must be between 0 and " + QuestionSettings.MAX_PER_CHUNK);
            return null;
        }
        return n;
    }

    private static @Nullable ChunkKind kind(@Nullable String name, String path, List<String> problems) {
        try {
            return ChunkKind.valueOf(String.valueOf(name).strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            problems.add(path + ": '" + name + "' is not one of " + List.of(ChunkKind.values()));
            return null;
        }
    }

    private SettingsResponse response(UUID projectId, QuestionOverrides project) {
        QuestionSettings.Resolution resolved = QuestionSettings.resolve(QuestionOverrides.NONE, project);
        return new SettingsResponse(projectId, project, QuestionSettings.DEFAULT, resolved.settings(),
                resolved.settings().counts(), resolved.sources());
    }

    private void requireProject(UUID projectId) {
        if (ingestion.findActiveProject(projectId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project " + projectId + " not found");
        }
    }
}
