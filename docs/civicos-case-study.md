# Case study: CivicOS through Tollgate

CivicOS is a civic-complaints site for India (Java, Spring Boot). It makes two AI calls:
- When no keyword matches a citizen's complaint, an LLM picks one of 49 categories.
- When a citizen drafts an RTI (Right to Information) application, an LLM writes four questions.

This milestone sent those calls through Tollgate and measured what Tollgate's cache does to them.

Everything ran on one laptop (i5-12450HX, RTX 3050 6 GB). The complaints were **written for this test, not real traffic**, and the numbers depend on how the test set was built (see "What the numbers don't show").

## Short version

- CivicOS's AI had been failing quietly: Groq retired the model it called. Fixed, and made configurable so it can go through Tollgate.
- The first numbers changed the plan four times. Each change came from a measurement, not a guess:
  1. CivicOS's prompt couldn't be cached at all.
  2. Its layout made every complaint look like every other one. The safety guard refused all 161 such matches, though partly by luck of the prompt format (see finding 3).
  3. On a 6 GB GPU, one Ollama can't serve chat and embeddings together.
  4. A pair of quotation marks in the new prompt turned semantic matching off.
- With all of that fixed, semantic matching gave the **wrong category 2 times in 12**: romanized Hindi (Hinglish) complaints look alike to the embedding model. A wrong category sends a citizen to the wrong department, so classification now uses **exact matches only**. That needed a new Tollgate option, `X-Tollgate-Cache: exact`. Exact repeats were never wrong.
- End to end, real CivicOS through Tollgate to Groq (times inside Tollgate):
  - A classification took 1.69 s; the same complaint again took 8 ms.
  - An RTI draft took 1.5 s; the same request again took 9 ms.

## How it was measured

A replay tool in CivicOS (`./gradlew replayClassification`) sends 182 labelled complaints through Tollgate with CivicOS's prompt.

**The complaints:** 54 topics. Each topic is written three ways (English, reworded English, Hinglish), and 20 originals are repeated word for word. Some CivicOS categories overlap, such as `POWER_FAILURE` and `ELECTRICITY_FAILURE`, so a label lists every right answer.

**The model:** local Ollama (`qwen2.5-coder`, 7B), not Groq. Groq's free tier for its current models allows 100 requests a day, and the replay needs about 1,500.

Every complaint is sent twice: once normally, and once with the cache off, which gives the model's own answer. **A cached answer that differs from the model's own answer is a mistake made by the cache, not by the model.**

## Results

| Run | Prompt | Answered from cache | Similar question found, guard refused | Cache answers that differ from the model's | Right category, as served / model alone |
|---|---|---|---|---|---|
| 1 | CivicOS's prompt before this change (temperature 0.1) | 0 (not cacheable) | 0 | – | 89% / 89% |
| 2 | Same prompt at temperature 0, embeddings on a separate Ollama | 20 exact | 0 (embedding too slow, lookup skipped) | 0 of 20 | 89% / 89% |
| 2 | New prompt, first version (complaint in quotation marks) | 20 exact | 71 | 0 of 20 | 88% / 88% |
| 3 | Same as run 2, embedding budget raised to 5 s to let the semantic layer run | 20 exact | **161** | 0 of 20 | 89% / 89% |
| 4 | New prompt: list in the system message, bare complaint last | 20 exact + 12 semantic | 8 | **3 of 32** (2 made a right answer wrong) | 86% / 87% |

Median time: about 5–10 ms from the cache, about 0.5–0.8 s from the local model.

Full reports, with every complaint's result: [data/eval/civicos](../data/eval/civicos).

## What each finding was

### 1. CivicOS's AI had been failing quietly

CivicOS called `llama-3.3-70b-versatile`, which Groq has retired. Every call failed, and CivicOS caught the error and used template questions instead, so nobody noticed.

Groq's replacements (`openai/gpt-oss-*`) reason before they answer. With CivicOS's `max_tokens: 30` they spend all 30 tokens thinking and return an empty answer. Changing the model name alone would not have fixed it. The calls now allow 400 and 1,500 tokens.

### 2. The old prompt could not be cached

Classification used temperature 0.1 and RTI used 0.3. A gateway can only reuse an answer when the same question always gets the same answer, so Tollgate caches only temperature 0. Both calls now use temperature 0: the same complaint should always get the same category anyway.

### 3. The old layout made every complaint look like every other one

The old prompt put the 6,000-character category list and the complaint together in the last message. Tollgate's semantic cache compares last messages, so it was comparing 6,000 identical characters plus a sentence.

- With the lookup allowed to run (run 3), **every one of the 161 new complaints matched an earlier one** above the 0.92 threshold.
- In 53 of them, no complaint on the same topic had come before, so the match could only have been to an unrelated complaint. Example: "Narcotics are being peddled outside the college entrance" matched "Thick black smoke from an industrial unit".
- **The safety guard refused all 161**, so no wrong category was served.

