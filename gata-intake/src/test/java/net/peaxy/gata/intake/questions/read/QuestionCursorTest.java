package net.peaxy.gata.intake.questions.read;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QuestionCursorTest {

    private static final UUID RUN = UUID.fromString("0195f3a1-2b4c-7d8e-9f01-23456789abcd");

    @Test
    void aCursorReadsBackAsItWasWritten() {
        QuestionCursor cursor = new QuestionCursor(RUN, new QuestionPosition(412, 7));

        String text = cursor.encode();

        assertThat(QuestionCursor.decode(text)).isEqualTo(cursor);
        assertThat(text).as("safe in a query string as is").matches("[A-Za-z0-9_-]+");
    }

    @Test
    void aCursorPointsAtAQuestion() {
        assertThatIllegalArgumentException().isThrownBy(() -> new QuestionCursor(RUN, QuestionPosition.START));
        assertThatIllegalArgumentException().isThrownBy(() -> new QuestionCursor(RUN, new QuestionPosition(3, 0)));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "not a cursor",
            "%%%",
            "v1:0195f3a1-2b4c-7d8e-9f01-23456789abcd:1:1",              // not encoded
    })
    void textThatIsNotBase64OfACursorIsRefused(String text) {
        assertRefused(text);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "v2:0195f3a1-2b4c-7d8e-9f01-23456789abcd:1:1",              // another version
            "v1:0195f3a1-2b4c-7d8e-9f01-23456789abcd:1",                // a part missing
            "v1:0195f3a1-2b4c-7d8e-9f01-23456789abcd:1:1:1",            // a part too many
            "v1:1-2-3-4-5:1:1",                                          // a short form UUID.fromString accepts
            "v1:0195F3A1-2B4C-7D8E-9F01-23456789ABCD:1:1",              // not as encode writes it
            "v1:0195f3a1-2b4c-7d8e-9f01-23456789abcd:x:1",              // not a number
            "v1:0195f3a1-2b4c-7d8e-9f01-23456789abcd:0:0",              // before the first question
            "v1:0195f3a1-2b4c-7d8e-9f01-23456789abcd:-4:1",             // negative
            "v1:0195f3a1-2b4c-7d8e-9f01-23456789abcd:99999999999:1",    // past int
    })
    void decodedTextThatIsNotACursorIsRefused(String plain) {
        assertRefused(Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void aLongValueIsRefusedBeforeDecoding() {
        assertRefused("A".repeat(201));
    }

    private static void assertRefused(String text) {
        assertThatThrownBy(() -> QuestionCursor.decode(text))
                .isInstanceOf(QuestionReadException.Invalid.class)
                .hasMessageContaining("after is not a cursor");
    }
}
