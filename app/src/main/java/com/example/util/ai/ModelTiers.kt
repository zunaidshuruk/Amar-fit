package com.example.util.ai

/**
 * The on-phone model choices (sprint AP-3). Pure Kotlin so the rules can be unit tested on a computer.
 *
 * Standard = Gemma 4 E2B: best answers, big file. Lite = Gemma 3 1B (int4): about a quarter of the size, faster on small phones,
 * weaker on Bangla and longer reasoning. The Lite file is hosted as an asset of a GitHub release (public repo, no login needed).
 */
enum class ModelTier { STANDARD, LITE }

data class ModelTierInfo(
    val tier: ModelTier,
    val title: String,
    val modelName: String,
    val fileName: String,
    val url: String,
    val approxBytes: Long,
    val summary: String,
    /** The Gemma Terms of Use must be shown and accepted before the file is downloaded. */
    val needsLicenseNotice: Boolean,
    /** False until the file is hosted AND the 10-prompt quality test on a real phone has passed. */
    val available: Boolean
)

object ModelTiers {

    const val STANDARD_URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"

    /** Release asset of tag `models-gemma3-1b` (not a version tag, so it never starts an app build). */
    const val LITE_URL = "https://github.com/zunaidshuruk/Amar-fit/releases/download/models-gemma3-1b/gemma3-1b-it-int4.litertlm"

    /** Flip to true only after the file is uploaded to that release and the quality test passed on a real phone. */
    const val LITE_AVAILABLE = false

    private const val GIB = 1024L * 1024L * 1024L
    private const val MIB = 1024L * 1024L

    /** An "8 GB" phone reports about 7.3 to 7.6 GiB of usable memory, so the line sits at 7 GiB. */
    const val STANDARD_MIN_RAM_BYTES = 7L * GIB

    val STANDARD = ModelTierInfo(
        tier = ModelTier.STANDARD,
        title = "Standard",
        modelName = "Gemma 4 E2B",
        fileName = "gemma-4-E2B-it.litertlm",
        url = STANDARD_URL,
        approxBytes = 2_770_000_000L,
        summary = "Best answers, including Bangla. About 2.6 GB. Suggested for phones with 8 GB of memory or more.",
        needsLicenseNotice = false,
        available = true
    )

    val LITE = ModelTierInfo(
        tier = ModelTier.LITE,
        title = "Lite",
        modelName = "Gemma 3 1B",
        fileName = "gemma3-1b-it-int4.litertlm",
        url = LITE_URL,
        approxBytes = 584L * MIB,
        summary = "Much smaller (about 0.6 GB) and quicker on simpler phones, but shorter answers and weaker Bangla.",
        needsLicenseNotice = true,
        available = LITE_AVAILABLE
    )

    val ALL: List<ModelTierInfo> = listOf(STANDARD, LITE)

    fun info(tier: ModelTier): ModelTierInfo = if (tier == ModelTier.LITE) LITE else STANDARD

    /** Which tier to suggest for a phone with [totalRamBytes] of memory; Lite only when it is actually available. */
    fun suggest(totalRamBytes: Long): ModelTier =
        if (totalRamBytes <= 0L || totalRamBytes >= STANDARD_MIN_RAM_BYTES || !LITE.available) ModelTier.STANDARD else ModelTier.LITE

    /** The tier a link belongs to, or null for a custom link. */
    fun tierForUrl(url: String): ModelTier? = ALL.firstOrNull { it.url == url.trim() }?.tier

    /** Speculative decoding (MTP) needs the Gemma 4 drafter inside the file; Gemma 3 has none, so it must stay off. */
    fun supportsMtp(modelFileName: String): Boolean = modelFileName.lowercase().contains("gemma-4")

    /** Phrase for the screen, e.g. "7.4 GB". One decimal, never rounded to a misleading whole number. */
    fun ramLabel(totalRamBytes: Long): String =
        if (totalRamBytes <= 0L) "unknown" else String.format(java.util.Locale.US, "%.1f GB", totalRamBytes / GIB.toDouble())

    const val LICENSE_TITLE = "Gemma Terms of Use"

    const val LICENSE_NOTICE =
        "The Lite model is Gemma, made by Google and provided under the Gemma Terms of Use (ai.google.dev/gemma/terms). " +
            "By downloading it you agree to those terms and to the Gemma Prohibited Use Policy (ai.google.dev/gemma/prohibited_use_policy). " +
            "Do not use it for anything those terms forbid. Its answers can be wrong; they are not medical advice."
}
