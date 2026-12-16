package net.peaxy.gata.intake.questions.settings;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.questions.settings.ProjectQuestionSettingsService.UpdateRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Checking a project's question settings request; storage is plain SQL and needs a database. */
class ProjectQuestionSettingsServiceTest {

    @Test
    void readsEveryField() {
        QuestionOverrides o = ProjectQuestionSettingsService.overrides(
                new UpdateRequest(8, Map.of("figure", 3, "TABLE_DESCRIPTION", 2), List.of("TEXT", "figure"), 60));

        assertThat(o).isEqualTo(new QuestionOverrides(8, Map.of(ChunkKind.FIGURE, 3, ChunkKind.TABLE_DESCRIPTION, 2),
                EnumSet.of(ChunkKind.TEXT, ChunkKind.FIGURE), 60));
    }

    @Test
    void anEmptyRequestSetsNothing() {
        assertThat(ProjectQuestionSettingsService.overrides(new UpdateRequest(null, null, null, null)).setsNothing())
                .isTrue();
    }

    @Test
    void listsEveryProblemInOneBadRequest() {
        Map<String, Integer> perKind = new HashMap<>();
        perKind.put("PICTURE", 3);
        perKind.put("FIGURE", 30);
        perKind.put("TEXT", null);

        assertThatThrownBy(() -> ProjectQuestionSettingsService.overrides(
                new UpdateRequest(21, perKind, List.of("TEXT", "PARAGRAPH"), -1)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).contains("perChunk: must be between 0 and 20",
                            "perKind.PICTURE: 'PICTURE' is not one of", "perKind.FIGURE: must be between 0 and 20",
                            "perKind.TEXT: must be a whole number", "kinds[1]: 'PARAGRAPH' is not one of",
                            "minTokens: must be between 0 and 8192");
                });
    }

    @Test
    void refusesAnEmptyKindList() {
        assertThatThrownBy(() -> ProjectQuestionSettingsService.overrides(new UpdateRequest(null, null, List.of(), null)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e ->
                        assertThat(e.getReason()).contains("set perChunk to 0 to turn questions off"));
    }
}
