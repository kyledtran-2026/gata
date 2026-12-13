package net.peaxy.gata.intake;

import net.peaxy.gata.intake.common.util.*;

public class UtilTestMain {
    static int fails = 0, n = 0;
    static void eq(Object a, Object b, String m) { n++; if (!java.util.Objects.equals(a, b)) { fails++; System.out.println("FAIL " + m + ": [" + a + "] != [" + b + "]"); } }
    static void throwsIae(Runnable r, String m) { n++; try { r.run(); fails++; System.out.println("FAIL no exception: " + m); } catch (IllegalArgumentException e) { } }

    public static void main(String[] a) {
        eq(FileNames.filenameOnly("C:\\docs\\Manual.PDF"), "Manual.PDF", "windows path");
        eq(FileNames.filenameOnly("a/b/ x.pdf "), "x.pdf", "unix path stripped");
        throwsIae(() -> FileNames.filenameOnly(null), "null");
        throwsIae(() -> FileNames.filenameOnly("  "), "blank");
        throwsIae(() -> FileNames.filenameOnly("dir/"), "trailing slash");
        throwsIae(() -> FileNames.filenameOnly("../.."), "dotdot");
        eq(FileNames.extension("Manual.PDF"), "pdf", "ext lowercase");
        eq(FileNames.extension(".gitignore"), "", "dotfile");
        eq(FileNames.extension("noext"), "", "no ext");
        eq(FileNames.extension("trailing."), "", "trailing dot");
        eq(FileNames.extension("v1.2/file"), "", "dot in dir only");
        eq(FileNames.extension("a.tar.gz"), "gz", "last ext");
        eq(FileNames.extension(null), "", "null ext");
        eq(FileNames.stem("a/Manual.v2.pdf"), "Manual.v2", "stem");
        eq(FileNames.stem(".env"), ".env", "dotfile stem");

        eq(ContentTypeUtil.fromFilename("images/a.JPG"), "image/jpeg", "jpg upper");
        eq(ContentTypeUtil.fromFilename("x.bin"), ContentTypeUtil.DEFAULT, "unknown");
        eq(ContentTypeUtil.fromFilename("README"), ContentTypeUtil.DEFAULT, "no ext");
        eq(ContentTypeUtil.fromFilename("doc_content_list.json"), "application/json", "json");
        eq(ContentTypeUtil.fromFilename("full.md"), "text/markdown", "md");
        eq(ContentTypeUtil.fromExtension(".PDF").orElse(null), "application/pdf", "ext with dot and case");
        eq(ContentTypeUtil.fromExtension("").isPresent(), false, "empty ext");
        eq(ContentTypeUtil.isImage("image/png"), true, "isImage");
        eq(ContentTypeUtil.isImage(null), false, "isImage null");

        eq(StringCleaner.clean(null), "", "null");
        eq(StringCleaner.clean("pres\u00ADsure"), "pressure", "soft hyphen");
        eq(StringCleaner.clean("\uFEFFhello\u200B world"), "hello world", "bom + zero width");
        eq(StringCleaner.clean("\uFB01lter e\uFB03cient"), "filter efficient", "ligatures");
        eq(StringCleaner.clean("page1\fpage2"), "page1\npage2", "form feed");
        eq(StringCleaner.clean("a\r\nb\rc"), "a\nb\nc", "line endings");
        eq(StringCleaner.clean("- item\n  - nested\n    code"), "- item\n  - nested\n    code", "indentation kept");
        eq(StringCleaner.clean("p1\n\n\n\n\np2"), "p1\n\np2", "blank lines collapsed");
        eq(StringCleaner.clean("p1  \t\n\n  \n\np2"), "p1\n\np2", "whitespace-only lines collapse");
        eq(StringCleaner.clean("\n\n  \ntext\n\n"), "text", "leading/trailing blanks");
        eq(StringCleaner.clean("  indented first"), "  indented first", "first-line indent kept");
        eq(StringCleaner.clean("10\u00A0m\u00B2 \u00BD"), "10 m\u00B2 \u00BD", "nbsp, keep m² and ½");
        eq(StringCleaner.clean("a\u0000b\u0007c\td"), "abc\td", "controls removed, tab kept");
        String plain = "no change";
        n++; if (StringCleaner.expandLigatures(plain) != plain) { fails++; System.out.println("FAIL ligature fast path"); }

        System.out.println(fails == 0 ? "PASS " + n + " checks" : fails + " of " + n + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
