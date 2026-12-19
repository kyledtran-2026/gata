package net.peaxy.gata.intake.extraction.table;

import net.peaxy.gata.intake.extraction.table.NormalizedTable.TableIssue;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The stored issue types against the sealed {@link TableIssue}. {@link TableIssueType#of} is an
 * exhaustive switch, so the compiler already refuses a subtype without a constant; this checks the
 * other direction and the spelling: every code is the simple name of a permitted subtype, and the
 * JSON written to gata_tables.issues carries that code.
 */
class TableIssueTypeTest {

    /** One issue of each subtype, as TableNormalizer creates them. */
    private static final List<TableIssue> ONE_OF_EACH = List.of(
            new TableIssue.ColumnMismatch(1, 4, 5),
            new TableIssue.SplitRowJoined(1, 12),
            new TableIssue.GroupValueCarried(2, 13, 0),
            new TableIssue.CollapsedHeader(0, 0, 210));

    @Test
    void codesAreTheSimpleNamesOfTheSubtypes() {
        Set<String> subtypes = Arrays.stream(TableIssue.class.getPermittedSubclasses())
                .map(Class::getSimpleName)
                .collect(Collectors.toSet());
        Set<String> codes = Arrays.stream(TableIssueType.values())
                .map(TableIssueType::code)
                .collect(Collectors.toSet());

        assertThat(codes).isEqualTo(subtypes);
    }

    @Test
    void eachIssueMapsToTheTypeNamedAfterItsClass() {
        assertThat(ONE_OF_EACH).hasSameSizeAs(TableIssue.class.getPermittedSubclasses());
        for (TableIssue issue : ONE_OF_EACH) {
            assertThat(TableIssueType.of(issue).code()).isEqualTo(issue.getClass().getSimpleName());
        }
    }

    @Test
    void storedJsonCarriesTheCode() {
        for (TableIssue issue : ONE_OF_EACH) {
            assertThat(TableRepository.issue(issue)).containsEntry("type", TableIssueType.of(issue).code());
        }
    }
}
