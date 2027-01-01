# Model selection

Models were chosen by running them on this project's own tasks, not by reputation or size. The
scripts and raw results are in `tools/model-eval/` and `tools/speech-eval/`.

Most measurements were taken on the development machine (x86-64 Linux): **their speeds rank the
models against each other and are not the speeds on the phone**. What was measured on the phone
itself, a Nothing Phone (2a) Plus, is in "On the phone itself" below and decides which runtime runs
the language model.

## Summary

| Role | Chosen | File | Licence |
|---|---|---|---|
| Language model, on the graphics chip | **Gemma 4 E2B for LiteRT-LM** (used when installed) | 2.5 GB | Apache-2.0 |
| Language model, on the processor | **Gemma 4 E2B, Q4_K_M** | 3.1 GB | Apache-2.0 |
| Language model, small alternative | Qwen 3.5 2B, Q4_K_M | 1.3 GB | Apache-2.0 |
| Embeddings | **EmbeddingGemma 2, Q8** | 310 MB | Apache-2.0 |
| Speech, Hindi/Hinglish | **Whisper small, Hindi-tuned (vasista22), Q5** | 190 MB | Apache-2.0 |
| Speech, English / auto-detect | Whisper large-v3-turbo, Q5 | 574 MB | MIT |
| Hindi voice (fallback) | Piper hi_IN Pratham / Priyamvada | 67 MB | Voice data CC BY-NC-SA 4.0 |
| Voice activity | Silero VAD v6.2.0 (bundled in the app) | 0.9 MB | MIT |
| Speaker separation (optional) | pyannote segmentation 3.0 + 3D-Speaker CAM++ | 35 MB | MIT, Apache-2.0 |

Any other GGUF or whisper.cpp file can be imported in Settings > AI models > Import from file.

## On the phone itself (31 December 2026)

Nothing Phone (2a) Plus: Dimensity 7350 Pro (two fast cores, six slow ones, Mali-G615), 8 GB, about
3 GB free. The same questions and the app's own instructions each time; details in TESTING.md.

| | Gemma 4 E2B, LiteRT-LM 0.21.0, graphics chip | Gemma 4 E2B Q4_K_M, llama.cpp, two fast cores |
|---|---|---|
| File | 2.5 GB (weights of 2, 4 and 8 bits) | 3.1 GB |
| Reads | about 180 tokens a second of new text; 1,651 tokens of instructions in about 4 s | 18 a second |
| Writes | 11 to 12 tokens a second | 4.5 (four threads: 2.6; eight: 0.35) |
| An answer begins | 0.5 to 0.7 s after the request | several seconds |
| Forty questions on any subject | 38 right at temperature 0.3, 34 at 0.1 | 40 right (same file, on the laptop) |
| The right action for requests it had never seen | 23 of 25 and 26 of 30 | 28 of 30 (laptop) |
| A reply held to a form | No: constrained decoding is too slow in this version, replies are read loosely | Yes |
| The two fast cores | Free for hearing and the voice | Busy |
| On the processor alone (two threads) | reads 54, writes 7 to 8 | |

**Chosen: the LiteRT-LM file when it is installed**, because a spoken assistant is judged by how
soon it answers, and it begins at once and writes two and a half times as fast. It costs two wrong
facts in forty. The GGUF file is kept: it is what runs when the graphics chip cannot, what the
laptop tests run, and the more careful of the two.

Not compared on the phone: Gemma 3n E2B, Gemma 3 1B and Qwen 3.5 2B scored 37, 20 and 16 of 40 on
the same questions on the laptop and were not taken further. The other files of the LiteRT-LM
repository (for particular chips) were not tried. Meeting reports and the evening review, which
need long structured replies, were measured with the GGUF file only.

Lowering the temperature made the LiteRT-LM file worse, not better: its most likely word is wrong
for some facts ("Sydney" for the capital of Australia), and a little spread lets the right one in.

## Language model

Test (`tools/model-eval/eval_llm.py`): 14 spoken commands in Hindi, English and Hinglish to be
turned into structured actions; a Hinglish meeting transcript to be turned into a report (11 facts
checked, plus a check for invented content); an evening review in Hindi (7 facts); and three Hindi
replies read by hand. 4 threads, 4096 context, reasoning off.

