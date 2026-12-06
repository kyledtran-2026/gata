package local.kdt.gata.mineru.content;

/** The file is not a MinerU {@code content_list_v2.json}: wrong top-level shape or a block without a type. */
public class ContentListException extends RuntimeException {

    public ContentListException(String message) {
        super(message);
    }

    public ContentListException(String message, Throwable cause) {
        super(message, cause);
    }
}
