package com.deepranjan.ai.ai

enum class ModelKind(val label: String, val purpose: String) {
    LLM("Language model", "Understands commands, answers questions, writes reports"),
    EMBEDDING("Memory search model", "Finds remembered facts by meaning, across Hindi and English"),
    STT("Speech recognition", "Turns your voice and meeting recordings into text"),
    TTS("Hindi voice", "Speaks replies in Hindi without the phone's own voice engine"),
    SPEAKER("Speaker separation", "Labels who spoke when in meeting recordings"),
    WAKE("Wake words", "Listens for \"Hey Jeno\" so the assistant can be used without touching the phone")
}

data class ModelFile(
    val name: String,
    val url: String,
    val sha256: String,
    val bytes: Long,
    /** A .tar.bz2 bundle that is unpacked into the model folder after verification. */
    val archive: Boolean = false
)

data class ModelSpec(
    val id: String,
    val kind: ModelKind,
    val title: String,
    val summary: String,
    val license: String,
    val files: List<ModelFile>,
    val recommended: Boolean = false,
    /** STT only: tuned for Hindi/Hinglish; other speech should go to a multilingual model. */
    val hindiTuned: Boolean = false
) {
    val totalBytes: Long get() = files.sumOf { it.bytes }
}

/**
 * Models the app knows how to download and verify. Chosen by measurement on this project's own
 * Hindi/English/Hinglish tasks (see docs/MODEL_SELECTION.md); every file is pinned to a SHA-256.
 * Any other GGUF / ggml file can be added with "Import from file".
 */
object ModelCatalog {
    private const val HF = "https://huggingface.co"
    private const val SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download"

    /** The language model in the form made for a phone's graphics chip (run by LiteRT-LM). Used before the others when it is installed. */
    const val LITERT_LLM_ID = "llm-gemma4-e2b-litert"

