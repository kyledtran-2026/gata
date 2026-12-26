# Evaluation questions by profession

How to write a project's evaluation set for the people who will use it. A project selects one question profile, so its test questions come from the same profession. Sets are posted to `POST /api/v1/search/evaluate`; the format is in `claude/questions.md`, *Evaluation*.

## 1. Keep the test apart from the profile

The question profile tells the model how to write the predicted questions that are stored in the index. If the test questions are written from the same text, they resemble the index and the score measures that resemblance, not how well search serves people.

| | Question profile | Evaluation set |
|---|---|---|
| Purpose | Predicted questions in the index | Measures search |
| Written by | Whoever sets up the project | Someone in the profession |
| Written from | Knowledge of the audience | The documents, and real questions from work |
| Shared between them | The profession only | The profession only |

- The writer does not see the question profile, stored questions, GATA search results, or an earlier set.
- A profile's `examples` never repeat or paraphrase a test question.
- A profile is not changed because of one missed test question. A pattern over many questions is a reason, and the change is then confirmed on a set that did not show it.

## 2. Two sets per project

| Set | Size | Use |
|---|---|---|
| Working | 40 to 70 | Read, analysed and scored as often as needed while tuning |
| Unseen | about 60 | Not read by anyone changing GATA. Scored once, after the settings are fixed, and reported whatever the result |

Compare settings by questions gained and lost, not by percentages alone. Scores per group are hints: a group of 12 moves by 8 points with each question.

## 3. Rules for the writer

1. Write what you would really ask at work, in your words, before looking up how the document says it.
2. Then find the answer in the document. Leave the question out when the documents do not answer it.
3. Give `documents` (file name as uploaded) and `pages` (labels as printed) for **every** place that answers it. A missing place counts a right result as wrong.
4. Use `contains` only for text that nothing but the answer has.
5. Put the expected answer in a comment, so another person can check it.
6. Do not ask what a picture looks like or what is on a page.
7. Name the equipment, drug, court or policy only as often as people really do. Some questions leave it out.
8. A second person checks at least one in five against the documents.
9. Name one model, as a person with one truck does ("my 537"), not every model the manual covers. A list of models gives search clues that real questions do not have.

## 4. Mix per profession

Shares are starting points; the writer changes them to match the job. The first column of each row is the value for `group`.

| Profile | Groups and share | Must include |
|---|---|---|
| `technician`, `truck-technician`, `auto-mechanic` | `procedure` 40%, `table` 30% (torque, capacity, interval), `safety` 20% (warnings, faults, limits), `drawing` 10% (where a control or part is) | Model not named; answer in a component manual |
| `electrician`, `hvac-technician` | `table` 35% (sizes, ratings, charge), `procedure` 25%, `fault` 25%, `drawing` 15% (wiring, terminals) | An exception to a rule; a value that depends on two conditions |
| `it-administrator` | `procedure` 35%, `setting` 30% (defaults, ports, limits), `fault` 25% (error codes), `version` 10% | An exact error code; the same setting in two versions |
| `legal` | `obligation` 35%, `term` 25% (amounts, dates, caps), `definition` 20%, `breach` 20% | An amendment that changes the original; a defined term used elsewhere |
| `paralegal` | `deadline` 30%, `filing` 30% (forms, fees, format), `fact` 30% (who, when, which exhibit), `reference` 10% | A deadline counted from an event; a fact found in one exhibit |
| `nurse` | `procedure` 30%, `administration` 30% (preparation, rate), `monitoring` 25%, `device` 15% | Adult and pediatric values; when to call the physician |
| `physician` | `treatment` 30%, `dosing` 25%, `diagnosis` 20%, `safety` 15%, `evidence` 10% | A dose adjusted for organ function; a patient group that is an exception |
| `pharmacist` | `dosing` 25%, `interaction` 25%, `preparation` 25% (stability, storage), `safety` 15%, `rules` 10% | Two strengths or forms of one drug; brand and generic names |
| `pharmaceutical-representative` | `indication` 25%, `evidence` 25%, `safety` 25%, `access` 15% (coverage, samples), `rules` 10% | A use that is not approved but is discussed; two trials of one product |
| `human-resources` | `eligibility` 30%, `amount` 25%, `procedure` 25%, `conduct` 20% | Employee types with different answers; an old and a current policy |

For medical and legal sets, a qualified person writes or checks every question and its answer. The evaluation shows whether the right passage is found, not whether an answer is safe to act on.

## 5. First set: Peterbilt, unseen

Profile `truck-technician`, 60 questions, written by a truck technician from the 15 manuals.

Two sets exist beside it, in `claude/scripts/`: the working set `peterbilt-questions-working.yaml` (61 questions) and `peterbilt-questions-fresh.yaml` (51 questions, read by the team, scored once after the refresh). `peterbilt-questions.yaml` (68 questions) is the record behind `claude/baseline-results.md`; its scores do not compare with those of the working set.

Every question in these sets names a truck or component. The unseen set therefore varies what is named:

| `id` starts with | Question | Count |
|---|---|---|
| `truck-` | Names a truck, answered in that truck's manual | 25 |
| `cross-` | Names a truck, answered in an engine, axle or transmission manual | 10 |
| `comp-` | Names a component only | 10 |
| `none-` | Names no equipment. `expect` lists every manual that answers it | 15 |

By `group`: `procedure` 24, `table` 18, `safety` 12, `drawing` 6. The report scores groups; the `id` prefix lets the kinds above be counted from the saved report.

```yaml
projects:
  - 00000000-0000-0000-0000-000000000000   # the Peterbilt project id
k: 20
modes: [HYBRID]
questionWeights: [0, 0.9]
maxQuestions: [10]
baselines: [SIMPLE, STRUCTURE]
questions:
  # Shows the form only; replace it, document and pages included.
  - id: none-01
    group: procedure
    question: "..."
    # The answer in a few words, for the person who checks it.
    expect:
      documents: ["first_manual.pdf", "second_manual.pdf"]
      pages: ["4-12", "87"]
```

Page labels are matched in every listed document, so a label that means another page in a second listed manual also counts. Where that would accept a wrong page, use `contains` for the answer's own words instead of `pages`.

## 6. Order

1. Choose the writer and send sections 3 and 5 with the 15 PDFs.
2. Meanwhile, refresh the documents and tune on the working set.
3. Fix the settings, add the chosen facet weight and rerank depth to the unseen set's grid, and score it once.
4. For another profession, start from its row in section 4 once its project has documents. Questions cannot be written before, because each needs the pages that answer it.
