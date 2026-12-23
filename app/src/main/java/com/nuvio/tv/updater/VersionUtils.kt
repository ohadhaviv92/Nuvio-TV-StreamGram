package com.nuvio.tv.updater

internal data class SemanticVersion(
    val major: Long,
    val minor: Long,
    val patch: Long,
    val prerelease: List<String>
) : Comparable<SemanticVersion> {
    override fun compareTo(other: SemanticVersion): Int {
        compareValues(major, other.major).takeIf { it != 0 }?.let { return it }
        compareValues(minor, other.minor).takeIf { it != 0 }?.let { return it }
        compareValues(patch, other.patch).takeIf { it != 0 }?.let { return it }

        if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
        if (prerelease.isEmpty()) return 1
        if (other.prerelease.isEmpty()) return -1

        val sharedSize = minOf(prerelease.size, other.prerelease.size)
        for (index in 0 until sharedSize) {
            comparePrereleaseIdentifier(
                prerelease[index],
                other.prerelease[index]
            ).takeIf { it != 0 }?.let { return it }
        }
        return compareValues(prerelease.size, other.prerelease.size)
    }

    private fun comparePrereleaseIdentifier(left: String, right: String): Int {
        val leftNumeric = left.all(Char::isDigit)
        val rightNumeric = right.all(Char::isDigit)

        if (leftNumeric && rightNumeric) {
            val normalizedLeft = left.trimStart('0').ifEmpty { "0" }
            val normalizedRight = right.trimStart('0').ifEmpty { "0" }
            compareValues(normalizedLeft.length, normalizedRight.length)
                .takeIf { it != 0 }
                ?.let { return it }
            return normalizedLeft.compareTo(normalizedRight)
        }
        if (leftNumeric) return -1
        if (rightNumeric) return 1
        return left.compareTo(right)
    }
}

internal object VersionUtils {
    private val versionPattern = Regex(
        "^(\\d+)\\.(\\d+)\\.(\\d+)" +
            "(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?" +
            "(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$"
    )

    fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().removePrefix("streamgram-tv-v").removePrefix("v").removePrefix("V")
    }

    // New tags use SemVer build metadata so older TV clients can parse stable releases.
    // Keep accepting the earlier .sg. suffix for already distributed versions.
    private val bundlePattern = Regex(
        """(.+?)(?:\+|\.)sg\.([0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+?)?)(?:\.build\.([0-9]+))?"""
    )

    private fun bundle(name: String) = bundlePattern.matchEntire(name)

    fun buildCode(raw: String?): Long? =
        bundle(normalize(raw))?.groupValues?.get(3)?.toLongOrNull()

    fun parse(raw: String?): SemanticVersion? {
        val name = normalize(raw)
        val parts = bundle(name)
        if (parts == null && (".sg." in name || "+sg." in name)) return null
        if (parts != null && !versionPattern.matches(parts.groupValues[2])) return null
        val match = versionPattern.matchEntire(parts?.groupValues?.get(1) ?: name) ?: return null
        return SemanticVersion(
            major = match.groupValues[1].toLongOrNull() ?: return null,
            minor = match.groupValues[2].toLongOrNull() ?: return null,
            patch = match.groupValues[3].toLongOrNull() ?: return null,
            prerelease = match.groupValues[4].takeIf(String::isNotEmpty)?.split('.').orEmpty()
        )
    }

    fun isPrerelease(raw: String?): Boolean =
        parse(raw)?.prerelease?.isNotEmpty() == true ||
            bundle(normalize(raw))?.groupValues?.get(2)?.contains('-') == true

    fun isRemoteNewer(remote: String?, local: String?): Boolean {
        val remoteVersion = parse(remote) ?: return false
        val localVersion = parse(local) ?: return false
        val localCode = buildCode(local)
        val remoteCode = buildCode(remote)
        if (localCode != null && remoteCode != null) return remoteCode > localCode
        return remoteVersion > localVersion
    }
}
