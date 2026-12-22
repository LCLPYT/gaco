package work.lclpnet.gaco.asset.config

import com.charleskorn.kaml.*
import kotlinx.serialization.SerializationException
import org.apache.commons.text.StringSubstitutor
import org.apache.commons.text.lookup.StringLookup
import org.apache.commons.text.lookup.StringLookupFactory
import org.slf4j.Logger
import work.lclpnet.gaco.asset.ListingExclusions
import work.lclpnet.gaco.asset.ProvidedVersions
import work.lclpnet.gaco.asset.internal.normalizeAssetPath
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Parses the asset repository client config.
 *
 * The document is parsed into a plain YAML tree first.
 * Afterward, placeholders are substituted in all scalar values.
 * Finally, the tree is decoded into [AssetRepoConfig].
 *
 * @param env Environment variable lookup for `${env:NAME}` placeholders.
 * @param workingDir Directory that relative paths of `${file:path}` placeholders are resolved against.
 */
public class AssetRepoConfigParser @JvmOverloads constructor(
    private val logger: Logger,
    private val env: (String) -> String? = System::getenv,
    private val workingDir: Path = Path.of(""),
) {
    private val yaml = Yaml(configuration = YamlConfiguration(polymorphismStyle = PolymorphismStyle.Property))

    private val substitutor: StringSubstitutor = run {
        val envLookup = StringLookup { name -> env(name) }
        val fileLookup = StringLookup(::readFile)

        // only allow the env and file lookups, see CVE-2022-42889
        val lookup = StringLookupFactory.INSTANCE.interpolatorStringLookup(
            mapOf("env" to envLookup, "file" to fileLookup), null, false
        )

        StringSubstitutor(lookup)
            .setEnableUndefinedVariableException(true)
            .setEnableSubstitutionInVariables(false)
            .setDisableSubstitutionInValues(true)
    }

    public fun load(yamlText: String): ConfigLoadResult {
        val root = try {
            yaml.parseToYamlNode(yamlText)
        } catch (e: YamlException) {
            return ConfigLoadResult.Failure(ConfigError.Syntax(e.message, e.line, e.column))
        }

        val substitution = Substitution()
        val skipped = mutableListOf<SkippedRepo>()

        val substituted = try {
            substituteRoot(root, substitution, skipped)
        } catch (e: PlaceholderException) {
            return ConfigLoadResult.Failure(ConfigError.Placeholder(e.message, e.location.line, e.location.column))
        }

        val config = try {
            yaml.decodeFromYamlNode(AssetRepoConfig.serializer(), substituted)
        } catch (e: YamlException) {
            val message = if (e.location in substitution.locations) {
                "Invalid value at ${e.path.toHumanReadableString()} (message hidden, value contains a placeholder)"
            } else {
                e.message
            }

            return ConfigLoadResult.Failure(ConfigError.Invalid(message, e.line, e.column))
        } catch (e: SerializationException) {
            return ConfigLoadResult.Failure(ConfigError.Invalid(e.message ?: e.javaClass.simpleName, 1, 1))
        }

        if (config.version != SUPPORTED_VERSION) {
            return ConfigLoadResult.Failure(ConfigError.UnsupportedVersion(config.version))
        }

        validate(config, substituted, substitution)?.let {
            return ConfigLoadResult.Failure(it)
        }

        for (repo in skipped) {
            logger.error("Skipping asset repository #{} (id={}): {}", repo.index, repo.id ?: "<unknown>", repo.reason)
        }

        return ConfigLoadResult.Success(config, skipped)
    }

    private fun validate(config: AssetRepoConfig, root: YamlNode, substitution: Substitution): ConfigError? {
        val rootMap = root as? YamlMap

        fun invalid(message: String, node: YamlNode?): ConfigError.Invalid {
            val location = (node ?: root).location

            val safeMessage = if (location in substitution.locations) {
                "Invalid value at ${node?.path?.toHumanReadableString() ?: "<root>"} (message hidden, value contains a placeholder)"
            } else {
                message
            }

            return ConfigError.Invalid(safeMessage, location.line, location.column)
        }

        val providesNode = rootMap?.get<YamlMap>("provides")

        for ((key, value) in config.provides) {
            try {
                ProvidedVersions.of(mapOf(key to value))
            } catch (e: IllegalArgumentException) {
                return invalid(e.message ?: "Invalid provided version for $key", providesNode?.get<YamlNode>(key))
            }
        }

        val lockNodes = rootMap?.get<YamlList>("locks")?.items
        val seenLocks = mutableSetOf<Pair<String, String?>>()

        for ([i, lock] in config.locks.withIndex()) {
            if (!seenLocks.add(normalizeAssetPath(lock.asset) to lock.repo)) {
                val repo = lock.repo?.let { " in repo $it" } ?: ""
                return invalid("Duplicate version lock for asset ${lock.asset}$repo", lockNodes?.getOrNull(i))
            }
        }

        val excludeNodes = rootMap?.get<YamlList>("exclude")?.items

        for ([i, pattern] in config.exclude.withIndex()) {
            try {
                ListingExclusions.compile(pattern)
            } catch (e: IllegalArgumentException) {
                return invalid("Invalid exclusion pattern '$pattern': ${e.message}", excludeNodes?.getOrNull(i))
            }
        }

        return null
    }

    private fun substituteRoot(root: YamlNode, substitution: Substitution, skipped: MutableList<SkippedRepo>): YamlNode {
        if (root !is YamlMap) {
            return substitute(root, substitution)
        }

        val entries = root.entries.mapValues { (key, value) ->
            // each repository is substituted individually, in order to skip invalid configured repos
            if (key.content == "repositories" && value is YamlList) {
                substituteRepositories(value, substitution, skipped)
            } else {
                substitute(value, substitution)
            }
        }

        return root.copy(entries = entries)
    }

    private fun substituteRepositories(
        list: YamlList,
        substitution: Substitution,
        skipped: MutableList<SkippedRepo>,
    ): YamlList {
        val items = list.items.mapIndexedNotNull { index, item ->
            try {
                substitute(item, substitution)
            } catch (e: PlaceholderException) {
                val id = ((item as? YamlMap)?.get<YamlNode>("id") as? YamlScalar)?.content

                skipped += SkippedRepo(index, id, e.message)

                null
            }
        }

        return list.copy(items = items)
    }

    private fun substitute(node: YamlNode, substitution: Substitution): YamlNode = when (node) {
        is YamlScalar -> substituteScalar(node, substitution)
        is YamlList -> node.copy(items = node.items.map { substitute(it, substitution) })
        is YamlMap -> node.copy(entries = node.entries.mapValues { (_, value) -> substitute(value, substitution) })
        is YamlTaggedNode -> node.copy(innerNode = substitute(node.innerNode, substitution))
        is YamlNull -> node
    }

    private fun substituteScalar(node: YamlScalar, substitution: Substitution): YamlScalar {
        if ('$' !in node.content) return node

        val replaced = try {
            substitutor.replace(node.content)
        } catch (e: IllegalArgumentException) {
            throw PlaceholderException(e.message ?: "Unresolvable placeholder", node.path.endLocation)
        }

        if (replaced == node.content) return node

        substitution.locations += node.path.endLocation

        return node.copy(content = replaced)
    }

    private fun readFile(name: String): String? {
        val content = try {
            workingDir.resolve(name).readText(Charsets.UTF_8)
        } catch (_: IOException) {
            return null  // lets a default value apply, otherwise results in an undefined variable error
        } catch (_: java.nio.file.InvalidPathException) {
            return null
        }

        return content.removeSuffix("\n").let {
            if (it.length < content.length) it.removeSuffix("\r") else it
        }
    }

    private class Substitution {
        val locations = mutableSetOf<Location>()
    }

    private class PlaceholderException(override val message: String, val location: Location) : Exception(message)

    public companion object {
        public const val SUPPORTED_VERSION: Int = 1
    }
}
