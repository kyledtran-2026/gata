package net.peaxy.gata.intake.questions.settings;

import net.peaxy.gata.intake.chunking.ChunkKind;
import net.peaxy.gata.intake.questions.settings.QuestionSettings.Layer;
import net.peaxy.gata.intake.questions.settings.QuestionSettings.Resolution;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Counts per kind, and the order family, project, default, value by value. */
class QuestionSettingsTest {

    @Test
    void theDefaultsAskFewerOfFiguresAndTableDescriptions() {
        QuestionSettings d = QuestionSettings.DEFAULT;

        assertThat(d.countFor(ChunkKind.TEXT)).isEqualTo(10);
        assertThat(d.countFor(ChunkKind.FIGURE)).isEqualTo(5);
        assertThat(d.countFor(ChunkKind.TABLE_DESCRIPTION)).isEqualTo(4);
        assertThat(d.countFor(ChunkKind.TABLE_ROWS)).as("not selected").isZero();
        assertThat(d.countFor(ChunkKind.DRAWING)).as("not selected").isZero();
        assertThat(d.minTokens()).isEqualTo(40);
        assertThat(d.counts()).containsExactly(Map.entry(ChunkKind.TEXT, 10), Map.entry(ChunkKind.TABLE_DESCRIPTION, 4),
                Map.entry(ChunkKind.FIGURE, 5));
    }

    @Test
    void perChunkZeroTurnsEveryKindOffWhateverPerKindSays() {
        QuestionSettings off = new QuestionSettings(0, Map.of(ChunkKind.FIGURE, 5), EnumSet.of(ChunkKind.FIGURE), 40);

        assertThat(off.countFor(ChunkKind.FIGURE)).isZero();
        assertThat(off.enabled()).isFalse();
    }

    @Test
    void aKindCountOfZeroLeavesTheOthersOn() {
        QuestionSettings s = new QuestionSettings(10, Map.of(ChunkKind.FIGURE, 0),
                EnumSet.of(ChunkKind.TEXT, ChunkKind.FIGURE), 40);

        assertThat(s.countFor(ChunkKind.FIGURE)).isZero();
        assertThat(s.countFor(ChunkKind.TEXT)).isEqualTo(10);
        assertThat(s.enabled()).isTrue();
    }

    @Test
    void aKindCountMayBeAboveThePerChunkCount() {
        QuestionSettings s = new QuestionSettings(4, Map.of(ChunkKind.TEXT, 12), EnumSet.of(ChunkKind.TEXT, ChunkKind.FIGURE), 40);

        assertThat(s.countFor(ChunkKind.TEXT)).isEqualTo(12);
        assertThat(s.countFor(ChunkKind.FIGURE)).isEqualTo(4);
    }

    @Test
    void nothingSetResolvesToTheDefaults() {
        Resolution r = QuestionSettings.resolve(QuestionOverrides.NONE, QuestionOverrides.NONE);

        assertThat(r.settings()).isEqualTo(QuestionSettings.DEFAULT);
        assertThat(r.sources()).containsOnly(Map.entry("perChunk", Layer.DEFAULT), Map.entry("kinds", Layer.DEFAULT),
                Map.entry("minTokens", Layer.DEFAULT), Map.entry("perKind.FIGURE", Layer.DEFAULT),
                Map.entry("perKind.TABLE_DESCRIPTION", Layer.DEFAULT));
    }

    @Test
    void theProjectComesBeforeTheDefaults() {
        QuestionOverrides project = new QuestionOverrides(8, Map.of(ChunkKind.FIGURE, 3), null, 60);

        Resolution r = QuestionSettings.resolve(QuestionOverrides.NONE, project);

        assertThat(r.settings().countFor(ChunkKind.TEXT)).isEqualTo(8);
        assertThat(r.settings().countFor(ChunkKind.FIGURE)).isEqualTo(3);
        assertThat(r.settings().countFor(ChunkKind.TABLE_DESCRIPTION)).as("default kept").isEqualTo(4);
        assertThat(r.settings().minTokens()).isEqualTo(60);
        assertThat(r.sources()).containsEntry("perChunk", Layer.PROJECT).containsEntry("perKind.FIGURE", Layer.PROJECT)
                .containsEntry("perKind.TABLE_DESCRIPTION", Layer.DEFAULT).containsEntry("kinds", Layer.DEFAULT);
    }

