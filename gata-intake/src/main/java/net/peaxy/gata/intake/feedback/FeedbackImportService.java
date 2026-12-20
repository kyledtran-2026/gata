package net.peaxy.gata.intake.feedback;

import net.peaxy.gata.core.catalog.Catalogued;
import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.core.release.ManifestVerifier;
import net.peaxy.gata.core.release.ReleaseException;
import net.peaxy.gata.core.release.SigningKeys;
import net.peaxy.gata.core.release.feedback.FeedbackBundle;
import net.peaxy.gata.core.release.feedback.FeedbackManifest;
import net.peaxy.gata.core.release.feedback.FeedbackRecord;
import net.peaxy.gata.core.release.feedback.FeedbackValidator;
import net.peaxy.gata.intake.release.ReleaseApiException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Imports feedback bundles, sideloaded or sent through sync. A bundle is verified (signature),
 * validated against the releases GATA-IN built, checked against the caller, and stored in one
 * transaction; records are keyed by feedbackId, so a bundle or record sent twice is stored once and
 * a lost confirmation is safe to retry.
 */
@Service
public class FeedbackImportService {

    private static final Logger LOG = LoggerFactory.getLogger(FeedbackImportService.class);

    /** How a bundle arrived (gata_feedback_imports.arrived_via). */
    @Catalogued(name = "feedbackArrival", description = "How a feedback bundle reached GATA-IN.",
            columns = "gata_feedback_imports.arrived_via")
    public enum Arrival implements CodedValue {

        SIDELOAD("Sideload",
                "Uploaded through POST /api/v1/feedback with an administrative key."),
        SYNC("Sync",
                "Sent by a GATA-CHAT install through the sync API with its project's sync key.");

        private final String label;
        private final String description;

        Arrival(String label, String description) {
            this.label = label;
            this.description = description;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return description;
        }
    }

    /**
     * @param newRecords      records stored by this import
     * @param alreadyImported records that were stored before, from this bundle or another
     */
    public record ImportResult(UUID bundleId, UUID projectId, int records, int newRecords, int alreadyImported,
                               @Nullable String signedBy) {
    }

    private final FeedbackRepository repository;
    private final FeedbackProperties props;
    private final TransactionTemplate tx;
    private final ManifestVerifier verifier;

    public FeedbackImportService(FeedbackRepository repository, FeedbackProperties props, TransactionTemplate tx) {
        this.repository = repository;
        this.props = props;
        this.tx = tx;
        try {
            this.verifier = new ManifestVerifier(SigningKeys.loadTrusted(props.trustedKeys()), props.requireSignature());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read gata.feedback.trusted-keys", e);
        }
    }

    public long maxSize() {
        return props.maxSize();
    }

    /**
     * Copies an uploaded bundle to a temporary file, refusing one over the size limit; the zip reader
     * needs random access, which a request body does not give.
     */
    public Path spool(InputStream body) throws IOException {
        Path file = Files.createTempFile("feedback-", ".gata.zip");
        try (InputStream in = body; var out = Files.newOutputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                total += n;
                if (total > props.maxSize()) {
                    throw new ReleaseApiException.Invalid("The feedback bundle is larger than " + props.maxSize() + " bytes");
                }
                out.write(buffer, 0, n);
            }
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(file);
            throw e;
        }
        return file;
    }

    /**
     * Imports a bundle sideloaded with an admin API key.
     *
     * @param projectCheck called with the bundle's project once the bundle is verified and validated,
     *                     before anything is stored; it throws to refuse the bundle. The controller
     *                     passes the caller's write check, so a key cannot store feedback for a
     *                     release of a project it does not reach
     * @throws ReleaseException when the bundle is refused: corrupt, unsigned while signatures are
     *                          required, badly signed, or about releases GATA-IN did not build
     */
    public ImportResult sideload(Path file, Consumer<UUID> projectCheck) throws IOException {
        return importBundle(file, Arrival.SIDELOAD, null, null, projectCheck);
    }

    /**
     * Imports a bundle sent through sync. The sync key, not an admin key, is the caller, so the only
     * check is that the bundle is about the sync key's project.
     *
     * @param syncKeyId the key the upload came with
     * @param projectId the only project the bundle may be about (the sync key's)
     * @throws ReleaseException when the bundle is refused: corrupt, unsigned while signatures are
     *                          required, badly signed, or about releases GATA-IN did not build or of another project
     */
    public ImportResult importBundle(Path file, Arrival arrival, @Nullable UUID syncKeyId, @Nullable UUID projectId)
            throws IOException {
        return importBundle(file, arrival, syncKeyId, projectId, bundleProject -> {
        });
    }

    /**
     * Verify, validate, check the project, then store in one transaction. The checks come after
     * validation because the bundle's project is only known from its validated manifest, and
     * before the transaction so a refused bundle stores nothing.
     */
    private ImportResult importBundle(Path file, Arrival arrival, @Nullable UUID syncKeyId,
                                      @Nullable UUID projectId, Consumer<UUID> projectCheck) throws IOException {
        try (FeedbackBundle bundle = FeedbackBundle.open(file)) {
            ManifestVerifier.Verification signed = verifier.verify(bundle);
            FeedbackManifest m = FeedbackValidator.validate(bundle, repository::release);
            if (projectId != null && !projectId.equals(m.projectId())) {
                throw new ReleaseException.UnknownRelease(m.releases().getFirst(),
                        "is not a release of the project this sync key opens");
            }
            projectCheck.accept(m.projectId());
            ImportResult result = tx.execute(status -> {
                if (!repository.insertImport(m, arrival, syncKeyId, signed.keyId())) {
                    return new ImportResult(m.bundleId(), m.projectId(), m.records(), 0, m.records(), signed.keyId());
                }
                int added = 0;
                try (Stream<FeedbackRecord> records = bundle.records()) {
                    for (Iterator<FeedbackRecord> it = records.iterator(); it.hasNext(); ) {
                        if (repository.insertRecord(m.bundleId(), m.projectId(), it.next())) {
                            added++;
                        }
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                repository.setNewRecords(m.bundleId(), added);
                return new ImportResult(m.bundleId(), m.projectId(), m.records(), added, m.records() - added, signed.keyId());
            });
            LOG.info("Feedback bundle {} of project {} ({} via {}): {} records, {} new", m.bundleId(), m.projectId(),
                    m.producer().installId(), arrival, result.records(), result.newRecords());
            return result;
        }
    }

    public FeedbackRepository.Summary summary(UUID releaseId) {
        return repository.summary(releaseId);
    }
}
