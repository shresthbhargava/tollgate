# CivicOS classification replay through Tollgate

Date: 2026-12-15. Model: `ollama/qwen2.5-coder` via Tollgate. 182 complaints (written for this test, not real traffic), 49 categories.

Setup: chat on the GPU Ollama, embeddings on a separate CPU-only Ollama. Tollgate settings as shipped (embedding budget 250 ms).

## Style `today-temperature-0`

| | |
|---|---|
| Answered from cache | 20 of 182 (11%) (exact 20, semantic 0) |
| Similar question found, refused by the safety guard | 0 |
| Cached answers that differ from the model's own answer | 0 of 20 (0%) |
| ...of which the model was right and the cache made it wrong | 0 |
| Right category, as served | 162 of 182 (89%) |
| Right category, model alone (cache off) | 162 of 182 (89%) |
| Median time, answered from cache | 9 ms |
| Median time, answered by the model | 798 ms |

## Style `new`

| | |
|---|---|
| Answered from cache | 20 of 182 (11%) (exact 20, semantic 0) |
| Similar question found, refused by the safety guard | 71 |
| Cached answers that differ from the model's own answer | 0 of 20 (0%) |
| ...of which the model was right and the cache made it wrong | 0 |
| Right category, as served | 160 of 182 (88%) |
| Right category, model alone (cache off) | 160 of 182 (88%) |
| Median time, answered from cache | 5 ms |
| Median time, answered by the model | 469 ms |

