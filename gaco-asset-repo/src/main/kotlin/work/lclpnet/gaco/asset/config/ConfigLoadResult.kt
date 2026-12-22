package work.lclpnet.gaco.asset.config

public sealed interface ConfigLoadResult {

    public data class Success(
        val config: AssetRepoConfig,
        val skipped: List<SkippedRepo> = listOf(),
    ) : ConfigLoadResult

    public data class Failure(val error: ConfigError) : ConfigLoadResult
}

public data class SkippedRepo(
    val index: Int,
    val id: String?,
    val reason: String,
)

public sealed interface ConfigError {

    public val message: String

    public data class Syntax(override val message: String, val line: Int, val column: Int) : ConfigError

    public data class Placeholder(override val message: String, val line: Int, val column: Int) : ConfigError

    /**
     * The document does not match the config schema.
     * If the offending value contained a placeholder, [message] does not include kaml's original message,
     * as it could contain the resolved (possibly secret) value.
     */
    public data class Invalid(override val message: String, val line: Int, val column: Int) : ConfigError

    public data class UnsupportedVersion(val version: Int) : ConfigError {
        override val message: String get() = "Unsupported config version $version"
    }
}
