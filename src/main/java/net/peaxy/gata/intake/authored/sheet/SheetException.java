package net.peaxy.gata.intake.authored.sheet;

/**
 * Why a CSV or workbook cannot be turned into sheets. Every case fails the run: reading the same
 * file again gives the same result. Sealed, so the step's switch names each case.
 */
public sealed abstract class SheetException extends RuntimeException
        permits SheetException.TooLarge, SheetException.Unreadable, SheetException.Protected {

    private SheetException(String message, Throwable cause) {
        super(message, cause);
    }

    /** More cells than gata.authored.max-cells. */
    public static final class TooLarge extends SheetException {
        public TooLarge(String where, long limit) {
            super("%s has more than %,d cells (gata.authored.max-cells)".formatted(where, limit), null);
        }
    }

    /** Not a CSV or workbook this reader can parse: bad quoting, a damaged or mislabeled file. */
    public static final class Unreadable extends SheetException {
        public Unreadable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** A password-protected workbook; GATA has no password to open it with. */
    public static final class Protected extends SheetException {
        public Protected(Throwable cause) {
            super("The workbook is password-protected; save it without a password and upload it again", cause);
        }
    }
}
