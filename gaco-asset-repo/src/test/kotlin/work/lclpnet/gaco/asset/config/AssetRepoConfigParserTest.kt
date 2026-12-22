package work.lclpnet.gaco.asset.config

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

class AssetRepoConfigParserTest {

    private val logger = LoggerFactory.getLogger(AssetRepoConfigParserTest::class.java)

    @TempDir
    lateinit var tempDir: Path

    private fun parser(env: Map<String, String> = mapOf()) = AssetRepoConfigParser(logger, env::get, tempDir)

    private fun success(result: ConfigLoadResult): ConfigLoadResult.Success {
        assertInstanceOf(ConfigLoadResult.Success::class.java, result, result.toString())
        return result as ConfigLoadResult.Success
    }

    private fun failure(result: ConfigLoadResult): ConfigError {
        assertInstanceOf(ConfigLoadResult.Failure::class.java, result, result.toString())
        return (result as ConfigLoadResult.Failure).error
    }

    @Test
    fun fullExample_parsed() {
        val result = parser(mapOf("TOKEN" to "abc")).load(
            $$"""
            version: 1
            repositories:
              - id: release
                uri: https://assets.lclpnet.work/v1/assets/release/
              - id: private
                uri: https://assets.lclpnet.work/v1/assets/private/
                auth:
                  type: header
                  value: Bearer ${env:TOKEN}
              - id: internal
                uri: https://10.153.1.1/assets/
                auth:
                  type: basic
                  user: user
                  password: pw
                cache: false
              - id: local
                uri: assets/dev
                enabled: false
            locks:
              - asset: maps/spleef/arena
                version: 2
              - asset: maps/spleef
                version: 5
                repo: internal
            provides:
              minecraft: "26.3"
              map_format: 4
            exclude:
              - maps/spleef/test_*
            """.trimIndent()
        )

        val expected = AssetRepoConfig(
            version = 1,
            repositories = listOf(
                RepositoryConfig("release", "https://assets.lclpnet.work/v1/assets/release/"),
                RepositoryConfig(
                    "private", "https://assets.lclpnet.work/v1/assets/private/",
                    auth = RepositoryAuth.Header("Authorization", "Bearer abc"),
                ),
                RepositoryConfig(
                    "internal", "https://10.153.1.1/assets/",
                    auth = RepositoryAuth.Basic("user", "pw"), cache = false,
                ),
                RepositoryConfig("local", "assets/dev", enabled = false),
            ),
            locks = listOf(
                AssetLock("maps/spleef/arena", "2"),
                AssetLock("maps/spleef", "5", repo = "internal"),
            ),
            provides = mapOf("minecraft" to "26.3", "map_format" to "4"),
            exclude = listOf("maps/spleef/test_*"),
        )

        assertEquals(ConfigLoadResult.Success(expected), result)
    }

    @Test
    fun minimal_defaults() {
        val config = success(parser().load("version: 1")).config
        assertEquals(AssetRepoConfig(version = 1), config)
    }

    @Test
    fun malformedYaml_syntaxError() {
        assertInstanceOf(ConfigError.Syntax::class.java, failure(parser().load("version: [1")))
    }

    @Test
    fun missingRequiredField_invalid() {
        val error = failure(parser().load("version: 1\nrepositories:\n  - id: x\n"))
        assertInstanceOf(ConfigError.Invalid::class.java, error)
    }

    @Test
    fun unsupportedVersion() {
        assertEquals(ConfigError.UnsupportedVersion(2), failure(parser().load("version: 2")))
    }

    @Test
    fun envPlaceholder_withDefault() {
        val yaml = $$"version: 1\nprovides:\n  a: ${env:A:-4}\n  b: 1${env:B:-}\n"

        assertEquals(mapOf("a" to "4", "b" to "1"), success(parser().load(yaml)).config.provides)
        assertEquals(mapOf("a" to "7", "b" to "1.2"), success(parser(mapOf("A" to "7", "B" to ".2")).load(yaml)).config.provides)
    }

    @Test
    fun placeholder_inNonStringScalar() {
        val yaml = $$"version: 1\nrepositories:\n  - id: r\n    uri: u\n    cache: ${env:CACHE:-false}\n"
        assertFalse(success(parser().load(yaml)).config.repositories.single().cache)
    }

    @Test
    fun escapedPlaceholder_literal() {
        val config = success(parser().load($$$"version: 1\nexclude: [\"$${env:X}\"]\n")).config
        assertEquals(listOf($$"${env:X}"), config.exclude)
    }

    @Test
    fun filePlaceholder_stripsOneFinalNewline() {
        Files.writeString(tempDir.resolve("secret"), "s3cret\n\n")

        val config = success(parser().load($$"version: 1\nprovides:\n  a: ${file:secret}\n")).config
        assertEquals("s3cret\n", config.provides["a"])
    }

    @Test
    fun filePlaceholder_absolutePath() {
        val file = tempDir.resolve("abs")
        Files.writeString(file, "value\r\n")

        val config = success(parser().load($$"version: 1\nprovides:\n  a: \"${file:$$file}\"\n")).config
        assertEquals("value", config.provides["a"])
    }

