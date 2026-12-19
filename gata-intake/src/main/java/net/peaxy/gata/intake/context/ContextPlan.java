package net.peaxy.gata.intake.context;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.chunking.GenerationStatus;
import net.peaxy.gata.intake.chunking.ChunkText;
import net.peaxy.gata.intake.ingestion.step.Refresh;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What step 500 does with each chunk of a run: keep its context line, remove it, or get one (copied
 * from an earlier run of the document, or written by the model). Pure, so every rule is tested
 * without a database or a model.
 *
 * <ul>
 * <li>A chunk not selected (step off, another kind, too short) loses any line it has: its header
 *     goes back to the base header step 400 wrote.</li>
 * <li>A selected chunk keeps a DONE line unless the refresh says to redo it (STALE: another model
 *     or prompt version; ALL: written before the refresh was requested).</li>
 * <li>A FAILED line is tried again on every execution, as other model results are.</li>
 * <li>The rest get a line. The base header is the stored one when the chunk has a row, else the
 *     header as step 400 wrote it.</li>
 * </ul>
 */
public final class ContextPlan {

    /** A chunk's stored context row. */
    public record Stored(String baseHeader, GenerationStatus status, @Nullable String context, @Nullable String model,
                         @Nullable String promptVersion, @Nullable Instant created) {
    }

    /** A chunk of the run as the plan sees it. */
    public record Chunk(UUID chunkId, int ordinal, int sectionNo, ChunkKind kind, String header, String text,
                        int textTokens, @Nullable Stored stored) {

        public String baseHeader() {
            return stored == null ? header : stored.baseHeader();
        }
    }

    /** A chunk that needs a line, with what the model is shown. */
    public record Todo(Chunk chunk, String baseHeader, String baseSha256, @Nullable String opening) {
    }

    public record Plan(List<Chunk> restore, List<Chunk> keep, List<Todo> todo, int selected, int redone) {
    }

    private ContextPlan() {
    }

    public static Plan of(List<Chunk> chunks, ContextProperties props, Refresh refresh, String model,
                          String promptVersion) {
        Map<Integer, Chunk> openers = new HashMap<>();
        for (Chunk c : chunks) {
            openers.merge(c.sectionNo(), c, (a, b) -> a.ordinal() <= b.ordinal() ? a : b);
        }
        List<Chunk> restore = new ArrayList<>();
        List<Chunk> keep = new ArrayList<>();
        List<Todo> todo = new ArrayList<>();
        int selected = 0;
        int redone = 0;
        for (Chunk c : chunks) {
            boolean wanted = props.enabled() && props.selects(c.kind()) && c.textTokens() >= props.minTokens();
            Stored s = c.stored();
            if (!wanted) {
                if (s != null) {
                    restore.add(c);
                }
                continue;
            }
            selected++;
            if (s != null && s.status() == GenerationStatus.DONE
                    && !refresh.redo(s.model(), s.promptVersion(), s.created(), model, promptVersion)) {
                keep.add(c);
                continue;
            }
            if (s != null) {
                redone++;
            }
            Chunk opener = openers.get(c.sectionNo());
            String opening = opener == null || opener.ordinal() == c.ordinal() ? null
                    : cut(opener.text(), props.openingChars());
            String base = c.baseHeader();
            todo.add(new Todo(c, base, ChunkText.embedSha256(base, c.text()), opening));
        }
        return new Plan(restore, keep, todo, selected, redone);
    }

    /** The header with the line: base header, then the line on its own row. */
    public static String header(String baseHeader, @Nullable String context) {
        if (context == null || context.isBlank()) {
            return baseHeader;
        }
        return baseHeader.isEmpty() ? context : baseHeader + "\n" + context;
    }

    /** The first {@code max} characters, cut at a space. */
    static String cut(String text, int max) {
        String t = text.strip();
        if (t.length() <= max) {
            return t;
        }
        int space = t.lastIndexOf(' ', max);
        return t.substring(0, space > max / 2 ? space : max).strip() + " ...";
    }
}
