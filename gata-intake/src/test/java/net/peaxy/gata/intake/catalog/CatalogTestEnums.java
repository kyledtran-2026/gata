package net.peaxy.gata.intake.catalog;

import net.peaxy.gata.core.catalog.CodedValue;
import net.peaxy.gata.intake.catalog.EnumCatalog.Spec;

import java.util.List;
import java.util.Map;

/**
 * Enums for the catalog tests, good and broken. Not {@code @Catalogued}: the tests describe them
 * with {@link Spec}s, so {@link EnumCatalog#scan()} never finds them when a test starts the
 * application.
 */
final class CatalogTestEnums {

    private CatalogTestEnums() {
    }

    /** Claims {@code paint.color}. */
    static final Spec PAINT_COLOR = new Spec(PaintColor.class, "paintColor", "Colors of paint.", List.of("paint.color"));

    /** Claims no column. */
    static final Spec FINISH = new Spec(Finish.class, "finish", "How paint dries.", List.of());

    enum PaintColor implements CodedValue {
        RED("Red"),
        GREEN("Green"),
        BLUE("Blue");

        private final String label;

        PaintColor(String label) {
            this.label = label;
        }

        @Override
        public String code() {
            return name();
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return label + " paint.";
        }
    }

    /** Codes in lower case and an attribute, as Step has. */
    enum Finish implements CodedValue {
        MATTE("matte", 0),
        GLOSS("gloss", 90);

        private final String code;
        private final int sheen;

        Finish(String code, int sheen) {
            this.code = code;
            this.sheen = sheen;
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public String label() {
            return code.substring(0, 1).toUpperCase() + code.substring(1);
        }

        @Override
        public String description() {
            return "A " + code + " finish.";
        }

        @Override
        public Map<String, Object> attributes() {
            return Map.of("sheen", sheen);
        }
    }

    /** An enum without CodedValue. */
    enum Plain { A }

    /** Two constants with one code, and one without a label. */
    enum Broken implements CodedValue {
        ONE("same", "One"),
        TWO("same", "Two"),
        THREE("three", " ");

        private final String code;
        private final String label;

        Broken(String code, String label) {
            this.code = code;
            this.label = label;
        }

        @Override
        public String code() {
            return code;
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String description() {
            return "Broken.";
        }
    }
}
