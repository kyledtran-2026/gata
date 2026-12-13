package net.peaxy.gata.intake.ingestion.step;
import net.peaxy.gata.intake.objectstore.*;
import java.nio.file.Path; import java.util.*;
public class ArchiveMain {
    static int f = 0; static void check(boolean ok, String w) { System.out.println((ok ? "PASS " : "FAIL ") + w); if (!ok) f++; }
    public static void main(String[] a) throws Exception {
        check(MineruArchive.commonFolder(List.of("a/b/x.md", "a/b/images/y.jpg")).equals("a/b/"), "common folder a/b/");
        check(MineruArchive.commonFolder(List.of("a/x.md", "b/y.md")).equals(""), "no common folder");
        check(MineruArchive.commonFolder(List.of("a/b/c/x.md", "a/b/d/y.md")).equals("a/b/"), "common folder stops at divergence");
        var store = new InMemoryObjectStoreService("gata", true);
        var stats = MineruArchive.extract(Path.of("/tmp/mineru_result.zip"), "c/p/d/v1/r1/mineru/", store);
        System.out.println(store.keys());
        check(stats.files() == 5 && stats.images() == 2, "5 files, 2 images: " + stats);
        check(store.head("c/p/d/v1/r1/mineru/images/abc123.jpg").get().size() == 5002, "image stored under images/ with original name");
        check(store.head("c/p/d/v1/r1/mineru/pump_manual_content_list.json").isPresent(), "auto/ folder removed from keys");
        var vlm = MineruArchive.extract(Path.of("/tmp/mineru_vlm.zip"), "x/", store);
        check(store.head("x/images/a.png").isPresent() && vlm.images() == 1, "vlm/ backend layout handled the same way");
        try { MineruArchive.extract(Path.of("/tmp/evil.zip"), "y/", store); check(false, "unsafe name rejected"); }
        catch (java.io.IOException e) { check(e.getMessage().contains("Unsafe"), "path with .. rejected: " + e.getMessage()); }
        check(store.keys().stream().noneMatch(k -> k.startsWith("y/")), "nothing stored from the rejected archive");
        check(MineruArchive.contentType("images/a.JPG").equals("image/jpeg") && MineruArchive.contentType("x.bin").equals("application/octet-stream"), "content types");
        System.out.println(f == 0 ? "ALL PASSED" : f + " FAILED"); System.exit(f);
    }
}
