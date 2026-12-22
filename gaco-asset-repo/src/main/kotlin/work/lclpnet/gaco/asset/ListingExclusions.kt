package work.lclpnet.gaco.asset

import work.lclpnet.gaco.asset.internal.normalizeAssetPath

/**
 * Glob patterns of asset paths that are hidden from merged listings.
 *
 * - `*` matches any characters within one path segment.
 * - `**` as a whole segment matches any number of segments.
 *   As the last segment, it matches at least one segment
 * - All other characters match literally.
 */
public class ListingExclusions(patterns: Collection<String>) {

    private val regexes: List<Regex> = patterns.map(::compile)

    public fun isExcluded(assetPath: String): Boolean {
        val path = normalizeAssetPath(assetPath)

        return regexes.any { it.matches(path) }
    }

    public fun isEmpty(): Boolean = regexes.isEmpty()

    override fun toString(): String = "ListingExclusions{${regexes.map { it.pattern }}}"

    public companion object {
        @JvmField
        public val NONE: ListingExclusions = ListingExclusions(listOf())

        /** @throws IllegalArgumentException If the pattern is empty. */
        internal fun compile(pattern: String): Regex {
            val segments = normalizeAssetPath(pattern).split('/')

            require(segments.any { it.isNotEmpty() }) { "Empty exclusion pattern" }

            val regex = StringBuilder()

            for ([i, segment] in segments.withIndex()) {
                val first = i == 0
                val last = i == segments.lastIndex

                if (segment == "**") {
                    regex.append(when {
                        first && last -> ".+"
                        first -> "(?:[^/]+/)*"   // zero or more leading segments, each followed by its slash
                        last -> "/.+"            // at least one segment
                        else -> "(?:/[^/]+)*"    // zero or more inner segments, each preceded by its slash
                    })
                    continue
                }

                // leading "**" already includes the separator in front of this segment
                val afterLeadingWildcard = i == 1 && segments[0] == "**"

                if (!first && !afterLeadingWildcard) {
                    regex.append('/')
                }

                regex.append(segment.split('*').joinToString("[^/]*") { if (it.isEmpty()) "" else Regex.escape(it) })
            }

            return Regex(regex.toString())
        }
    }
}
