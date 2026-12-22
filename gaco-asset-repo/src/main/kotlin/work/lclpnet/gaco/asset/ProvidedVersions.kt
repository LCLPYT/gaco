package work.lclpnet.gaco.asset

import net.fabricmc.loader.api.Version
import net.fabricmc.loader.api.VersionParsingException
import net.fabricmc.loader.api.metadata.version.VersionPredicate

/**
 * Key -> version registry.
 * e.g. `minecraft: "26.3"` or `map_format: 4`.
 */
public class ProvidedVersions private constructor(
    private val versions: Map<String, Version>,
) {

    /**
     * Checks whether all constraints are satisfied by the provided versions.
     * @param depends Constraints as key -> version predicate, e.g. `minecraft: ">=26.1 <26.3"`.
     * @param reporter Receives a human-readable reason if a constraint is not satisfied.
     * @return Whether every constraint is satisfied.
     */
    public fun satisfies(depends: Map<String, String>, reporter: (String) -> Unit = {}): Boolean {
        for ([key, constraint] in depends) {
            val predicate = try {
                VersionPredicate.parse(constraint)
            } catch (e: VersionParsingException) {
                reporter("Invalid version constraint for $key: '$constraint' (${e.message})")
                return false
            }

            val version = versions[key] ?: run {
                reporter("$key is required ($constraint), but not provided")
                return false
            }

            if (!predicate.test(version)) {
                reporter("$key needs to match '$constraint', but is ${version.friendlyString}")
                return false
            }
        }

        return true
    }

    override fun toString(): String = versions.mapValues { it.value.friendlyString }.toString()

    override fun equals(other: Any?): Boolean = other is ProvidedVersions && versions == other.versions

    override fun hashCode(): Int = versions.hashCode()

    public companion object {
        @JvmField
        public val EMPTY: ProvidedVersions = ProvidedVersions(mapOf())

        /**
         * Creates provided versions from plain values.
         * @param versions Values are either [String] (semver) or integral numbers ([Int], [Long], ...).
         * @throws IllegalArgumentException If a value has an unsupported type or is no valid version.
         */
        @JvmStatic
        public fun of(versions: Map<String, Any>): ProvidedVersions {
            return ProvidedVersions(versions.mapValues { (key, value) -> parseVersion(key, value) })
        }

        private fun parseVersion(key: String, value: Any): Version {
            val str = when (value) {
                is String -> value
                is Int, is Long, is Short, is Byte -> value.toString()
                is Float, is Double -> throw IllegalArgumentException(
                    "Provided version for $key is a decimal number ($value). Use a string instead, e.g. \"26.10\""
                )
                else -> throw IllegalArgumentException(
                    "Provided version for $key must be a String or an integer, got ${value::class.qualifiedName}"
                )
            }

            return try {
                Version.parse(str)
            } catch (e: VersionParsingException) {
                throw IllegalArgumentException("Provided version for $key is invalid: '$str'", e)
            }
        }
    }
}
