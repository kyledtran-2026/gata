package net.peaxy.gata.intake.authored;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * The bytes of an uploaded text file as a string, with the charset that read them.
 *
 * <p>The order is fixed: a byte order mark first (UTF-16 or UTF-8, which Windows tools write),
 * then strict UTF-8, then Windows-1252. There is no statistical detection: it guesses wrong on short
 * files, while technical text in practice is UTF-8 or Windows-1252, and strict UTF-8 decoding fails
 * reliably on Windows-1252 bytes above 0x7F (curly quotes, degree signs), so the fallback is only
 * taken when the text is not UTF-8. ASCII reads the same either way.
 *
 * <p>Line ends are normalized to LF, so the converters split lines one way on every platform.
 *
 * @param charset the charset that read the bytes, for the step details
 */
public record Decoded(String text, String charset) {

    private static final Charset WINDOWS_1252 = Charset.forName("windows-1252");

    public static Decoded of(byte[] b) {
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) {
            return normalized(new String(b, 2, b.length - 2, StandardCharsets.UTF_16LE), "UTF-16LE");
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) {
            return normalized(new String(b, 2, b.length - 2, StandardCharsets.UTF_16BE), "UTF-16BE");
        }
        int offset = b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF ? 3 : 0;
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b, offset, b.length - offset))
                    .toString();
            return normalized(text, "UTF-8");
        } catch (CharacterCodingException e) {
            return normalized(new String(b, WINDOWS_1252), "windows-1252");
        }
    }

    private static Decoded normalized(String text, String charset) {
        return new Decoded(text.replace("\r\n", "\n").replace('\r', '\n'), charset);
    }
}
