package local.kdt.gata.mineru;

/** Task states reported by MinerU's GET /tasks/{id}. */
public enum MineruTaskStatus {
    PENDING, PROCESSING, COMPLETED, FAILED;

    static MineruTaskStatus parse(String value) {
        return switch (value == null ? "" : value) {
            case "pending" -> PENDING;
            case "processing" -> PROCESSING;
            case "completed" -> COMPLETED;
            case "failed" -> FAILED;
            default -> throw new MineruException.Protocol("Unknown MinerU task status '" + value + "'");
        };
    }
}
