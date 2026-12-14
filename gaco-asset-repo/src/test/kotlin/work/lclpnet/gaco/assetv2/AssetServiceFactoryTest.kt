package work.lclpnet.gaco.assetv2

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import work.lclpnet.gaco.assetv2.config.AssetLock
import work.lclpnet.gaco.assetv2.config.AssetRepoConfig
import work.lclpnet.gaco.assetv2.config.RepositoryAuth
import work.lclpnet.gaco.assetv2.config.RepositoryConfig
import java.net.URI
import java.nio.file.Path

class AssetServiceFactoryTest {

    private val logger = LoggerFactory.getLogger(AssetServiceFactoryTest::class.java)

    @TempDir
    lateinit var cacheDir: Path

    @TempDir
    lateinit var workingDir: Path

    private fun factory(cacheDir: Path? = this.cacheDir) = AssetServiceFactory(logger, cacheDir, workingDir)

    private fun config(vararg repos: RepositoryConfig, provides: Map<String, String> = mapOf()) =
        AssetRepoConfig(version = 1, repositories = repos.toList(), provides = provides)

    private val AssetRepo.uriTransport get() = transport as UriRepoTransport

    @Test
    fun create_keepsOrder() {
        val service = factory().create(config(
            RepositoryConfig("a", "https://a.example/"),
            RepositoryConfig("b", "https://b.example/"),
        ))

        assertEquals(
            listOf(URI("https://a.example/"), URI("https://b.example/")),
            service.repos.map { it.uriTransport.root },
        )
    }

    @Test
    fun create_disabledRepoSkipped() {
        val service = factory().create(config(
            RepositoryConfig("a", "https://a.example/", enabled = false),
            RepositoryConfig("b", "https://b.example/"),
        ))

        assertEquals(listOf(URI("https://b.example/")), service.repos.map { it.uriTransport.root })
    }

    @Test
    fun create_httpCachedPerRepo() {
        val service = factory().create(config(
            RepositoryConfig("a", "https://a.example/"),
            RepositoryConfig("b", "http://b.example/"),
        ))

        assertEquals(
            listOf(cacheDir.resolve("a"), cacheDir.resolve("b")),
            service.repos.map { it.uriTransport.cache?.rootDir },
        )
    }

    @Test
    fun create_cacheDisabled() {
        val service = factory().create(config(RepositoryConfig("a", "https://a.example/", cache = false)))

        assertNull(service.repos.single().uriTransport.cache)
    }

    @Test
    fun create_noCacheDir_notCached() {
        val service = factory(cacheDir = null).create(config(RepositoryConfig("a", "https://a.example/")))

        assertNull(service.repos.single().uriTransport.cache)
    }

    @Test
    fun create_localRepos_notCached() {
        val service = factory().create(config(
            RepositoryConfig("file", workingDir.resolve("file").toUri().toString()),
            RepositoryConfig("path", "assets/dev"),
        ))

        assertTrue(service.repos.all { it.uriTransport.cache == null })
    }

    @Test
    fun create_localPath_resolvedAgainstWorkingDir() {
        val service = factory().create(config(RepositoryConfig("local", "assets/dev")))

        val expected = workingDir.resolve("assets/dev").toAbsolutePath().normalize().toUri()

        assertEquals(expected.path.removeSuffix("/") + "/", service.repos.single().uriTransport.root.path)
    }

    @Test
    fun create_localPath_servesFiles() = runTest {
        val service = factory().create(config(RepositoryConfig("local", Path.of("src/test/resources/assets/minimal").toAbsolutePath().toString())))

        val res = service.get("maps/spleef/arena", "map.txt")

        assertTrue(res is AssetFetchResult.Success)
        (res as AssetFetchResult.Success).data.close()
    }

    @Test
    fun create_invalidIdsSkipped() {
        val service = factory().create(config(
            RepositoryConfig("..", "https://a.example/"),
            RepositoryConfig("a/b", "https://b.example/"),
            RepositoryConfig("", "https://c.example/"),
            RepositoryConfig("ok", "https://d.example/"),
        ))

        assertEquals(listOf(URI("https://d.example/")), service.repos.map { it.uriTransport.root })
    }

