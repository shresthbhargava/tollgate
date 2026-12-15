# Cache evaluation: qqp-sample.tsv

Date: 2026-12-09. Embeddings: nomic-embed-text (Ollama). 500 same-meaning pairs, 500 different-meaning pairs.

- **Hit rate:** share of same-meaning pairs the cache would answer (higher saves more).
- **False hits:** share of different-meaning pairs that would get the wrong cached answer (lower is safer).

## By threshold

| Threshold | Hit rate | False hits | Hit rate with guard | False hits with guard |
|---|---|---|---|---|
| 0.80 | 94.6% (473) | 62.6% (313) | 59.2% (296) | 23.6% (118) |
| 0.85 | 86.4% (432) | 45.0% (225) | 56.4% (282) | 18.0% (90) |
| 0.88 | 78.2% (391) | 34.0% (170) | 52.8% (264) | 14.6% (73) |
| 0.90 | 69.6% (348) | 26.0% (130) | 48.6% (243) | 11.0% (55) |
| 0.92 | 58.0% (290) | 19.2% (96) | 42.6% (213) | 7.4% (37) |
| 0.94 | 44.2% (221) | 12.6% (63) | 33.0% (165) | 4.0% (20) |
| 0.96 | 27.2% (136) | 8.4% (42) | 22.2% (111) | 2.6% (13) |

## What each guard check does at threshold 0.92

| Check | Wrong answers it blocks | Correct hits it blocks |
|---|---|---|
| numbers | 15 | 27 |
| contacts | 0 | 0 |
| quotes | 4 | 3 |
| negation | 3 | 5 |
| names | 43 | 50 |

## Wrong answers the guard still lets through at 0.92

| Similarity | Question | Cached question |
|---|---|---|
| 0.976 | Why is my life getting so complicated? | Why is my life so complicated? |
| 0.933 | What is the smartest question besides this question? | What are the smartest questions that you have heard? |
| 0.967 | How do I buy used car in India? | Which used car should I buy in India? |
| 0.922 | Why are people evil? | Why are some people evil? Are they born that way or does life make them evil? |
| 0.948 | What is the weirdest thing about you? Are you proud of it? | What is the weirdest thing about you? |
| 0.974 | What is positive displacement pump and non positive displacement pump? | What is a positive displacement pump? |
| 0.973 | How can I make my first marriage anniversary special and memorable? | How can I make my first marriage anniversary memorable inexpensively? |
| 0.923 | How do i prepare for UPSC exams? | How can I prepare for UPSC exam at home? |
| 0.936 | How does rain affect flights and flying? | How do planes fly when it is raining? |
| 0.970 | What are the best sites to download anime? | What is the best site to download anime torrents? |
| 0.934 | Can an introvert become an extrovert? | Can an introvert and an extrovert be together? |
| 0.934 | Does it matter if you date a guy who is 4 years older than you? | Should I date a guy who is 4 years older than me? |
| 0.961 | Which is the most entertaining book you've read? | What is the most enjoyable book you've read? |
| 0.956 | How do you stick to your schedule? | What is the best way to stick with your schedule? |
| 0.971 | Are there any famous cases of pronoia (the opposite of paranoia)? | What are some good examples of pronoia, the opposite of paranoia? |