    @Test
    fun resolvedValue_notExpandedAgain() {
        val config = success(parser(mapOf("A" to $$"${env:B}", "B" to "nope")).load(
            $$"version: 1\nprovides:\n  a: ${env:A}\n"
        )).config

        assertEquals($$"${env:B}", config.provides["a"])
    }

    @Test
    fun resolvedValue_notParsedAsYaml() {
        val config = success(parser(mapOf("A" to "x\nversion: 2")).load(
            $$"version: 1\nprovides:\n  a: ${env:A}\n"
        )).config

        assertEquals(1, config.version)
        assertEquals("x\nversion: 2", config.provides["a"])
    }

    @Test
    fun mapKeys_notSubstituted() {
        val config = success(parser(mapOf("K" to "x")).load($$"version: 1\nprovides:\n  ${env:K}: 1\n")).config
        assertEquals(mapOf($$"${env:K}" to "1"), config.provides)
    }

    @Test
    fun unresolvablePlaceholder_inRepo_skipsRepo() {
        val result = success(parser().load(
            $$"""
            version: 1
            repositories:
              - id: first
                uri: a
              - id: private
                uri: b
                auth:
                  type: header
                  value: ${env:MISSING}
              - id: last
                uri: c
            """.trimIndent()
        ))

        assertEquals(listOf("first", "last"), result.config.repositories.map { it.id })
        assertEquals(1, result.skipped.size)

        val skipped = result.skipped.single()
        assertEquals(1, skipped.index)
        assertEquals("private", skipped.id)
        assertTrue("env:MISSING" in skipped.reason, skipped.reason)
    }

    @Test
    fun unsupportedPrefix_inRepo_skipsRepo() {
        val result = success(parser().load(
            $$"version: 1\nrepositories:\n  - id: r\n    uri: ${script:javascript:1+1}\n  - id: s\n    uri: ${NO_PREFIX}\n"
        ))

        assertTrue(result.config.repositories.isEmpty())
        assertEquals(listOf("r", "s"), result.skipped.map { it.id })
    }

    @Test
    fun unreadableFile_inRepo_skipsRepo() {
        val result = success(parser().load(
            $$"version: 1\nrepositories:\n  - id: r\n    uri: ${file:does/not/exist}\n"
        ))

        assertEquals(listOf("r"), result.skipped.map { it.id })
    }

    @Test
    fun unresolvablePlaceholder_outsideRepo_fails() {
        val error = failure(parser().load($$"version: 1\nprovides:\n  a: ${env:MISSING}\n"))

        assertInstanceOf(ConfigError.Placeholder::class.java, error)
        assertEquals(3, (error as ConfigError.Placeholder).line)
    }

    @Test
    fun invalidSubstitutedValue_hidesValue() {
        val error = failure(parser(mapOf("SECRET" to "hunter2")).load(
            $$"version: 1\nrepositories:\n  - id: r\n    uri: u\n    cache: ${env:SECRET}\n"
        ))

        assertInstanceOf(ConfigError.Invalid::class.java, error)
        assertFalse("hunter2" in error.message, error.message)
    }

    @Test
    fun secretsNotInToString() {
        val config = success(parser(mapOf("SECRET" to "hunter2")).load(
            $$"""
            version: 1
            repositories:
              - id: a
                uri: https://a
                auth: { type: header, value: "${env:SECRET}" }
              - id: b
                uri: https://b
                auth: { type: basic, user: u, password: "${env:SECRET}" }
            """.trimIndent()
        )).config

        assertFalse("hunter2" in config.toString(), config.toString())
    }

    @Test
    fun invalidProvides_invalid() {
        // any non-empty string is a valid (non-semantic) version
        val error = failure(parser().load("version: 1\nprovides:\n  minecraft: \"\"\n"))

        assertInstanceOf(ConfigError.Invalid::class.java, error)
        assertEquals(3, (error as ConfigError.Invalid).line)
        assertTrue("minecraft" in error.message, error.message)
    }

    @Test
    fun invalidSubstitutedValue_semanticError_hidesValue() {
        val error = failure(parser(mapOf("PATTERN" to "//")).load($$"version: 1\nexclude:\n  - ${env:PATTERN}\n"))

        assertInstanceOf(ConfigError.Invalid::class.java, error)
        assertTrue("message hidden" in error.message, error.message)
        assertFalse("//" in error.message, error.message)
    }

    @Test
    fun duplicateLocks_invalid() {
        val error = failure(parser().load(
            """
            version: 1
            locks:
              - asset: maps/x
                version: 1
              - asset: maps/x/
                version: 2
              - asset: maps/x
                version: 3
                repo: a
            """.trimIndent()
        ))

        assertInstanceOf(ConfigError.Invalid::class.java, error)
        assertEquals(5, (error as ConfigError.Invalid).line)
    }

    @Test
    fun locksForDifferentRepos_valid() {
        success(parser().load(
            """
            version: 1
            locks:
              - asset: maps/x
                version: 1
              - asset: maps/x
                version: 2
                repo: a
            """.trimIndent()
        ))
    }

    @Test
    fun emptyExclusionPattern_invalid() {
        val error = failure(parser().load("version: 1\nexclude:\n  - maps/**\n  - /\n"))

        assertInstanceOf(ConfigError.Invalid::class.java, error)
        assertEquals(4, (error as ConfigError.Invalid).line)
    }
}
