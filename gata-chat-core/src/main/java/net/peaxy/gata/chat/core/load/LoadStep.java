package net.peaxy.gata.chat.core.load;

/** The steps of a load, in order. A load stops at the first one that fails. */
public enum LoadStep {
    /** The manifest's signature against the trusted keys. */
    VERIFY,
    /** Format version, channel, and every entry and record against the manifest. */
    VALIDATE,
    /** The embedding server against the release's canaries. */
    CANARIES,
    /** Images, source files and page files into the file store. */
    FILES,
    /** Records, vectors and indexes into the release store. */
    STORE,
    /** The release's evaluation set on the new store, against its baseline. */
    EVALUATE,
    /** The switch to the new release. */
    ACTIVATE
}
