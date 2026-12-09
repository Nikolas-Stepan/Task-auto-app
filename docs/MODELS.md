# On-device models

Spillway uses three separate model roles. Each has its own interface in `core/`, so one can never stand in for
another without that being visible in the UI.

| Role | Interface | Engine | Shipped? |
|---|---|---|---|
| Speech → text | `SpeechToText` | whisper.cpp v1.9.6 via JNI (`libspillway_whisper.so`) | Downloaded in the app |
| Splitting + extraction | `GenerativeLlm` / `TaskExtractor` | llama.cpp b13119 via JNI (`libspillway_llama.so`) | Downloaded in the app |
| Decisions (category, urgency, reminder frequency, needs-clarification, recurrence hint) | `DecisionModel` | Built-in linear classifier | Bundled (513 KB) |

**One model at a time.** `CapturePipeline` acquires a model, uses it and releases it before the next stage. On an
8 GB phone, Whisper small and Qwen3 1.7B together would be around 2.3 GB of RAM, on top of the system and the app.
Sequential loading keeps the peak at the larger of the two. The decision classifier is about 0.5 MB and stays
loaded.

## Catalogue

| Model | File | Disk | RAM while loaded* | Checksum | Licence |
|---|---|---|---|---|---|
| Whisper base (recommended) | `ggml-base.bin` | 142 MB | ~310 MB | SHA-1 pinned from whisper.cpp's model table | MIT |
| Whisper small | `ggml-small.bin` | 466 MB | ~850 MB | SHA-1 pinned | MIT |
| Whisper tiny | `ggml-tiny.bin` | 75 MB | ~200 MB | SHA-1 pinned | MIT |
| Qwen3 1.7B Q4_K_M (recommended; Unsloth quantisation) | `Qwen3-1.7B-Q4_K_M.gguf` | ~1.1 GB | ~1.5 GB | SHA-256 from Hugging Face's LFS metadata at download time | Apache-2.0 |
| Qwen3 1.7B Q8_0 (official Qwen GGUF) | `Qwen3-1.7B-Q8_0.gguf` | ~1.8 GB | ~2.3 GB | SHA-256 from HF LFS | Apache-2.0 |
| Qwen3 0.6B Q8_0 (official) | `Qwen3-0.6B-Q8_0.gguf` | ~640 MB | ~900 MB | SHA-256 from HF LFS | Apache-2.0 |

\* **Estimates**, not measurements: file size plus KV cache (4096-token context for the LLM) plus runtime
overhead. They haven't been measured on the target phone.

You can also add a model by `https://` URL, optionally with a SHA-256. Without a hash it's marked **unverified**,
and Spillway asks before downloading it.

### Download behaviour (tested in `ModelDownloaderTest`)

- Resumes with an HTTP `Range` request after an interruption. If the server ignores `Range`, it restarts cleanly.
- Verifies the checksum before the file is moved into place. On a mismatch the file is deleted and the state is
  *Failed*.
- Checks free storage before starting.
- Cancel keeps the partial file so the next download resumes. Delete removes everything.
- Runs as a foreground WorkManager job with a progress notification. Network failures retry with back-off.

### States shown in the app

*Not installed* (with "Resume" if part of the file is already there) · *Downloading* (progress) · *Verifying* ·
*Installed* (verified or unverified, in use or not) · *Failed* (the reason, plus retry) · *Not supported* (for
example a build without native libraries, a non-64-bit device, or too little RAM). If a model fails to load, the
error is shown on its card and capture falls back, with a label saying so.

## How extraction avoids inventing things

1. Qwen3 runs with `/no_think` and a **GBNF grammar** that only allows the extraction JSON shape.
2. `ExtractionValidator` checks every field against the transcript. A deadline, person, merchant or amount whose
   evidence isn't in your words is dropped, and a clarification question may be added in its place.
3. If the output can't be parsed, Spillway uses the rule-based parser, and the review screen says it did.
4. Values carry provenance: `USER_STATED` (with the words that justify them), `AI_SUGGESTED`, `DEFAULT` or
   `USER_EDITED`.

