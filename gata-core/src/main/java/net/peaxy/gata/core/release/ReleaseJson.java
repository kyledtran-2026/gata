package net.peaxy.gata.core.release;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;

/**
 * The JSON form of every package record. A mapper of its own, not an application's, so a change
 * to Spring's Jackson settings cannot change the format:
 * <ul>
 *   <li>unknown fields are ignored, because within a major version producers may add fields;</li>
 *   <li>an explicit null for a number or boolean is an error rather than 0 or false;</li>
 *   <li>times are ISO-8601 text, and absent values are omitted rather than written as null;</li>
 *   <li>fields keep record component order, so a manifest reads top-down.</li>
 * </ul>
 * Output is one line: JSON escapes line breaks inside strings, so a record is always one NDJSON line.
 */
public final class ReleaseJson {

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .changeDefaultPropertyInclusion(v -> v.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private ReleaseJson() {
    }

    public static JsonMapper mapper() {
        return MAPPER;
    }

    /** One line of JSON, without a line end. */
    public static String write(Object record) {
        return MAPPER.writeValueAsString(record);
    }

    public static byte[] writeBytes(Object record) {
        return write(record).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Reads one record. A syntax error, a wrong type, or a value the record's constructor refuses
     * becomes {@link ReleaseException.Corrupt} naming {@code entry}, such as
     * {@code data/chunks.ndjson:1204}.
     */
    public static <T> T read(String entry, String json, Class<T> type) {
        try {
            T value = MAPPER.readValue(json, type);
            if (value == null) {
                throw new ReleaseException.Corrupt(entry, "empty record");
            }
            return value;
        } catch (JacksonException e) {
            throw new ReleaseException.Corrupt(entry, message(e), e);
        }
    }

    public static <T> T read(String entry, byte[] json, Class<T> type) {
        return read(entry, new String(json, StandardCharsets.UTF_8), type);
    }

    /** The constructor's own message when it refused a value, else Jackson's without the source excerpt. */
    private static String message(JacksonException e) {
        for (Throwable t = e.getCause(); t != null; t = t.getCause()) {
            if (t instanceof IllegalArgumentException || t instanceof NullPointerException) {
                return t.getMessage();
            }
        }
        return e.getOriginalMessage();
    }
}