| Model | File | Speed* | Intent | Dates | Times | Meeting facts | Invented | Review facts |
|---|---|---|---|---|---|---|---|---|
| Qwen 3.5 2B Q4_K_M | 1.28 GB | 18.2 tok/s | 14/14 | 4/7 | 4/4 | 11/11 | 0 | 7/7 |
| **Gemma 4 E2B Q4_K_M** | 3.11 GB | 15.2 tok/s | 13/14 | 5/7 | 4/4 | 11/11 | 0 | 7/7 |
| Qwen 3.5 4B Q4_K_M | 2.74 GB | 8.8 tok/s | 14/14 | 4/7 | 4/4 | 10/11 | 0 | 7/7 |
| Gemma 3 4B Q4_K_M | 2.49 GB | 10.2 tok/s | 13/14 | 4/7 | 4/4 | 8/11 | 0 | 7/7 |

\* generation speed on the development machine, 4 threads.

What decided it was the Hindi, which the table does not show:

- **Gemma 4 E2B**: natural, correct Hindi ("सुप्रभात। आज आपकी तीन प्राथमिकताएं हैं। आपको वेयरहाउस ऑडिट
  खत्म करना है...").
- **Qwen 3.5 2B**: confirmations sometimes in Roman script, garbled loanwords ("वार्हेर स्टोअर एडिट"),
  and one reply that answered as if it were the user.
- **Qwen 3.5 4B**: wrong name and a wrong weekday in Hindi; half the speed of Gemma 4 E2B.
- **Gemma 3 4B**: weaker extraction (8/11) and Roman transliteration appended in brackets.

Gemma 4 E2B's one intent miss (a decision request classed as chat) is corrected by a keyword rule.
With the final prompt and that rule, the engine integration test scores 10/10 on its command set.

**No model could do date arithmetic** (4-5 of 7): "परसों" resolved to today, "Friday" to the wrong
date. That is why dates and times are resolved by `DateTimeParser` and the model's are only a
fallback, accepted only when the sentence mentions a date or time at all.

Gemma 4 E4B (5.0 GB) was not tested: it does not fit comfortably beside Android on 8 GB.

### Memory and speed on the phone

Measured since; see "On the phone itself" above. What follows was written before and explains the
file's size.

Gemma 4 E2B's file is 3.1 GB because it carries large per-layer embedding tables that are read
sparsely; its working memory is much smaller than the file (the key-value cache at 4096 context is
about 36 MB, the scratch buffer about 0.5 GB at the default batch). The file is memory-mapped, so
those pages can be dropped and re-read under pressure. On the development machine the process
reached 4.3-4.5 GB resident, but about 1.3 GB of that was a re-packed copy of the weights made for
that machine's AMX instructions, which does not apply to the phone.

On the 8 GB phone it runs with about 3 GB free before loading and 1.3 to 1.8 GB free while working.
If it is too slow or the app is killed for memory:

1. Settings > AI > Memory use > **Memory saver**.
2. Settings > AI > Context size > **2048**.
3. Try 2, 3, 4 and 6 threads with **Measure speed on this phone**.
4. Install **Qwen 3.5 2B** (1.3 GB) and accept weaker spoken Hindi; confirmations and briefings
   are template-based and stay correct either way.

## Embeddings

Test (`tools/model-eval/eval_embed.py`): 24 personal facts saved in English, 24 questions about
them in Hindi, English and Hinglish, and 12 unrelated questions.

| | EmbeddingGemma 2 Q8 |
|---|---|
| Correct fact ranked first | 24/24 |
| Cosine of the correct fact | 0.76 - 0.90 (median 0.82) |
| Highest cosine for an unrelated question | 0.69 |
| Time per text | about 50 ms (development machine) |

The gap between 0.69 and 0.76 is where the retrieval threshold sits (`HybridRetriever`).

## Speed on the phone's kind of processor (version 1.5.0)

The phone (Nothing Phone (2a) Plus, Dimensity 7350 Pro) has two fast cores (Cortex-A715) and six slow ones;
published Geekbench 6 results are about 1,195 single-core and 2,630 multi-core, so heavy work runs on two
cores. To estimate its speed, the app's own native code was pinned to two efficiency cores of the development
laptop (i5-1335U), which score about the same per core, with two threads. This is an estimate: the phone's
vector instructions are narrower, so it may be slower still. The phone itself has not been measured.

| What | Model | On two phone-like cores |
|---|---|---|
| Writing a spoken request (45 recordings, 85 s of speech) | Whisper small, Hindi-tuned, 190 MB | **5.6 s a request** (3 times slower than the speech itself) |
| | **Streaming Zipformer, Hindi (Henil1/indic-lekhan, int8), 28 MB** | **0.4 s a request** (0.2 to 0.9 s) |
| Requests understood by the app's rules, same recordings | Whisper small with the vocabulary hint / streaming Zipformer | 45 of 45 / 43 of 45 |
| Saying 2 s of Hindi | Piper voice | 0.3 s |
| Classifying one sentence | Gemma 4 E2B | 16 s |
| Answering a question, instructions not read yet / already read | Gemma 4 E2B | first word after 8.8 s, done in 25 s / first word after 0.5 s, done in 7.5 s; 6 tokens a second |
| The same | Qwen 3.5 2B | first word after 20 s every time (it cannot keep its instructions), done in 27 to 29 s |

What follows from it:

- **Spoken requests use the streaming model.** It was trained for low-end phones on 328 hours of Hindi (AI4Bharat
  IndicVoices, Kathbath, Shrutilipi; 16% word error on conversational speech by its author's measurement) and
  writes Hindi script only. Whisper small stays available for long meeting recordings.
- **The language model no longer classifies spoken sentences.** The wording decides (a task, a finished task, an
  idea to weigh, a question), and the model only answers. Its instructions then stay read between questions.
- **The language model is not loaded when the assistant sheet opens.** Loading it took the two fast cores away
  from speech recognition.
- **Gemma 4 E2B stays the language model.** Qwen is not faster in use. A model of half the size would write about
  twice as fast, with weaker Hindi; none was tested.
- **A question asked by voice gets only the spoken Hindi answer** (1.6.1), not an English text for the screen as
  well. On two phone-like cores with Gemma 4 E2B the first sentence is ready to be spoken after 4 to 7 s and the
  whole answer after 8 to 10 s; with both texts it was 7.5 to 25 s.
- **Gemma 3 1B (806 MB) was tried as a faster model and rejected.** It wrote 9.3 tokens a second against 6, but it
  answered Hindi questions in Latin letters, and said "I do not have that saved" to "What is the capital of
  Australia?".
- **English requests go to Whisper tiny** (the wake-word model) when the streaming model's text makes no sense
  to the rules: 1.2 s on phone-like cores. An Indian-English streaming model (71 MB) was tried and was not better.
- No Hindi fine-tune of Whisper base or tiny in the app's format was found; an official sherpa-onnx streaming
  model for Hindi does not exist, the one used is a community model.

## Speech recognition

Test (`tools/speech-eval/eval_stt.py`): 30 human recordings from the public FLEURS Hindi set, and
12 of this app's command phrases spoken by the Piper Hindi voices. Greedy decoding with no
temperature fallback, as in the app.

| Model | File | Real Hindi WER | CER | Commands WER | Time / audio length* |
|---|---|---|---|---|---|
| **Whisper small, Hindi-tuned (vasista22)** | 190 MB | **12.7%** | 5.8% | **4.0%** | 0.27x |
| Whisper small, Hindi-tuned (ARTPARK Vaani) | 190 MB | 22.3% | 10.1% | 11.0% | 0.29x |
| Whisper large-v3-turbo | 574 MB | 28.5% | 12.8% | 14.0% | 1.12x |
| Whisper medium | 539 MB | 42.0% | 20.3% | 22.0% | 0.76x |
| Whisper small (stock) | 190 MB | 59.3% | 35.2% | 37.0% | 0.29x |
| Whisper small, Hindi-tuned (collabora) | 190 MB | 99.1% | 91.6% | 225% | 0.33x |
| Whisper base (stock) | 60 MB | 106% | 106% | 105% | 0.25x |

\* development machine, 8 threads; lower is faster.

- The Hindi-tuned small model is both the most accurate and, with stock small, the fastest. Stock
  base wrote Hindi in Urdu script; stock small mangled words ("मुजे दिस्टी भुटर").
- The collabora model transcribes the sentence correctly and then keeps generating without
  timestamps; it needs timestamp decoding and scored poorly in this configuration.
- **Provenance.** The Hindi-tuned file was produced here from `vasista22/whisper-hindi-small` with
  whisper.cpp's converter and quantiser; a public copy with the identical SHA-256
  (`6813fed7...`) is what the app downloads.
- The Hindi-tuned model writes English words in Devanagari ("डिस्ट्रीब्यूटर", "फ्राइडे"). The date
  parser maps the common ones back, and the language model reads them without trouble.
- **English.** For mostly-English speech set Settings > Voice > I speak > English and install
  large-v3-turbo. It is several times slower.

Limits of this test: FLEURS is read speech in quiet conditions and the command phrases are
synthetic. A real room, a real microphone, several people talking and strong accents will be
harder. Meeting transcripts should be treated as drafts.

### Decoding settings

Greedy decoding with temperature fallback switched off. With fallback on, a window that scores
poorly is re-decoded with random sampling, which for Hindi produced fluent nonsense ("उछक handheld
Tight"). A plain best-effort transcript is safer than an invented one.

## Wake words ("Hey Jeno")

Two approaches were measured on the laptop with the three offline Hindi voices saying "हे जेनो"
alone and followed by requests, at three speaking rates, against real Hindi read speech (FLEURS)
as "other speech". Synthetic voices are clean and consistent, so these numbers compare approaches;
they do not predict a real voice in a real room.

| Approach | Wake words caught | False wake-ups on other speech |
|---|---|---|
| Open-vocabulary keyword spotter (sherpa-onnx zipformer, GigaSpeech, 3.3 M parameters), best of six threshold settings | 66 of 108 (61%) | 4 in 44 minutes |
| Same, more spellings of the phrase, lower thresholds | 37 of 54 at best | up to 40 in 23 minutes |
| **Whisper tiny on the first 2.4 s of each utterance, compared by sound** (chosen) | **54 of 54** | 1 to 2 of about 120 utterance starts passed this first check |
| ... followed by the main speech model and `WakeDecision` (the whole chain) | right action for **49 of 54** | **0** in 12.3 minutes |

Why the keyword spotter failed: it is an English model, and it follows English pronunciation of
"deep" too closely to accept the Hindi voices' "दीप" reliably, while lowering its threshold let
ordinary speech through. Whisper tiny hears the phrase but spells it freely ("He Deep", "Head
deep", "hédip", "HD"), which is why the comparison is by sound (`WakeGate`), with the expected
spelling given as a hint.

The five misses in the whole chain were all the main speech model mishearing the *request* from a
synthetic voice ("कॉल" as "कौन" or "कार") or dropping the wake words before a non-phone request, not
the wake words being missed.

Cost: one check of about 65 ms (laptop, 2 threads) per utterance start, nothing during silence,
44 MB on disk. Phone timing and battery use are not measured; the acceptance run reports the time
per check on the phone.

Reproduce: `tools/speech-eval/make_wake_audio.py`, then the real-model test
`wakeWordsAreCaughtAndOtherSpeechIsIgnored`; the rejected approach with
`tools/speech-eval/eval_wakeword_kws.py`.

## Hindi voice

The phone's own offline Hindi voice (Google Speech Services) is preferred when installed: it is
checked to be on-device and not network-dependent. Otherwise the bundled Piper voice is used. The
Piper voices were used to generate the speech test audio, so they are known to produce
intelligible Hindi; how they sound on the phone's speaker was not assessed.

The Piper voices need the espeak-ng phonemiser, which sherpa-onnx removed in version 2.0. The app
therefore pins sherpa-onnx 1.13.8, the last release that includes it. See THIRD_PARTY.md for the
licensing consequence.

## Reproducing

```bash
# language models
python3 tools/model-eval/eval_llm.py --server <llama-server> --models a.gguf b.gguf --out tools/model-eval/results
# embeddings
python3 tools/model-eval/eval_embed.py --server <llama-server> --model embeddinggemma-2-Q8_0.gguf
# speech (needs FLEURS hi_in dev and fixtures from make_test_audio.py)
python3 tools/speech-eval/eval_stt.py --cli <whisper-cli> --models *.bin --fleurs <dir> --synthetic <dir> --out tools/speech-eval/results
```
