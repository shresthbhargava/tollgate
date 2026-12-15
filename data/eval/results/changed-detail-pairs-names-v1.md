# Cache evaluation: changed-detail-pairs.tsv

Date: 2026-12-09. Embeddings: nomic-embed-text (Ollama). 30 same-meaning pairs, 54 different-meaning pairs.

- **Hit rate:** share of same-meaning pairs the cache would answer (higher saves more).
- **False hits:** share of different-meaning pairs that would get the wrong cached answer (lower is safer).

## By threshold

| Threshold | Hit rate | False hits | Hit rate with guard | False hits with guard |
|---|---|---|---|---|
| 0.80 | 96.7% (29) | 100.0% (54) | 93.3% (28) | 18.5% (10) |
| 0.85 | 93.3% (28) | 98.1% (53) | 90.0% (27) | 18.5% (10) |
| 0.88 | 86.7% (26) | 94.4% (51) | 83.3% (25) | 18.5% (10) |
| 0.90 | 73.3% (22) | 90.7% (49) | 70.0% (21) | 14.8% (8) |
| 0.92 | 63.3% (19) | 87.0% (47) | 60.0% (18) | 13.0% (7) |
| 0.94 | 50.0% (15) | 72.2% (39) | 46.7% (14) | 11.1% (6) |
| 0.96 | 33.3% (10) | 61.1% (33) | 33.3% (10) | 9.3% (5) |

## What each guard check does at threshold 0.92

| Check | Wrong answers it blocks | Correct hits it blocks |
|---|---|---|
| numbers | 17 | 0 |
| contacts | 2 | 0 |
| quotes | 2 | 0 |
| negation | 7 | 0 |
| names | 15 | 1 |

## Different-meaning pairs by category at 0.92

| Category | Pairs | False hits without guard | False hits with guard |
|---|---|---|---|
| number | 18 | 16 | 0 |
| name | 12 | 12 | 0 |
| negation | 8 | 8 | 1 |
| contact | 3 | 2 | 0 |
| quote | 3 | 2 | 0 |
| hard | 10 | 7 | 6 |

## Wrong answers the guard still lets through at 0.92

| Similarity | Question | Cached question |
|---|---|---|
| 0.980 | Is the event refundable? | Is the event non-refundable? |
| 0.966 | How do I increase my credit limit? | How do I decrease my credit limit? |
| 0.971 | Is coffee good for health? | Is coffee bad for health? |
| 0.923 | How do I delete my account? | How do I deactivate my account? |
| 1.000 | Upgrade my plan | Downgrade my plan |
| 0.945 | What time does the store open? | What time does the store close? |
| 0.998 | How do I convert celsius to fahrenheit? | How do I convert fahrenheit to celsius? |
