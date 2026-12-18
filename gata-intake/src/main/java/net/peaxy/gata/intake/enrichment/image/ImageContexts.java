package net.peaxy.gata.intake.enrichment.image;

import net.peaxy.gata.intake.mineru.content.BBox;
import net.peaxy.gata.intake.mineru.content.Block;
import net.peaxy.gata.intake.mineru.content.RichText;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What step 300 tells the vision model about where an image sits: the heading path above it and
 * the text around it, read from the run's content list. Pure, so the rules are unit tested.
 *
 * <p>These are MinerU's raw headings, not the profile's sections: step 300 runs before the
 * structure is built, and the model needs only a hint of where the image is.
 */
final class ImageContexts {

    private ImageContexts() {
    }

    private record Heading(int level, String text) {
    }

    /**
     * The heading path in effect at each block, for example "2 Installation > 2.1 Cabling". A
     * heading at level n replaces any open heading at level n or deeper; a heading's own path
     * includes itself.
     *
     * @param blocks every block of the content list in file order (index = element index)
     * @return one entry per block; null where no heading has been seen yet
     */
    static List<@Nullable String> sectionPaths(List<Block> blocks) {
        Deque<Heading> stack = new ArrayDeque<>();
        List<@Nullable String> paths = new ArrayList<>(blocks.size());
        for (Block b : blocks) {
            if (b instanceof Block.Title t && !t.text().isBlank()) {
                int level = Math.max(1, t.level());
                while (!stack.isEmpty() && stack.peekLast().level() >= level) {
                    stack.removeLast();
                }
                stack.addLast(new Heading(level, t.text().plain()));
            }
            paths.add(stack.isEmpty() ? null : stack.stream().map(Heading::text).collect(Collectors.joining(" > ")));
        }
        return paths;
    }

    /**
     * Body text just before and just after the block at {@code index}, closest first, each side up
     * to {@code charsPerSide}. Paragraphs and headings count; page furniture, tables, and other
     * images do not. Whole blocks are taken; the one that crosses the limit is the last.
     *
     * @return null when there is no body text around the block
     */
    static @Nullable String nearbyText(List<Block> blocks, int index, int charsPerSide) {
        List<String> before = new ArrayList<>();
        int used = 0;
        for (int i = index - 1; i >= 0 && used < charsPerSide; i--) {
            String text = bodyText(blocks.get(i));
            if (text != null) {
                before.addFirst(text);
                used += text.length();
            }
        }
        List<String> after = new ArrayList<>();
        used = 0;
        for (int i = index + 1; i < blocks.size() && used < charsPerSide; i++) {
            String text = bodyText(blocks.get(i));
            if (text != null) {
                after.add(text);
                used += text.length();
            }
        }
        String text = Stream.concat(before.stream(), after.stream()).collect(Collectors.joining("\n"));
        return text.isEmpty() ? null : text;
    }

    /** Text with formulas as LaTeX, or null when blank. */
    static @Nullable String text(RichText text) {
        return text.isBlank() ? null : text.plain();
    }

    /**
     * The box on MinerU's 0..1000 page scale, or null for a block without one (an image in a Word,
     * PowerPoint, or HTML file), which step 300 then always describes instead of comparing it as an icon.
     */
    static @Nullable List<Double> bbox(BBox box) {
        return box.equals(BBox.NONE) ? null : List.of((double) box.x0(), (double) box.y0(), (double) box.x1(), (double) box.y1());
    }

    private static @Nullable String bodyText(Block b) {
        return switch (b) {
            case Block.Paragraph p -> text(p.text());
            case Block.Title t -> text(t.text());
            default -> null;
        };
    }
}
