# CivicOS classification replay through Tollgate

Date: 2026-12-15. Model: `ollama/qwen2.5-coder` via Tollgate. 182 complaints (written for this test, not real traffic), 49 categories.

Setup: as run 2 (embedding budget 250 ms). The new prompt now sends the complaint exactly as typed, without the Citizen complaint label and quotation marks.

## Style `new`

| | |
|---|---|
| Answered from cache | 32 of 182 (18%) (exact 20, semantic 12) |
| Similar question found, refused by the safety guard | 8 |
| Cached answers that differ from the model's own answer | 3 of 32 (9%) |
| ...of which the model was right and the cache made it wrong | 2 |
| Right category, as served | 156 of 182 (86%) |
| Right category, model alone (cache off) | 158 of 182 (87%) |
| Median time, answered from cache | 10 ms |
| Median time, answered by the model | 517 ms |

Cached answers that differ from the model's own:

| Complaint | Cache gave | Model gives | Right answer |
|---|---|---|---|
| Ek hafte se kachra uthane koi nahi aaya | ROAD_DAMAGE | WASTE_MANAGEMENT | WASTE_MANAGEMENT or MUNICIPAL_SERVICES |
| Fair price shop dealer demands an extra 200 rupees before handing over rice | PDS_ISSUE | CONSUMER_ISSUE | PDS_RATION or CORRUPTION or PDS_ISSUE |
| Teen din se hamare mohalle mein paani nahi aa raha | ROAD_DAMAGE | WATER_SUPPLY_FAILURE | WATER_SUPPLY_FAILURE |