    @Test
    void theFamilyComesFirstValueByValue() {
        QuestionOverrides family = new QuestionOverrides(null, Map.of(ChunkKind.TABLE_DESCRIPTION, 2), null, null);
        QuestionOverrides project = new QuestionOverrides(6, Map.of(ChunkKind.FIGURE, 3, ChunkKind.TABLE_DESCRIPTION, 5),
                null, null);

        Resolution r = QuestionSettings.resolve(family, project);

        assertThat(r.settings().countFor(ChunkKind.TABLE_DESCRIPTION)).as("family").isEqualTo(2);
        assertThat(r.settings().countFor(ChunkKind.FIGURE)).as("project, the family leaves it out").isEqualTo(3);
        assertThat(r.settings().countFor(ChunkKind.TEXT)).as("project perChunk").isEqualTo(6);
        assertThat(r.sources()).containsEntry("perKind.TABLE_DESCRIPTION", Layer.FAMILY)
                .containsEntry("perKind.FIGURE", Layer.PROJECT).containsEntry("perChunk", Layer.PROJECT);
    }

    @Test
    void aFamilyCanTurnQuestionsOffInEveryProject() {
        QuestionOverrides family = new QuestionOverrides(0, Map.of(), null, null);
        QuestionOverrides project = new QuestionOverrides(10, Map.of(ChunkKind.FIGURE, 5), null, null);

        assertThat(QuestionSettings.resolve(family, project).settings().enabled()).isFalse();
    }

    @Test
    void kindsComeWholeFromOneLayer() {
        QuestionOverrides family = new QuestionOverrides(null, Map.of(), EnumSet.of(ChunkKind.TEXT, ChunkKind.TABLE_ROWS), null);
        QuestionOverrides project = new QuestionOverrides(null, Map.of(), EnumSet.of(ChunkKind.FIGURE), null);

        Set<ChunkKind> kinds = QuestionSettings.resolve(family, project).settings().kinds();

        assertThat(kinds).containsExactlyInAnyOrder(ChunkKind.TEXT, ChunkKind.TABLE_ROWS);
    }

    @Test
    void theRecordsRefuseWhatTheParsersRefuse() {
        assertThatThrownBy(() -> new QuestionSettings(21, Map.of(), EnumSet.of(ChunkKind.TEXT), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QuestionSettings(5, Map.of(ChunkKind.FIGURE, 21), EnumSet.of(ChunkKind.TEXT), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QuestionSettings(5, Map.of(), EnumSet.of(ChunkKind.TEXT), -1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QuestionOverrides(null, Map.of(), Set.of(), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("perChunk to 0");
        assertThatThrownBy(() -> new QuestionOverrides(-1, Map.of(), null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void settingsSurviveTheJsonTheRunRecords() {
        JsonMapper json = JsonMapper.builder().build();
        QuestionSettings settings = QuestionSettings.resolve(
                new QuestionOverrides(null, Map.of(ChunkKind.TABLE_DESCRIPTION, 2), null, null),
                new QuestionOverrides(8, Map.of(), null, 60)).settings();

        String written = json.writeValueAsString(settings);

        assertThat(json.readValue(written, QuestionSettings.class)).isEqualTo(settings);
        assertThat(written).doesNotContain("enabled", "counts");
    }

    @Test
    void anOverrideThatSetsNothingSaysSo() {
        assertThat(QuestionOverrides.NONE.setsNothing()).isTrue();
        assertThat(new QuestionOverrides(null, Map.of(ChunkKind.FIGURE, 3), null, null).setsNothing()).isFalse();
    }
}
