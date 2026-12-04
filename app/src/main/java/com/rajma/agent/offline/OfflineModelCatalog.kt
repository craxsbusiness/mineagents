package com.rajma.agent.offline

/**
 * On-device model catalog.
 *
 * Qwen2.5-Coder-1.5B-Instruct is the recommended offline coder: Apache-2.0, 4096-token budget,
 * community-converted to LiteRT-LM's single-file `.litertlm` format (compiled graph + tokenizer +
 * config). 4-bit blockwise-32 + OCTAV quantization keeps weights at 1.12 GB, which runs
 * comfortably in the RAM of contemporary devices — and, critically, still leaves room for the app
 * itself. The weights are *externalised* inside the file, so LiteRT-LM maps them lazily
 * (the runtime equivalent of mmap) instead of copying them into RAM.
 *
 * Gemma 3 1B and SmolLM 2 are listed as alternates for users who prefer a general-purpose chat
 * model over a code specialist; the catalog layer is what makes them a one-line addition.
 */
data class OfflineModelEntry(
    val id: String,
    val displayName: String,
    val url: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val contextTokens: Int = 4_096,
    val license: String = "Apache-2.0",
    val notes: String = "",
)

object OfflineModelCatalog {

    const val HF_REPO = "litert-community/Qwen2.5-Coder-1.5B-Instruct"

    val DEFAULT: OfflineModelEntry = OfflineModelEntry(
        id = "qwen2.5-coder-1.5b-instruct-int4",
        displayName = "Qwen2.5 Coder 1.5B (int4)",
        url = "https://huggingface.co/$HF_REPO/resolve/main/Qwen2.5-Coder-1.5B-Instruct_int4.litertlm",
        fileName = "Qwen2.5-Coder-1.5B-Instruct_int4.litertlm",
        sizeBytes = 1_118_076_928L,
        sha256 = "289e5071b2b92218f97d2503cd35160c30e06693c39c7afb7447711c42dd0e30",
        contextTokens = 4_096,
        license = "Apache-2.0",
        notes = "Code-specialized, ChatML markers, 44 tok/s GPU decode on a 2026 flagship, " +
            "23-25 tok/s CPU. Requires LiteRT-LM 0.19+ (bundled: 0.20.0).",
    )

    /** Alternate: small general-purpose chat model, text-only, GGUF-style engines. */
    val ALTERNATES: List<OfflineModelEntry> = listOf(
        OfflineModelEntry(
            id = "gemma-3-1b-it",
            displayName = "Gemma 3 1B (GGUF)",
            url = "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/Gemma3-1B-IT_q4_ekv.litertlm",
            fileName = "Gemma3-1B-IT_q4_ekv.litertlm",
            sizeBytes = 720_000_000L,
            sha256 = "",
            contextTokens = 32_768,
            license = "Gemma license",
            notes = "Small and fast; text-only. Works with MLC/llama.cpp builds too.",
        ),
    )

    fun byId(id: String): OfflineModelEntry? =
        (listOf(DEFAULT) + ALTERNATES).firstOrNull { it.id == id }
}