package net.peaxy.gata.intake.mineru;

import java.net.URI;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * A task accepted by MinerU and the base URL that owns it. Both are stored on the ingestion run
 * ({@code mineru_task_id}, {@code mineru_instance}) so polling can resume after a restart.
 */
public record MineruTask(String taskId, URI baseUrl) {

    // The id is placed in URL paths, so only plain characters are accepted.
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._-]{1,200}");

    public MineruTask {
        Objects.requireNonNull(baseUrl, "baseUrl");
        if (taskId == null || !SAFE_ID.matcher(taskId).matches()) {
            throw new IllegalArgumentException("Invalid MinerU task id: " + taskId);
        }
    }
}
