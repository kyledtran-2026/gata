# Baseline evaluation: 68 technician questions, 2026-12-24

First scored run of `claude/scripts/peterbilt-questions.yaml` on the Peterbilt project (k 20, no baseline gaps). The documents were on their earlier extraction profile: the sampled trial of the same day repeats to the last digit, and the headings are the old ones.

## Results

| Level | Setting | Hit@5 | Hit@10 | Names a truck (46), @5 | Names a component (22), @5 |
|---|---|---|---|---|---|
| L0 | `SIMPLE VECTOR` | 50% | 59% | 21 | 13 |
| L0+ | `SIMPLE HYBRID` | 50% | 56% | 22 | 12 |
| L1 | `STRUCTURE VECTOR` | 40% | 51% | 13 | 14 |
| L2 | `VECTOR w0` | 40% | 49% | 13 | 14 |
| L3 | `HYBRID w0` | 41% | 54% | 15 | 13 |
| L4 | `HYBRID w0.9 q10` | 54% | 71% | 25 | 12 |

L0+ to L4 in the top 5: 11 gained, 8 lost (p = 0.65), so no demonstrated gain. Predicted questions (L3 to L4): 12 gained, 3 lost (p = 0.035).

## After the keyword fix, same day, no refresh

| Level | Setting | Hit@1 | Hit@5 | Hit@10 |
|---|---|---|---|---|
| L0 | `SIMPLE VECTOR` | 12 | 34 | 40 |
| L0+ | `SIMPLE HYBRID` | 14 | 39 | 43 |
| L3 | `HYBRID w0` | 21 | 38 | 42 |
| L4 | `HYBRID w0.9 q10` | 17 | 39 | 46 |

Counts of 68. Every question gets keyword results. The fix lifts simple RAG as much as GATA: L0+ to L4 in the top 5 is 10 gained, 10 lost; in the top 10, 9 gained, 6 lost (p = 0.61). Predicted questions add little beside working keywords: L3 to L4 in the top 5, 2 gained, 1 lost. The back cover is no longer the first hit for any question on L4, and an index page for one. The vector-only levels are unchanged, as they must be without a refresh.

## After the refresh, 2026-12-26

All documents on `peterbilt-manuals`, document lines from the file names, no subjects, no facets, no reranker. Counts of 68, before and after:

| Level | Setting | Hit@1 | Hit@5 | Hit@10 | Hit@20 |
|---|---|---|---|---|---|
| L0+ | `SIMPLE HYBRID` | 14, 14 | 39, 39 | 43, 43 | 50, 50 |
| | `STRUCTURE HYBRID` | 19, 23 | 40, 44 | 47, 49 | 56, 59 |
| L2 | `VECTOR w0` | 15, 16 | 27, 32 | 33, 42 | 47, 50 |
| | `KEYWORD` | 19, 26 | 32, 40 | 39, 46 | 46, 51 |
| L3 | `HYBRID w0` | 21, 26 | 38, 41 | 42, 47 | 55, 56 |
| L4 | `HYBRID w0.9 q10` | 17, 25 | 39, 40 | 46, 47 | 56, 58 |

- L0+ to L4: @1 17 gained, 6 lost (p = 0.035); @5 10 gained, 9 lost (p = 1); @20 11 gained, 3 lost (p = 0.06). Four cutoffs were looked at, so the single p at @1 is a hint, not a result.
- **`STRUCTURE HYBRID` uses no model output and is not beaten by L4:** @5 L4 gains 2 and loses 6 (p = 0.29). On these questions the figure, table and question steps show no gain beside structure, names and keywords. Only 5 questions are about drawings, so the set says little about figure descriptions.
- Predicted questions, L3 to L4 @5: 2 gained, 3 lost.
- Misses of L4: 25 `RANKING`, 3 `PASSAGE`, 0 `DOCUMENT`. The page of 23 of the 25 is among the first 50 candidates, so the reranker is tried next.
- The working set (61 questions) agrees: @5 `SIMPLE HYBRID` 57.4%, `HYBRID w0` 60.7%, L4 57.4%; L0+ to L4 9 gained, 9 lost.
- Two documents were refreshed after the baselines were built (the 2017 conventional manual and one copy of the steer axle manual). SIMPLE's text does not depend on the refresh; STRUCTURE still had the old headings of the conventional manual, so its score may change.

## Causes

The causes as found in the first run.

1. **Chunks do not say which truck they are about.** SIMPLE's header is the file name (`model_520_operators_manual`); step 400's document line is the printed id and title and uses the file name only when both are missing. The right manual is among the top 3 for 45 of 68 questions on L0 and 34 on L4. L1 loses to L0 only on questions that name a truck. To confirm: the document lines actually stored.
2. **Keyword search finds nothing for a full question.** `websearch_to_tsquery` requires every word. 37 of the 68 questions get no keyword result at all, on the live index and on SIMPLE.
3. **Index and back-cover chunks rank first.** Through their predicted questions ("What is the website for Peterbilt driver resources?") they are the first hit for 12 of 68 questions on L4, and for none on L0.

## Rules for the next run

- Fixes 1 to 3 come from reading these 68 questions, so this set measures progress only. The proposal's numbers need new questions that nobody has looked at while fixing.
- A change to the keyword search applies to the baselines too.
