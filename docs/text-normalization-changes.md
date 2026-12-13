# Text normalization: the edits outside the new files

## HtmlTable.java (`local.kdt.gata.mineru.content`)

Table cells do not pass through `StringCleaner.clean`, so part numbers in a parts list would keep
their non-breaking hyphens. Normalize the characters of each cell before spaces are collapsed
(`\s` does not match a thin space, so the order matters).

Add the import:

```java
import local.kdt.gata.common.util.StringCleaner;
```

Replace `cellText`:

```java
    private static String cellText(StringBuilder raw) {
        return SPACES.matcher(StringCleaner.normalizeCharacters(decodeEntities(raw.toString()))).replaceAll(" ").strip();
    }
```

## Chunker.java

Chunk text changes wherever a look-alike hyphen, a typographic space, or a decomposed accent
occurs, so raise the rules version by one (to 3 when step 1a's version 2 is in place):

```java
    public static final String VERSION = "3";
```

## application.yaml

Under `gata:`:

```yaml
  text:
    # Character normalization of extracted text; see TextNormalization. Changing a setting changes
    # chunk text from the next run of step 30 (refresh from step 30 for existing runs).
    normalize-hyphens: ${TEXT_NORMALIZE_HYPHENS:true}   # U+2010, U+2011, U+2012, U+2212, ... become "-"
    normalize-spaces: ${TEXT_NORMALIZE_SPACES:true}     # thin, en, em, ideographic, ... spaces become " "
    nfc: ${TEXT_NFC:true}                               # Unicode canonical composition (never NFKC)
```

## deploy/env.example

```
# Text normalization (all default to true)
TEXT_NORMALIZE_HYPHENS=true
TEXT_NORMALIZE_SPACES=true
TEXT_NFC=true
```
