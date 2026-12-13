package work.lclpnet.gaco.assetv2.config

import java.io.IOException

sealed interface ConfigLoadResult {

    data class Success(
        val config: AssetRepoConfig,
        val skipped: List<SkippedRepo> = listOf(),
    ) : ConfigLoadResult

    data class Failure(val error: ConfigError) : ConfigLoadResult
}

data class SkippedRepo(
    val index: Int,
    val id: String?,
    val reason: String,
)

sealed interface ConfigError {

    val message: String

    data class Syntax(override val message: String, val line: Int, val column: Int) : ConfigError

    data class Placeholder(override val message: String, val line: Int, val column: Int) : ConfigError

    /**
     * The document does not match the config schema.
     * If the offending value contained a placeholder, [message] does not include kaml's original message,
     * as it could contain the resolved (possibly secret) value.
     */
    data class Invalid(override val message: String, val line: Int, val column: Int) : ConfigError

    data class UnsupportedVersion(val version: Int) : ConfigError {
        override val message: String get() = "Unsupported config version $version"
    }
}