## The decision model and Laya

The request was for a separate decision model, **Laya** if it can run, otherwise a clearly labelled lightweight
classifier. This build ships the classifier.

### What is known about Laya

From web search results only. None of the pages themselves could be opened (see below).

- It is described as an open-weight, Apache-2.0 "typed decision model" built on ModernBERT. It is positioned as a
  local alternative to a hosted decision service, with three answer types (choice, score, yes/no probability).
- Unsloth documents serving it locally behind a compatible HTTP API on CPU or GPU
  ([unsloth.ai/docs/models/decision-laya](https://unsloth.ai/docs/models/decision-laya)). See also
  [KDnuggets: "Meet Laya"](https://kdnuggets.com/meet-laya-a-fast-open-source-typesafe-jev-alternative-that-runs-without-a-gpu)
  and [a ZimaSpace overview](https://shop.zimaspace.com/blogs/tech-ai-hub/laya-open-source-decision-model-local-ai).
- Reported accuracy is mixed. One paper reports base Laya only slightly above a random baseline zero-shot, and
  much better after fine-tuning ([arXiv 2609.28940](https://arxiv.org/pdf/2609.28940)).

### Exact blocker

1. **Unreachable from the build environment.** unsloth.ai, kdnuggets.com, shop.zimaspace.com and huggingface.co
   were all refused by the environment's network policy. Because of that, none of the following could be
   obtained: the model repository id, the weight files and their checksums, the tokenizer, or the input and output
   format.
2. **No verified Android runtime path.** A ModernBERT encoder would need ONNX Runtime Android (or a GGUF
   encoder path in llama.cpp) plus Laya's own task head. Neither could be checked against the real files.
3. Without the files, nothing could be tested, and shipping an untested model as "Laya" would break the rule
   that the decision model must be honestly labelled.

### What ships instead

`LinearDecisionClassifier`: multinomial logistic regression over hashed word n-grams and structural features (has
a date, days until due, mentions people, has an amount, open questions).

- The weights are `core/src/main/resources/decision/decision-model-v1.json` (513 KB), trained by
  `DecisionTrainer` on 4,507 templated synthetic examples. Regenerate them with `./gradlew -PcoreOnly=true
  :core:trainDecisionModel`.
- **Measured**: 23 of 24 (0.96) on a small hand-written held-out set (`DecisionClassifierTest`). The one miss was
  "Take the recycling out", classified as HEALTH instead of HOME. This is a sanity check, not a benchmark: the
  set is tiny and written by the same author as the templates.
- It is not an LLM (`EngineKind.DECISION_CLASSIFIER`, asserted in a test). Its suggestions are always marked
  **suggested**, with their confidence. A suggested reminder frequency replaces the default only at 0.6 confidence
  or above, and a "needs clarification" flag only at 0.7 or above.
- The Models screen and every review screen name it: "Built-in task classifier v1 … Fallback for the Laya decision
  model".

### Adding Laya later

Implement `DecisionModel` (for example with ONNX Runtime Android plus the Laya tokenizer), expose it through
`ModelManager.decisionSlot`, and add a catalogue entry with a pinned SHA-256. The pipeline, UI labels and
provenance tags already treat the decision model as its own role.

## Measurements vs. estimates

| Figure | Kind | Where |
|---|---|---|
| Host x86-64, llama bridge with a random-weight 2-layer test model: 334-token prompt in 9 ms, 11 tokens in 280 ms | **Measured**, but only plumbing; says nothing about phone speed | `NativeBridgeTest` |
| Host x86-64, whisper bridge with whisper.cpp's random-weight test model: 11 s of audio in ~1.0–1.3 s | **Measured**, plumbing only | `NativeBridgeTest` |
| Decision classifier: 23/24 held-out | **Measured** (tiny set) | `DecisionClassifierTest` |
| RAM per model (table above) | **Estimate** | `ModelCatalog` |
| Speed on a Galaxy S24 FE (Exynos 2400e) | **Not measured** | Needs the APK on the phone |