That outcome was partly luck. The old prompt also puts the complaint in quotation marks, and the guard requires quoted text to match exactly, so any two different complaints were refused. Without the quotes, the guard would have had to catch 161 near-identical messages on numbers and names alone. The fix belongs in the app: CivicOS now puts the category list in the system message and only the complaint in the last message.

### 4. A 6 GB GPU can't hold the chat model and the embedding model together

In run 1 the semantic lookup never ran. The chat model takes 5.4 GB of the 6 GB, so Ollama swapped models on every request:
- an embedding right after a chat took 6.7 s
- a chat right after an embedding took 49 s

Tollgate gives each embedding 250 ms. It skipped the semantic lookup, and chat answers stayed at about 0.4–0.7 s instead of waiting.

Embeddings on a separate CPU-only Ollama take about 45 ms. Tollgate now has an `EMBEDDING_URL` setting for this.

### 5. Quotation marks turned semantic matching off

The first new prompt sent `Citizen complaint: "..."`. Tollgate's guard requires quoted text to match exactly (for requests like `Translate "good morning"`), so any two complaints differed and every match was refused (71 times). The prompt now sends the complaint exactly as typed.

### 6. Hinglish is the embedding model's weak spot

With the bare complaint (run 4), 12 complaints were answered from the semantic cache:
- **All 10 English matches were right.**
- **Both Hinglish matches were wrong.** "Ek hafte se kachra uthane koi nahi aaya" (garbage) and "Teen din se hamare mohalle mein paani nahi aa raha" (water) each matched a Hinglish complaint about flood relief, at similarity 0.921, and got its category.
- That flood complaint had itself been misclassified by the model, so the cache passed one mistake on to two more complaints.
- The guard caught two other Hinglish matches to unrelated complaints, one of them because the amounts differed (25,000 vs 50,000 rupees).

`nomic-embed-text` is trained mostly on English. Romanized Hindi sentences look alike to it whatever they say.

**Decision:** CivicOS's classification sends `X-Tollgate-Cache: exact`. Repeats are still answered from the cache in about 5 ms with no mistakes, and no embedding is made. RTI drafts keep the full cache, since their prompt is a fixed template of department, issue and state.

## End to end

The real CivicOS app ran with `AI_BASE_URL` pointing at Tollgate, with a team key and the model alias `fast` (Groq, then Gemini, then local Ollama). Tollgate's usage table records each call:

| Call | Provider | Tokens (in + out) | Cost | Time |
|---|---|---|---|---|
| Classify a Hinglish garbage complaint | Groq `openai/gpt-oss-20b` | 1,480 + 65 | $0.000275 | 1,690 ms |
| Same complaint again | Tollgate exact cache | 0 | $0 | 8 ms |
| RTI questions (waste management, Madhya Pradesh) | Groq `openai/gpt-oss-20b` | 214 + 840 | $0.000339 | 1,503 ms |
| Same RTI request again | Tollgate exact cache | 0 | $0 | 9 ms |

The LLM classified the complaint correctly (`WASTE_MANAGEMENT`). Costs use prices not yet confirmed on Groq's pricing page.

## Bugs found in CivicOS, not fixed here

These existed before this change:
1. **A keyword match can override meaning.** "Narcotics are being peddled outside the college entrance" never reaches the LLM: the keyword search matches "college" and answers `HIGHER_EDUCATION`.
2. **CivicOS can show a different category from the one the LLM picked.** After the LLM answers, CivicOS searches again with that category's keywords and shows the first row found. For the garbage complaint the LLM said `WASTE_MANAGEMENT`, but the page showed `WATER_SUPPLY_FAILURE`.

## What the numbers don't show

- **The cache hit rate is set by the test set.** The 20 exact hits are the 20 repeats I wrote in, so 11% is not a prediction for real traffic. CivicOS doesn't log searches, so there is no real traffic to measure yet.
- The replay used a local 7B model. Groq's model may classify better or worse. The cache findings (which answers the cache changes) don't depend on the model being good.
- 182 complaints is small: "2 of 12" is a reason for caution, not a precise error rate.
- One laptop, one run of each setup.

## Reproduce

Tollgate running, with embeddings on a CPU-only Ollama in WSL:

```bash
OLLAMA_MODELS=/usr/share/ollama/.ollama/models OLLAMA_NOPRUNE=1 OLLAMA_HOST=127.0.0.1:11435 CUDA_VISIBLE_DEVICES=-1 ollama serve
```

```powershell
$env:EMBEDDING_URL = 'http://host.docker.internal:11435/v1'; docker compose up -d --build gateway
```

Then, in CivicOS:

```powershell
$env:TOLLGATE_ADMIN_SECRET = 'your admin secret'; .\gradlew.bat replayClassification
```

Settings: `REPLAY_STYLES` (`today`, `today-temperature-0`, `new`), `REPLAY_MODEL` (default `ollama/qwen2.5-coder`), `REPLAY_OUT`, `REPLAY_NAME`.
