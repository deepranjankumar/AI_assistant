| Check (Android arm64 build, emulated cortex-a710) | Result | Detail |
|---|---|---|
| ARM kernels in use match the phone's variant | Passed | n_threads = 2 (n_threads_batch = 2) / 224 / CPU : NEON = 1 / ARM_FMA = 1 / FP16_VA = 1 / MATMUL_INT8 = 1 / SVE = 1 / DOTPROD = 1 / SVE_CNT = 16 / REPACK = 1 / |
| Gemma 4 E2B: ARM continuation agrees with x86 | Passed | 12 leading words identical; ARM: ":

1. **Prioritization:** Deciding what absolutely *must* get done.
2. **Time Blocking" (77 s under emulation) |
| Gemma 4 E2B on ARM: commands understood, valid JSON, Hindi confirmation | Passed | 4/4 intents, 4/4 Hindi confirmations; e.g. कल शाम 6 बजे शर्मा जी के साथ मीटिंग रख दो। |
| EmbeddingGemma 2 on ARM: vectors equal x86 and retrieval ranks correctly | Passed | cosine between ARM and x86 vectors: [0.9999, 0.9999, 0.9999, 0.9999]; cross-language retrieval correct: True |
| Whisper Hindi-tuned on ARM: spoken commands transcribed | Passed | कल मुझे डिस्ट्रीब्यूटर से मिलना है; आज शाम चार बजे बैंक को कॉल करने की याद दिलाना; परसों सुबह दस बजे डॉक्टर के पास जाना है |
| Voice-activity detection and long-audio decoding: ARM agrees with x86 | Passed | 2 segments on ARM, 2 on x86, identical segment times: True, text agreement 0.915 (283 s under emulation) |