    val all: List<ModelSpec> = listOf(
        ModelSpec(
            id = LITERT_LLM_ID, kind = ModelKind.LLM, title = "Gemma 4 E2B for the graphics chip (LiteRT-LM)", recommended = true,
            summary = "The same Gemma 4 E2B, run on the phone's graphics chip: an answer begins after half a second and is written about two and a half times as fast " +
                "(measured on a Dimensity 7350: 11 to 12 tokens a second against 4.5), and the fast cores are left to hearing and the voice. " +
                "A little less exact on facts than the file below (38 of 40 against 40 of 40). The first use prepares it for the phone, about a minute. 2.5 GB.",
            license = "Apache-2.0 (Google)",
            files = listOf(ModelFile("gemma-4-E2B-it.litertlm", "$HF/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
                "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415", 2_481_831_936))
        ),
        ModelSpec(
            id = "llm-gemma4-e2b", kind = ModelKind.LLM, title = "Gemma 4 E2B (Q4_K_M)", recommended = true,
            summary = "Best Hindi and best meeting/review extraction of the phone-sized models tested; used when the one above is not installed or the graphics chip cannot run it. 3.1 GB.",
            license = "Apache-2.0 (Google)",
            files = listOf(ModelFile("gemma-4-E2B-it-Q4_K_M.gguf", "$HF/unsloth/gemma-4-E2B-it-GGUF/resolve/main/gemma-4-E2B-it-Q4_K_M.gguf",
                "740185b21d22ceb83a11c3aa62ad5842ef32c70f6096d756bbee85a1e4ec34b8", 3_106_738_272))
        ),
        ModelSpec(
            id = "llm-qwen35-2b", kind = ModelKind.LLM, title = "Qwen 3.5 2B (Q4_K_M)",
            summary = "Smaller and faster (1.3 GB). Good at structured extraction, noticeably weaker spoken Hindi.",
            license = "Apache-2.0 (Alibaba)",
            files = listOf(ModelFile("Qwen3.5-2B-Q4_K_M.gguf", "$HF/unsloth/Qwen3.5-2B-GGUF/resolve/main/Qwen3.5-2B-Q4_K_M.gguf",
                "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223", 1_280_835_840))
        ),
        ModelSpec(
            id = "wake-tiny", kind = ModelKind.WAKE, recommended = true, title = "Whisper tiny (Q8)",
            summary = "Writes requests spoken in English, which the streaming Hindi model cannot, and listens for \"Hey Jeno\". 44 MB.",
            license = "MIT (OpenAI Whisper, whisper.cpp conversion)",
            files = listOf(ModelFile("ggml-tiny-q8_0.bin", "$HF/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q8_0.bin",
                "c2085835d3f50733e2ff6e4b41ae8a2b8d8110461e18821b09a15c40c42d1cca", 43_537_433))
        ),
        ModelSpec(
            id = "embed-gemma2", kind = ModelKind.EMBEDDING, title = "EmbeddingGemma 2 (Q8)", recommended = true,
            summary = "Multilingual memory search: 24/24 on this project's Hindi/English/Hinglish retrieval test. 310 MB.",
            license = "Apache-2.0 (Google)",
            files = listOf(ModelFile("embeddinggemma-2-Q8_0.gguf", "$HF/ggml-org/embeddinggemma-2-GGUF/resolve/main/embeddinggemma-2-Q8_0.gguf",
                "2188ac1deca4b77dffefd603c2776a9d76d9d74ec01841392982ebb840b09135", 309_855_456))
        ),
        ModelSpec(
            id = "stt-hi-stream", kind = ModelKind.STT, title = "Streaming Hindi (Zipformer, int8)", recommended = true, hindiTuned = true,
            summary = "For spoken requests in Hindi and Hinglish. Made for phones with few fast cores: about ten times faster than Whisper small. Writes Hindi script only. 28 MB.",
            license = "CC BY 4.0 (Henil1/indic-lekhan; trained on AI4Bharat IndicVoices, Kathbath and Shrutilipi)",
            files = listOf(
                ModelFile("lekhan-hi-encoder.int8.onnx", "$HF/Henil1/indic-lekhan/resolve/main/320ms/encoder.int8.onnx", "b164c1c0a413e48fa20caaefb723295f443e339f220174628765a931dacc89d9", 26_601_373),
                ModelFile("lekhan-hi-decoder.int8.onnx", "$HF/Henil1/indic-lekhan/resolve/main/320ms/decoder.int8.onnx", "ffd6830adb9da04c91dfea514a8a5b546ee55dd3b0d61e82cb61ed1966db4100", 1_052_689),
                ModelFile("lekhan-hi-joiner.int8.onnx", "$HF/Henil1/indic-lekhan/resolve/main/320ms/joiner-hi.int8.onnx", "c78586bd1b181b739c68dde3ce1b966176bd56044ab9401a6ebd70eee167d0ed", 781_479),
                ModelFile("lekhan-hi-tokens.txt", "$HF/Henil1/indic-lekhan/resolve/main/320ms/tokens.txt", "7b954984d94ed30f54a41e1f24e397f97c81d77bf0436f1102b05fe2d5605c67", 20_578))
        ),
        ModelSpec(
            id = "stt-hindi-small", kind = ModelKind.STT, title = "Whisper small, Hindi-tuned (Q5)", hindiTuned = true,
            summary = "For long meeting recordings in Hindi and Hinglish: 12.7% word error on real Hindi recordings. Several seconds for every spoken request on a phone, so requests use the streaming model when it is installed. 190 MB.",
            license = "Apache-2.0 (vasista22/whisper-hindi-small, IIT Madras Speech Lab)",
            files = listOf(ModelFile("ggml-hindi-small-q5_1.bin", "$HF/Manish881/voicyos-whisper-hindi-small-ggml/resolve/main/ggml-hindi-small-q5_1.bin",
                "6813fed7ffa6c3fa14490c1f1788d2d8b6e3b7badf59a2f75fb4c5c21cf00f3f", 190_085_487))
        ),
        ModelSpec(
            id = "stt-turbo", kind = ModelKind.STT, title = "Whisper large-v3-turbo (Q5)",
            summary = "For English speech and automatic Hindi/English detection. Accurate but several times slower on a phone. 574 MB.",
            license = "MIT (OpenAI)",
            files = listOf(ModelFile("ggml-large-v3-turbo-q5_0.bin", "$HF/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-turbo-q5_0.bin",
                "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2", 574_041_195))
        ),
        ModelSpec(
            id = "tts-hi-pratham", kind = ModelKind.TTS, title = "Hindi voice: Pratham (male)", recommended = true,
            summary = "Built-in Hindi voice used when the phone has no offline Hindi voice of its own. 67 MB.",
            license = "Piper voice; training data CC BY-NC-SA 4.0 (non-commercial use)",
            files = listOf(ModelFile("vits-piper-hi_IN-pratham-medium.tar.bz2", "$SHERPA/tts-models/vits-piper-hi_IN-pratham-medium.tar.bz2",
                "2084d321e1d2752f2b64ed3012ba27751df01a80da46f52920098cdcb7e35648", 67_238_438, archive = true))
        ),
        ModelSpec(
            id = "tts-hi-priyamvada", kind = ModelKind.TTS, title = "Hindi voice: Priyamvada (female)",
            summary = "Alternative built-in Hindi voice. 67 MB.",
            license = "Piper voice; training data CC BY-NC-SA 4.0 (non-commercial use)",
            files = listOf(ModelFile("vits-piper-hi_IN-priyamvada-medium.tar.bz2", "$SHERPA/tts-models/vits-piper-hi_IN-priyamvada-medium.tar.bz2",
                "399d91cc97eb288725633261f26b715f9a971e3bf7ec4fa1d7910cd0080d37eb", 67_240_610, archive = true))
        ),
        ModelSpec(
            id = "speaker-diar", kind = ModelKind.SPEAKER, title = "Speaker separation models",
            summary = "Optional. Adds \"Speaker 1 / Speaker 2\" labels to meeting transcripts. Labels can be wrong when voices are similar. 35 MB.",
            license = "MIT (pyannote segmentation 3.0) and Apache-2.0 (3D-Speaker)",
            files = listOf(
                ModelFile("sherpa-onnx-pyannote-segmentation-3-0.tar.bz2", "$SHERPA/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2",
                    "24615ee884c897d9d2ba09bb4d30da6bb1b15e685065962db5b02e76e4996488", 6_958_444, archive = true),
                ModelFile("3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
                    "$SHERPA/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx",
                    "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b", 28_281_165)
            )
        )
    )

    fun byId(id: String): ModelSpec? = all.firstOrNull { it.id == id }
    fun byFileName(name: String): Pair<ModelSpec, ModelFile>? {
        for (s in all) for (f in s.files) if (f.name == name) return s to f
        return null
    }
}
