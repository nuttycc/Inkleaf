package com.exio.inkleaf.data

import kotlinx.serialization.Serializable

enum class ImagePreset { ORIGINAL, AUTO, SHARP, SOFT, SMOOTH }

enum class Downsampling { SYSTEM, AUTO, AREA, LANCZOS_2, LANCZOS_3 }

enum class Descreen { OFF, ADAPTIVE, GUIDED }

enum class Sharpening { OFF, UNSHARP_MASK }

/** Radii are in input pixels for descreening and tenths of an output pixel for USM. */
@Serializable
data class PageProcessing(
    val downsampling: Downsampling = Downsampling.AUTO,
    val descreen: Descreen = Descreen.ADAPTIVE,
    val descreenStrength: Int = 40,
    val radius: Int = 2,
    val sharpening: Sharpening = Sharpening.OFF,
    val sharpenStrength: Int = 15,
    val sharpenTenths: Int = 6,
    val protection: Int = 90,
    val restoreTexture: Boolean = true,
) {
    init {
        require(descreenStrength in 0..100 && radius in 1..5)
        require(sharpenStrength in 0..100 && sharpenTenths in 3..20)
        require(protection in 0..100)
    }

    internal val filtersInput get() = descreen != Descreen.OFF && descreenStrength > 0
    internal val sharpens get() = sharpening != Sharpening.OFF && sharpenStrength > 0

    internal fun downsamplingAt(scale: Float): Downsampling =
        when {
            downsampling != Downsampling.AUTO -> downsampling
            scale < 0.5f -> Downsampling.AREA
            else -> Downsampling.LANCZOS_2
        }
}

/** Simple mode and advanced import always use the same mapping. */
internal fun ImagePreset.parameters(): PageProcessing =
    when (this) {
        ImagePreset.ORIGINAL -> PageProcessing(Downsampling.SYSTEM, Descreen.OFF)
        ImagePreset.AUTO -> PageProcessing()
        ImagePreset.SHARP -> PageProcessing(
            Downsampling.LANCZOS_3, Descreen.OFF, sharpening = Sharpening.UNSHARP_MASK,
        )
        ImagePreset.SOFT -> PageProcessing(Downsampling.LANCZOS_2, Descreen.GUIDED, 35)
        ImagePreset.SMOOTH -> PageProcessing(
            Downsampling.AREA, Descreen.GUIDED, 75, radius = 3, protection = 85,
        )
    }

@Serializable
data class ReaderImageSettings(
    val advanced: Boolean = false,
    val preset: ImagePreset = ImagePreset.AUTO,
    val custom: PageProcessing = PageProcessing(),
) {
    /** Null takes the unmodified reader path, including its existing cache keys. */
    internal val processing: PageProcessing?
        get() = (if (advanced) custom else preset.parameters()).takeUnless {
            it.downsampling == Downsampling.SYSTEM && !it.filtersInput && !it.sharpens
        }
}
