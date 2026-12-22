package work.lclpnet.gaco.asset.internal

import net.fabricmc.loader.api.SemanticVersion
import net.fabricmc.loader.api.Version
import net.fabricmc.loader.api.VersionParsingException
import org.slf4j.Logger
import work.lclpnet.gaco.asset.internal.format.AssetVersion

internal sealed interface VersioningScheme<T : Any> {

    fun convertValue(v: Any): T

    fun compareRaw(x: Any, y: Any): Int {
        val vx = convertValue(x)
        val vy = convertValue(y)

        return compare(vx, vy)
    }

    fun compare(x: T, y: T): Int

    object IntScheme : VersioningScheme<Int> {
        override fun convertValue(v: Any): Int = when(v) {
            is Number -> v.toInt()
            is String -> v.toInt()
            else -> throw IllegalArgumentException("Value not convertible to int: $v")
        }

        override fun compare(x: Int, y: Int): Int = x.compareTo(y)
    }

    object SemverScheme : VersioningScheme<String> {

        override fun convertValue(v: Any): String = when (v) {
            is String -> v
            else -> throw IllegalArgumentException("Value is not a string: $v")
        }

        override fun compare(x: String, y: String): Int {
            val sx = SemanticVersion.parse(x)
            val sy = SemanticVersion.parse(y)

            return sx.compareTo(sy as Version)
        }
    }

    companion object {
        @JvmStatic
        fun detect(x: Any): VersioningScheme<out Any>? = when (x) {
            is Int -> IntScheme
            is String if x.toIntOrNull() != null -> IntScheme
            is String if try {
                SemanticVersion.parse(x) != null
            } catch (_: VersionParsingException) {
                false
            } -> SemverScheme
            else -> null
        }
    }
}

/**
 * Returns a comparator that orders asset versions in ascending order.
 * This supports different versioning schemes; the correct versioning scheme is computed beforehand.
 */
internal fun versionComparator(versions: List<AssetVersion>, logger: Logger): Comparator<AssetVersion>? {
    if (versions.isEmpty()) {
        logger.debug("AssetService::pickAssetVersion no versions given")
        return null
    }

    val versioningScheme = detectVersioningScheme(versions)
        ?: throw IllegalStateException("Impossible state: Expected a versioning scheme for non empty version list")

    logger.debug("AssetService::pickAssetVersion detected versioning scheme {}", versioningScheme)

    return { x, y ->
        versioningScheme.compareRaw(x.id, y.id)
    }
}

internal fun detectVersioningScheme(versions: Iterable<AssetVersion>): VersioningScheme<out Any>? {
    // ensure consistent versioning scheme
    return versions.fold(null) { prev, version ->
        val scheme = VersioningScheme.detect(version.id)
            ?: throw IllegalStateException("Unsupported version format: ${version.id}")

        if (prev == null || prev == scheme) {
            scheme
        } else {
            throw IllegalStateException("Inconsistent version format: version ${version.id} implies format $scheme, but previous entries implied $prev")
        }
    }
}
