package net.peaxy.gata.intake.ingestion.step;

/**
 * Every pipeline step's id: the one place Java writes the numbers. The ids are the rows of
 * gata_ingestion_steps and the step lists in V1_10__seed_data.sql; SQL names the first and last
 * steps with gata_first_step() and gata_last_step(). StepsTest checks that the three agree.
 *
 * <p>The hundreds digit is the phase, and ids leave gaps, so a step can go between two others or
 * start a new phase without renumbering the rest:
 * <ul>
 * <li>100 intake: the upload itself;</li>
 * <li>200 parsing: MinerU or the authored-file converter, one of the two by document type;</li>
 * <li>300 enrichment before chunking: what chunks are made from (images, table pages, tables);</li>
 * <li>400 chunking;</li>
 * <li>500 and 600 enrichment after chunking: context lines and questions;</li>
 * <li>700 indexing: embedding;</li>
 * <li>1000 completed.</li>
 * </ul>
 *
 * <p>Prose (comments, messages, docs) writes the number, "step 300", so people can match it with
 * the step lists and the status API; code uses these constants.
 */
public final class Steps {

    /** File stored and registered; a run is created standing on it, DONE. No handler runs it. */
    public static final int UPLOAD = 100;
    /** Document parsed by MinerU. */
    public static final int PARSE_MINERU = 200;
    /** Markdown, text, CSV, or spreadsheet converted to a content list. */
    public static final int PARSE_AUTHORED = 210;
    /** Images described by the vision model. */
    public static final int DESCRIBE_IMAGES = 300;
    /** Table pages without usable MinerU rows read again by the vision model. */
    public static final int REREAD_TABLE_PAGES = 310;
    /** Tables classified, normalized, and described by the chat model. */
    public static final int EXTRACT_TABLES = 320;
    /** Document split into retrieval chunks. */
    public static final int CHUNK = 400;
    /** One model-written context line per chunk. */
    public static final int CONTEXT_LINES = 500;
    /** Hypothetical questions per chunk. */
    public static final int QUESTIONS = 600;
    /** Chunks and questions embedded. */
    public static final int EMBED = 700;
    /** The run is complete when it stands on this step, DONE. No handler runs it. */
    public static final int COMPLETED = 1000;

    /** First step of every step list (gata_first_step() in SQL). */
    public static final int FIRST = UPLOAD;
    /** Last step of every step list (gata_last_step() in SQL). */
    public static final int LAST = COMPLETED;

    /**
     * {@link #DESCRIBE_IMAGES} as text, for annotation attributes such as a request parameter's
     * default, which need a String constant. A concatenation of constants is one.
     */
    public static final String DESCRIBE_IMAGES_TEXT = "" + DESCRIBE_IMAGES;

    private Steps() {
    }
}