    @Test
    fun create_duplicateIdsSkipped() {
        val service = factory().create(config(
            RepositoryConfig("a", "https://a.example/"),
            RepositoryConfig("A", "https://b.example/"),
            RepositoryConfig("a", "https://c.example/"),
        ))

        assertEquals(listOf(URI("https://a.example/")), service.repos.map { it.uriTransport.root })
    }

    @Test
    fun create_disabledRepo_doesNotClaimId() {
        val service = factory().create(config(
            RepositoryConfig("a", "https://a.example/", enabled = false),
            RepositoryConfig("a", "https://b.example/"),
        ))

        assertEquals(listOf(URI("https://b.example/")), service.repos.map { it.uriTransport.root })
    }

    @Test
    fun create_providesMerged_configWins() {
        val service = factory().create(
            config(provides = mapOf("minecraft" to "26.3", "map_format" to "4")),
            provides = mapOf("minecraft" to "26.1", "data" to 2),
        )

        assertEquals(ProvidedVersions.of(mapOf("minecraft" to "26.3", "map_format" to "4", "data" to 2)), service.provides)
    }

    @Test
    fun create_invalidProvides_throws() {
        assertThrows<IllegalArgumentException> {
            factory().create(config(), provides = mapOf("x" to 1.5))
        }
    }

    @Test
    fun create_plainHttpWithAuth_skipped() {
        val auth = RepositoryAuth.Header(value = "Bearer secret")

        val service = factory().create(config(
            RepositoryConfig("a", "http://a.example/", auth = auth),
            RepositoryConfig("b", "https://b.example/", auth = auth),
            RepositoryConfig("c", "http://localhost:8080/", auth = auth),
        ))

        assertEquals(
            listOf(URI("https://b.example/"), URI("http://localhost:8080/")),
            service.repos.map { it.uriTransport.root },
        )
    }

    @Test
    fun create_repoIdsAssigned() {
        val service = factory().create(config(
            RepositoryConfig("a", "https://a.example/"),
            RepositoryConfig("b", "https://b.example/"),
        ))

        assertEquals(listOf("a", "b"), service.repos.map { it.id })
    }

    @Test
    fun create_locksApplied_unknownRepoIgnored() {
        val service = factory().create(AssetRepoConfig(
            version = 1,
            repositories = listOf(
                RepositoryConfig("a", "https://a.example/"),
                RepositoryConfig("b", "https://b.example/", enabled = false),
            ),
            locks = listOf(
                AssetLock("maps/x", "1"),
                AssetLock("maps/y", "2", repo = "a"),
                AssetLock("maps/y", "3", repo = "b"),
                AssetLock("maps/y", "4", repo = "typo"),
            ),
        ))

        assertEquals("1", service.locks.lockedVersion("maps/x", "a"))
        assertEquals("2", service.locks.lockedVersion("maps/y", "a"))
        assertNull(service.locks.lockedVersion("maps/y", "b"))
        assertNull(service.locks.lockedVersion("maps/y", "typo"))
    }

    @Test
    fun create_duplicateLocks_throws() {
        assertThrows<IllegalArgumentException> {
            factory().create(AssetRepoConfig(
                version = 1,
                locks = listOf(AssetLock("maps/x", "1"), AssetLock("maps/x", "2")),
            ))
        }
    }

    @Test
    fun create_exclusionsApplied() = runTest {
        val service = factory().create(AssetRepoConfig(
            version = 1,
            repositories = listOf(RepositoryConfig("local", Path.of("src/test/resources/assets/minimal").toAbsolutePath().toString())),
            exclude = listOf("maps/spleef/arena"),
        ))

        assertEquals(listOf("maps/spleef/snow_valley"), (service.getListing("maps/spleef") as AssetListingResult.Success).listing.items.map { it.item.asset })
    }
}
