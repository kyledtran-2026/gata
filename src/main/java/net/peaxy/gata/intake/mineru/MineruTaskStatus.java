package net.peaxy.gata.intake.mineru;

/**
 * State of a submitted document, from the file entry of MinerU 4's {@code GET /v1/tasks/{id}}.
 * GATA submits one file per task, so the file's state is the task's.
 */
public enum MineruTaskStatus {
    PENDING, PROCESSING, COMPLETED, FAILED;

    /**
     * {@code waiting-file} only shows while GATA uploads; a task is stored on the run after its
     * upload, so a resumed run never polls one in that state for long.
     */
    static MineruTaskStatus parse(String value) {
        return switch (value == null ? "" : value) {
            case "waiting-file", "pending" -> PENDING;
            case "running" -> PROCESSING;
            case "completed" -> COMPLETED;
            case "failed", "canceled" -> FAILED;
            default -> throw new MineruException.Protocol("Unknown MinerU file status '" + value + "'");
        };
    }
}
