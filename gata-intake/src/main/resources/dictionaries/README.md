# Spelling dictionary

`en_US.aff` and `en_US.dic` are the American English Hunspell dictionary generated from SCOWL, read
by `SpellingVocabulary` through Lucene's Hunspell implementation. GATA only asks whether a word is
spelled correctly; it never takes suggestions from it.

| | |
|---|---|
| Release | 2026.02.25 (`rel-2026.02.25`) |
| Build | Default, SCOWL size 60, one spelling variant per word (not the `-large` build) |
| Download | https://github.com/en-wl/wordlist/releases/download/rel-2026.02.25/hunspell-en_US-2026.02.25.zip |
| Project | https://wordlist.aspell.net/dicts/ |
| SHA-256 `en_US.aff` | `526e1dc32d1c0e8806dd72809c017b5546f2104b08b9424a4c47311aca526cca` |
| SHA-256 `en_US.dic` | `ab012ae86ce4b46b60db5b150869288de9c4a87bc747911764e582125b1b961e` |
| SHA-256 `README_en_US.txt` | `d63c711523fc9504fb71e1278489c6d7bb8cafcba75158c107cd17844955470f` |

The three files are copied from the zip unchanged. `README_en_US.txt` is the upstream copyright
and license text (SCOWL's permission notice and the Ispell BSD license of the affix file); it stays
next to the dictionary so it ships inside the jar with it.

The default build is used because the large one includes uncommon entries that look like
fragments of broken words, which the letter-spacing repair must not take for words.

The files are kept byte for byte: `.gitattributes` marks them `-text`, so Git does not convert
their line endings on Windows.

To change the release, replace the three files from the new zip, update this table, and run
`SpellingVocabularyTest`.
