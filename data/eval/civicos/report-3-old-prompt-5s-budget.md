# CivicOS classification replay through Tollgate

Date: 2026-12-15. Model: `ollama/qwen2.5-coder` via Tollgate. 182 complaints (written for this test, not real traffic), 49 categories.

Setup: as run 2, but the embedding budget raised to 5 s so today's prompt layout can reach the semantic cache. Not a shipped setting: this shows what the cache would do with that layout.

## Style `today-temperature-0`

| | |
|---|---|
| Answered from cache | 20 of 182 (11%) (exact 20, semantic 0) |
| Similar question found, refused by the safety guard | 161 |
| Cached answers that differ from the model's own answer | 0 of 20 (0%) |
| ...of which the model was right and the cache made it wrong | 0 |
| Right category, as served | 162 of 182 (89%) |
| Right category, model alone (cache off) | 162 of 182 (89%) |
| Median time, answered from cache | 5 ms |
| Median time, answered by the model | 2878 ms |

