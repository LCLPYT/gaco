package work.lclpnet.gaco.asset.internal

/** Removes leading and trailing slashes from an asset path. */
internal fun normalizeAssetPath(path: String): String = path.trim('/')

/** File names that are reserved by the asset repository format and may not be used as asset path segments. */
internal val RESERVED_ASSET_NAMES = setOf("asset.yml", "index.yml")

/**
 * Validates a path relative to the repository root, e.g. `maps/spleef/arena/@1/map.json`.
 * Segments must be non-empty, must not be `.` or `..` and must not contain `\`, `:` or control characters.
 * This ensures that the path can never escape the repository root.
 *
 * @return A human-readable reason why the path is invalid, or `null` if it is valid.
 */
internal fun repoPathError(path: String): String? {
    if (path.isEmpty()) return "Path is empty"

    for (segment in path.split('/')) {
        when {
            segment.isEmpty() -> return "Path '$path' contains an empty segment"
            segment == "." || segment == ".." -> return "Path '$path' contains a relative segment '$segment'"
            segment.any { it == '\\' || it == ':' || it.isISOControl() } ->
                return "Path '$path' contains an illegal character in segment '$segment'"
        }
    }

    return null
}

/**
 * Validates a normalized asset path, e.g. `maps/spleef/arena`.
 *
 * @return A human-readable reason why the asset path is invalid, or `null` if it is valid.
 */
internal fun assetPathError(path: String): String? {
    repoPathError(path)?.let { return it }

    for (segment in path.split('/')) {
        when {
            segment.startsWith('@') ->
                return "Asset path '$path' contains segment '$segment', but '@' is reserved for asset versions"
            RESERVED_ASSET_NAMES.any { it.equals(segment, ignoreCase = true) } ->
                return "Asset path '$path' contains the reserved name '$segment'"
        }
    }

    return null
}

/**
 * Validates an asset version id, e.g. `2` or `1.0.0`.
 * The version must be usable as a single path segment.
 *
 * @return A human-readable reason why the version is invalid, or `null` if it is valid.
 */
internal fun versionError(version: String): String? {
    if ('/' in version) return "Version '$version' contains '/'"

    return repoPathError(version)?.let { "Invalid version '$version': $it" }
}

private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~@"

/**
 * Percent-encodes every segment of a repository path, so that it can be safely resolved against a URI.
 * Slashes are kept as segment separators.
 */
internal fun encodeRepoPath(path: String): String = path.split('/').joinToString("/") { segment ->
    buildString {
        for (byte in segment.toByteArray(Charsets.UTF_8)) {
            val char = (byte.toInt() and 0xff).toChar()

            if (char in UNRESERVED) {
                append(char)
            } else {
                append('%')
                append("%02X".format(byte.toInt() and 0xff))
            }
        }
    }
}
