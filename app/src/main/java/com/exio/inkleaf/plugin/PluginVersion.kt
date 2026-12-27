package com.exio.inkleaf.plugin

import com.exio.inkleaf.BuildConfig
import java.math.BigInteger
import java.time.DateTimeException
import java.time.LocalDate

/**
 * Versions used by plugin packages.
 *
 * New releases use the calendar form YYYY.MM.DD.N. Legacy SemVer remains readable so an
 * already-installed plugin can be upgraded without first being removed.
 */
sealed interface PluginVersion : Comparable<PluginVersion> {
    /** An ADB build sorts immediately before the final package with the same date and sequence. */
    data class Calendar(
        val date: LocalDate,
        val release: BigInteger,
        val isFinal: Boolean = true,
    ) : PluginVersion {
        override fun compareTo(other: PluginVersion): Int =
            when (other) {
                is Calendar ->
                    compareValuesBy(this, other, Calendar::date, Calendar::release, Calendar::isFinal)
                is LegacySemVer -> 1
            }

        val baseVersion: String get() = "${date.toString().replace('-', '.')}.$release"

        override fun toString(): String = if (isFinal) baseVersion else baseVersion + DEBUG_SUFFIX
    }

    data class LegacySemVer(
        val major: BigInteger,
        val minor: BigInteger,
        val patch: BigInteger,
        val prerelease: List<Identifier> = emptyList(),
        val build: List<String> = emptyList(),
    ) : PluginVersion {
        override fun compareTo(other: PluginVersion): Int =
            when (other) {
                is Calendar -> -1
                is LegacySemVer -> compareLegacy(this, other)
            }

        override fun toString(): String {
            val core = "$major.$minor.$patch"
            val pre = prerelease.takeIf { it.isNotEmpty() }?.joinToString(".") { it.asText() }
            val metadata = build.takeIf { it.isNotEmpty() }?.joinToString(".")
            return buildString {
                append(core)
                if (pre != null) append('-').append(pre)
                if (metadata != null) append('+').append(metadata)
            }
        }
    }

    sealed interface Identifier {
        data class Numeric(val value: BigInteger) : Identifier

        data class Text(val value: String) : Identifier
    }

    companion object {
        private const val DEBUG_SUFFIX = "-debug"
        private val calendarPattern =
            Regex("""([0-9]{4})\.([0-9]{2})\.([0-9]{2})\.([1-9][0-9]*)""")
        private val semVerPattern =
            Regex(
                "^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)" +
                    "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?" +
                    "(?:\\+([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?$"
            )

        fun parse(value: String): PluginVersion? {
            val base = if (BuildConfig.DEBUG) value.removeSuffix(DEBUG_SUFFIX) else value
            calendarPattern.matchEntire(base)?.let { match ->
                val (year, month, day, release) = match.destructured
                if (year == "0000") return null
                val date =
                    try {
                        LocalDate.of(year.toInt(), month.toInt(), day.toInt())
                    } catch (_: DateTimeException) {
                        return null
                    }
                return Calendar(
                    date,
                    release.toBigIntegerOrNull() ?: return null,
                    isFinal = base == value,
                )
            }

            val match = semVerPattern.matchEntire(value) ?: return null
            val major = match.groupValues[1].toBigIntegerOrNull() ?: return null
            val minor = match.groupValues[2].toBigIntegerOrNull() ?: return null
            val patch = match.groupValues[3].toBigIntegerOrNull() ?: return null
            val prerelease = parseIdentifiers(match.groupValues[4]) ?: return null
            val build = match.groupValues[5].takeIf { it.isNotEmpty() }?.split('.') ?: emptyList()
            return LegacySemVer(major, minor, patch, prerelease, build)
        }

        private fun parseIdentifiers(value: String): List<Identifier>? {
            if (value.isEmpty()) return emptyList()
            return value.split('.').map { token ->
                if (token.all(Char::isDigit)) {
                    if (token.length > 1 && token.startsWith('0')) return null
                    Identifier.Numeric(token.toBigIntegerOrNull() ?: return null)
                } else {
                    Identifier.Text(token)
                }
            }
        }

        private fun compareLegacy(left: LegacySemVer, right: LegacySemVer): Int {
            val core =
                compareValuesBy(
                    left,
                    right,
                    LegacySemVer::major,
                    LegacySemVer::minor,
                    LegacySemVer::patch,
                )
            if (core != 0) return core

            if (left.prerelease.isEmpty() && right.prerelease.isEmpty()) return 0
            if (left.prerelease.isEmpty()) return 1
            if (right.prerelease.isEmpty()) return -1

            val count = minOf(left.prerelease.size, right.prerelease.size)
            for (index in 0 until count) {
                val result =
                    comparePrereleaseIdentifier(left.prerelease[index], right.prerelease[index])
                if (result != 0) return result
            }
            return left.prerelease.size.compareTo(right.prerelease.size)
        }

        private fun comparePrereleaseIdentifier(left: Identifier, right: Identifier): Int =
            when {
                left is Identifier.Numeric && right is Identifier.Numeric ->
                    left.value.compareTo(right.value)
                left is Identifier.Numeric && right is Identifier.Text -> -1
                left is Identifier.Text && right is Identifier.Numeric -> 1
                left is Identifier.Text && right is Identifier.Text ->
                    left.value.compareTo(right.value)
                else -> 0
            }

        private fun Identifier.asText(): String =
            when (this) {
                is Identifier.Numeric -> value.toString()
                is Identifier.Text -> value
            }
    }
}

data class ApiVersion(val major: Int, val minor: Int) {
    override fun toString(): String = "$major.$minor"

    companion object {
        private val pattern = Regex("^(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)$")

        fun parse(value: String): ApiVersion? {
            val match = pattern.matchEntire(value) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            return ApiVersion(major, minor)
        }
    }
}

enum class PluginCompatibility {
    COMPATIBLE,
    API_MAJOR_MISMATCH,
    API_MINOR_TOO_NEW,
}

fun ApiVersion.compatibilityWith(host: ApiVersion): PluginCompatibility =
    when {
        major != host.major -> PluginCompatibility.API_MAJOR_MISMATCH
        minor > host.minor -> PluginCompatibility.API_MINOR_TOO_NEW
        else -> PluginCompatibility.COMPATIBLE
    }
