# Extraction profile structure

A profile tells GATA how to turn a parsed document into a tree of sections. The parser (MinerU)
gives a list of blocks per page. Each block is a TITLE (a line it judged to be a heading) or a
PARAGRAPH (body text). A profile decides which blocks open sections, of what kind, at what depth,
and with what number.

## Heading rules

`headings` is a list of rules, tried in order for every block; the first rule whose pattern
matches decides. Put the most specific rules first (CHAPTER before a bare number).

Each rule has:

- `name`: a short lowercase name for the rule (`chapter`, `paragraph`).
- `kind`: what the section is.
  - `CHAPTER`, `APPENDIX`, `SECTION`: top-level divisions with a keyword ("CHAPTER 6",
    "APPENDIX B", "SECTION II"). They need a `heading` template.
  - `NUMBERED`: a heading that starts with a number ("6-4.1", "2.3", "(a)").
  - `TITLED`: a heading without a number, matched by its text.
- `in`: the blocks the rule applies to: `[TITLE]`, `[PARAGRAPH]` or `[TITLE, PARAGRAPH]`. Numbered
  headings printed at the start of a paragraph ("6-1. INTRODUCTION. This chapter covers ...") need
  `PARAGRAPH` and `runIn`.
- `pattern`: a Java regular expression, compiled with DOTALL, matched against the start of the
  block's text. Named groups carry the parts of the heading:
  - `number`: the number as printed ("6-4.1", "B", "II"). Required for every kind except TITLED.
  - `parts`: the part of the number whose dot-separated pieces give the depth (see `depthOffset`).
  - `title`: the heading's title. Required unless the rule is run-in or a CHAPTER, APPENDIX or
    SECTION.
  - `rest`: for a run-in rule, everything after the number; GATA splits the title from the body
    text that follows it.
- `depth` or `depthOffset`, exactly one of them (TITLED rules may have neither):
  - `depth`: a fixed depth from 1 (chapters and appendices are 1).
  - `depthOffset`: the depth is the offset plus the number of dot-separated pieces in `parts`.
    With `(?<parts>\d+(?:\.\d+)*)` and offset 0, "4" is depth 1 and "4.2" is depth 2. With
    `\d-(?<parts>\d+(?:\.\d+)*)` and offset 2, "6-4" is depth 3 and "6-4.1" is depth 4, under a
    chapter (1) and a section (2). The pattern needs a `parts` group when `depthOffset` is used.
- `runIn`: true when the heading and its text share one block; the pattern then needs `rest`.
- `heading`: how the heading is written, with `{number}` and `{title}`
  ("CHAPTER {number} {title}"). Required for CHAPTER, APPENDIX and SECTION; leave it empty for
  other kinds.
- `numberMap`: replacements applied to the number, for characters the parser misreads (the
  letter O read as a zero: from "0" to "O"). Usually empty.

A depth must fit under the headings above it: a paragraph numbered "6-4.1" belongs below
CHAPTER 6, so it is deeper than the chapter.

## Other structure fields

- `bodyTitles`: patterns for TITLE blocks that are body text, not headings (step numbers of a
  procedure, "6 Click OK"; drawing notes). Checked before the heading rules.
- `unnumberedTitles`: `HEADING` when a TITLE block that no rule matches opens a section of its
  own, `BODY` when it is kept as text.
- `prefixSequence`: true when numbers carry their chapter ("6-4" may follow "6-3" or start
  chapter 7, nothing else); it stops stray numbers from opening sections far from their chapter.
- `pageLabels`: for documents whose pages are labelled with the chapter ("6-11" is page 11 of
  chapter 6, "K-3" page 3 of appendix K). `chapterKey` is a pattern with a `key` group matched
  against the page label; `chapterHeading` and `appendixHeading` are templates with `{key}`. When
  the parser missed a chapter's heading, the labels open the chapter. Leave it out (null) when the
  pages carry plain page numbers.

## Writing patterns

- Anchor every pattern with `^`.
- Keep numbers short and exact: `\d{1,2}` for a chapter, `\d{1,3}` for a paragraph number.
- Require what follows a number, so a sentence that starts with a number is not a heading: a
  space and a capital letter (`\s+(?=[A-Z])`), or a period.
- Keywords in the case they are printed: `^CHAPTER\s+` for capitals only, `^(?i:chapter)\s+` for
  any case. A title-case "Chapter 2" can belong to a different manual bound into an appendix.
- Escape a literal period as `\.` and a literal parenthesis as `\(`.

## Examples

Military manuals (`mil-std`): capitalized keywords, chapter-paragraph numbers run into the text,
page labels such as "6-11".

```yaml
structure:
  headings:
    - name: chapter
      kind: CHAPTER
      in: [TITLE]
      pattern: '^CHAPTER\s+(?<number>\d{1,2})\b[\s.:\-–]*(?<title>.*)$'
      depth: 1
      heading: 'CHAPTER {number} {title}'
    - name: appendix
      kind: APPENDIX
      in: [TITLE]
      pattern: '^APPENDIX\s+(?<number>[A-Z0-9])\b[\s.:\-–]*(?<title>.*)$'
      depth: 1
      heading: 'APPENDIX {number} {title}'
      numberMap: { '0': 'O' }
    - name: section
      kind: SECTION
      in: [TITLE]
      pattern: '^SECTION\s+(?<number>[IVX]{1,4}(?=\b|[A-Z]{3})|\d{1,2}\b|[A-Z]{1,2}\b)[\s.:\-–]*(?<title>.*)$'
      depth: 2
      heading: 'SECTION {number} {title}'
    - name: paragraph
      kind: NUMBERED
      in: [TITLE, PARAGRAPH]
      pattern: '^(?<number>\d{1,2}-(?<parts>\d{1,3}(?:\.\d{1,3}){0,6}))\.?\s+(?=[A-Z(\[])(?<rest>.+)$'
      depthOffset: 2
      runIn: true
  bodyTitles:
    - '^\d{1,2}\.?\s+\S'
  unnumberedTitles: HEADING
  numbering:
    prefixSequence: true
  pageLabels:
    chapterKey: '^(?<key>\d{1,2}|[A-Z])-\d{1,4}$'
    chapterHeading: 'CHAPTER {key}'
    appendixHeading: 'APPENDIX {key}'
```

Commercial manuals (`generic`): headings are title blocks, numbered 1, 1.2, 1.2.3 when numbered.

```yaml
structure:
  headings:
    - name: chapter
      kind: CHAPTER
      in: [TITLE]
      pattern: '^(?i:chapter)\s+(?<number>[A-Z0-9]{1,3})\b[\s.:\-–]*(?<title>.*)$'
      depth: 1
      heading: 'Chapter {number} {title}'
    - name: decimal
      kind: NUMBERED
      in: [TITLE]
      pattern: '^(?<number>(?<parts>\d{1,2}(?:\.\d{1,3}){0,5}))\.?\s+(?=\p{Lu})(?<title>.+)$'
      depthOffset: 0
  unnumberedTitles: HEADING
```
