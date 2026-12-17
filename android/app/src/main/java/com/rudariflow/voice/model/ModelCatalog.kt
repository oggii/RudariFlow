package com.rudariflow.voice.model

/** One file of a model: where it comes from and what it must be. */
data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String)

/** The files one engine needs; all of them or it cannot load. */
data class ModelSet(val id: String, val files: List<ModelFile>) {
    val bytes: Long get() = files.sumOf { it.bytes }
}

object ModelCatalog {
    private const val PARAKEET =
        "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/" +
            "47ae16ffe8296c615b38407145d645adf5f9e8c0"

    /** Parakeet TDT 0.6b v3, int8, for sherpa-onnx (671 MB). */
    val SPEECH = ModelSet(
        "speech",
        listOf(
            // The small files first: a broken connection shows before the long download.
            ModelFile(
                "sherpa-parakeet-tokens.txt", "$PARAKEET/tokens.txt", 93_939,
                "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
            ),
            ModelFile(
                "sherpa-parakeet-joiner.int8.onnx", "$PARAKEET/joiner.int8.onnx", 6_355_277,
                "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
            ),
            ModelFile(
                "sherpa-parakeet-decoder.int8.onnx", "$PARAKEET/decoder.int8.onnx", 11_845_274,
                "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
            ),
            ModelFile(
                "sherpa-parakeet-encoder.int8.onnx", "$PARAKEET/encoder.int8.onnx", 653_312_901,
                "269c3819b33395c9a85b68afa6378d76cb52ccb2f38cb9e657285c23e0a1ebe8",
            ),
        ),
    )

    /** Gemma 4 E2B for LiteRT-LM (2.5 GB). */
    val CLEANUP = ModelSet(
        "cleanup",
        listOf(
            ModelFile(
                "gemma-4-E2B-it.litertlm",
                "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/" +
                    "ee5aff3ceb300961612fa38b314dd4ff8dfabea0/gemma-4-E2B-it.litertlm",
                2_481_831_936,
                "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
            ),
        ),
    )
}
