package net.peaxy.gata.intake.source;

import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Include and exclude patterns for item paths with {@code /} separators. Implemented here rather
 * than with {@code FileSystem.getPathMatcher}, because item paths are object keys or remote paths:
 * on Windows a key holding {@code :} or {@code ?} is not a valid {@code Path}.
 *
 * <ul>
 *   <li>{@code *} matches within one path segment; {@code ?} one character of a segment</li>
 *   <li>{@code **} matches across segments, so {@code **.pdf} is a PDF at any depth and
 *       {@code drafts/**} everything under drafts</li>
 *   <li>{@code **}{@code /} matches zero or more whole segments, so {@code **}{@code /a.pdf} also matches {@code a.pdf}</li>
 * </ul>
 */
public final class Globs {

    private Globs() {
    }

    /** Whether a path is selected: matches an include (everything when there are none) and no exclude. */
    public static Predicate<String> selector(List<String> include, List<String> exclude, String key) {
        List<Pattern> in = compile(include, key + ".include");
        List<Pattern> out = compile(exclude, key + ".exclude");
        return path -> (in.isEmpty() || in.stream().anyMatch(p -> p.matcher(path).matches()))
                && out.stream().noneMatch(p -> p.matcher(path).matches());
    }

    static Pattern toPattern(String glob) {
        StringBuilder re = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                    boolean segments = i + 2 < glob.length() && glob.charAt(i + 2) == '/';
                    re.append(segments ? "(?:.*/)?" : ".*");
                    i += segments ? 2 : 1;
                } else {
                    re.append("[^/]*");
                }
            } else if (c == '?') {
                re.append("[^/]");
            } else {
                re.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(re.toString());
    }

    private static List<Pattern> compile(List<String> globs, String key) {
        return globs.stream().map(g -> {
            if (g.isBlank()) {
                throw new SourceException.Misconfigured("config." + key + " has an empty pattern");
            }
            return toPattern(g.strip());
        }).toList();
    }
}
