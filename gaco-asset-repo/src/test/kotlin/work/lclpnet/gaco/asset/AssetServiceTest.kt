package work.lclpnet.gaco.asset

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import work.lclpnet.gaco.asset.config.AssetLock
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path

class AssetServiceTest {

    val minimalRoot: Path = Path.of("src/test/resources/assets/minimal")
    val advancedRoot: Path = Path.of("src/test/resources/assets/advanced")
    val nonExistentRoot: Path = Path.of("src/test/resources/assets/does_not_exist")
    val brokenRoot: Path = Path.of("src/test/resources/assets/broken")
    val lenientRoot: Path = Path.of("src/test/resources/assets/lenient")
    val logger: Logger = LoggerFactory.getLogger(AssetServiceTest::class.java)

    @Test
    fun minimal_arena_get() = runTest {
        val service = service(repo(minimalRoot))

        val res = service.get(
            asset = "maps/spleef/arena",
            file = "map.txt",
        )

        assertEquals("This is map 'arena', version 2", res.readText())
    }

    @Test
    fun minimal_spleef_getListing() = runTest {
        val repo = repo(minimalRoot)
        val service = AssetService(repos = listOf(repo), logger = logger)

        val res = service.getListing("maps/spleef").listing()

        val expected = ResolvedListing(items = listOf(
            ResolvedListingItem(
                item = ListingItem("maps/spleef/arena"),
                repoId = repo.id,
            ),
            ResolvedListingItem(
                item = ListingItem("maps/spleef/snow_valley"),
                repoId = repo.id,
            ),
        ))

        assertEquals(expected, res)
    }

    @Test
    fun advanced_spleef_getListing_properties() = runTest {
        val advanced = repo(advancedRoot)
        // listing v3 requires minecraft >=26.3
        val service = service(advanced, provides = mapOf("minecraft" to "26.3"))

        val res = service.getListing("maps/spleef").listing()

        val items = res.items.associateBy { it.item.asset }
        assertEquals(setOf("maps/spleef/arena", "maps/spleef/snow_valley"), items.keys)
        assertTrue(res.items.all { it.repoId == advanced.id })

        // the properties of "arena" are equal in v2 and v3 of the listing
        val arena = items.getValue("maps/spleef/arena").item.properties
        assertEquals(
            mapOf(
                "icon" to "minecraft:spruce_planks",
                "authors" to listOf("@person.lclp"),
                "name" to mapOf(
                    "en" to "Arena",
                    "de" to "Spleef-Arena",
                ),
            ),
            arena,
        )

        // "snow_valley" only has properties in v3 of the listing
        val snowValley = items.getValue("maps/spleef/snow_valley").item.properties
        assertEquals(
            mapOf(
                "icon" to "minecraft:snow_block",
                "authors" to listOf("@person.bops", "@person.lclp"),
                "name" to mapOf(
                    "en" to "Snow Valley",
                    "de" to "Schneetal",
                ),
            ),
            snowValley,
        )
    }

    @Test
    fun missingAsset_get_assetNotFound() = runTest {
        val service = service(repo(minimalRoot))

        val res = service.get("maps/spleef/does_not_exist", "map.txt")

        assertSame(AssetFetchResult.AssetNotFound, res)
    }

    @Test
    fun missingFile_get_fileNotFound() = runTest {
        // asset.yml and the version directory exist, but the requested file does not
        val service = service(repo(minimalRoot))

        val res = service.get("maps/spleef/arena", "does_not_exist.txt")

        assertSame(AssetFetchResult.FileNotFound, res)
    }

    @Test
    fun missingVersionDirectory_get_assetNotFound() = runTest {
        // advanced/maps/parkour/tower/asset.yml declares version 2, but there is no @2 directory
        val service = service(repo(advancedRoot))

        val res = service.get("maps/parkour/tower", "map.txt")

        // file not found -> repo fault in this case (it declared that it has the version)
        assertSame(AssetFetchResult.FileNotFound, res)
    }

    @Test
    fun missingAssetYml_getListing_assetNotFound() = runTest {
        val service = service(repo(minimalRoot))

        val res = service.getListing("maps/does_not_exist")

        assertSame(AssetListingResult.AssetNotFound, res)
    }

    @Test
    fun missingIndexYml_getListing_repoUnavailable() = runTest {
        // advanced/maps/tnt_run/asset.yml exists, but @1/index.yml does not
        val service = service(repo(advancedRoot))

        val res = service.getListing("maps/tnt_run")

        val unavailable = assertInstanceOf(AssetListingResult.RepoUnavailable::class.java, res)
        assertEquals(listOf("advanced"), unavailable.problems.map { it.repoId })
    }

    @Test
    fun multiRepo_get_firstRepoHasPriority() = runTest {
        // "maps/parkour/jungle" exists in both repos
        val advanced = repo(advancedRoot)
        val minimal = repo(minimalRoot)

        val advancedFirst = service(advanced, minimal).get("maps/parkour/jungle", "map.txt")
        assertEquals("This is map 'jungle', version 1 (advanced repo)", advancedFirst.readText())

        val minimalFirst = service(minimal, advanced).get("maps/parkour/jungle", "map.txt")
        assertEquals("This is map 'jungle', version 1", minimalFirst.readText())
    }

    @Test
    fun multiRepo_get_latestVersionAmongReposIsPicked() = runTest {
        // "maps/parkour/canyon": minimal (first, higher priority) only has v1, advanced (second) has v1 and v2.
        // the latest version is determined among all repos, so v2 from advanced must be picked.
        val service = service(repo(minimalRoot), repo(advancedRoot))

        val res = service.get("maps/parkour/canyon", "map.txt")

        assertEquals("This is map 'canyon', version 2 (advanced repo)", res.readText())
    }

    @Test
    fun multiRepo_assetOnlyInSecondRepo_get() = runTest {
        // advanced has no maps/tnt_run/desert/asset.yml, so the asset must be found in minimal
        val service = service(repo(advancedRoot), repo(minimalRoot))

        val res = service.get("maps/tnt_run/desert", "map.txt")

        assertEquals("This is map 'desert', version 1", res.readText())
    }

    @Test
    fun multiRepo_assetInNoRepo_assetNotFound() = runTest {
        val service = service(repo(advancedRoot), repo(minimalRoot))

        assertSame(AssetFetchResult.AssetNotFound, service.get("maps/parkour/does_not_exist", "map.txt"))
    }

    @Test
    fun multiRepo_fileIsNotResolvedInOtherRepo_get() = runTest {
        // advanced declares tower version 2 without providing its files.
        // minimal has maps/parkour/tower/@2/map.txt, but it must not be used, because the
        // asset version was resolved in the advanced repo.
        val service = service(repo(advancedRoot), repo(minimalRoot))

        val res = service.get("maps/parkour/tower", "map.txt")

        assertSame(AssetFetchResult.FileNotFound, res)
    }

    @Test
    fun multiRepo_fileOnlyInOtherRepo_isNotResolvedInOtherRepo_get() = runTest {
        // jungle v1 exists in both repos and is resolved in advanced (first repo).
        // only minimal has jungle/@1/preview.txt, but it must not be used as a fallback.
        val service = service(repo(advancedRoot), repo(minimalRoot))

        val res = service.get("maps/parkour/jungle", "preview.txt")

        assertSame(AssetFetchResult.FileNotFound, res)
    }

    @Test
    fun multiRepo_getListing_mergedWithFirstRepoPriority() = runTest {
        val advanced = repo(advancedRoot)
        val minimal = repo(minimalRoot)
        val service = service(advanced, minimal)

        val res = service.getListing("maps/parkour").listing()

        val items = res.items.associateBy { it.item.asset }
        assertEquals(setOf("maps/parkour/tower", "maps/parkour/jungle", "maps/parkour/cave"), items.keys)
        assertEquals(3, res.items.size, "Every asset should be listed exactly once")

        assertEquals(advanced.id, items.getValue("maps/parkour/tower").repoId)
        assertEquals(advanced.id, items.getValue("maps/parkour/jungle").repoId)
        assertEquals(minimal.id, items.getValue("maps/parkour/cave").repoId)

        // properties are taken from the item of the repo with the highest priority
        val tower = items.getValue("maps/parkour/tower").item.properties
        assertEquals(
            mapOf(
                "icon" to "minecraft:stone_bricks",
                "name" to mapOf(
                    "en" to "Tower",
                    "de" to "Turm",
                ),
            ),
            tower,
        )

        // "jungle" has no properties in the advanced repo
        assertEquals(mapOf<String, Any?>(), items.getValue("maps/parkour/jungle").item.properties)
    }

    @Test
    fun multiRepo_getListing_reversedOrder() = runTest {
        val advanced = repo(advancedRoot)
        val minimal = repo(minimalRoot)
        val service = service(minimal, advanced)

        val res = service.getListing("maps/parkour").listing()

        val expected = ResolvedListing(items = listOf(
            ResolvedListingItem(ListingItem("maps/parkour/tower"), minimal.id),
            ResolvedListingItem(ListingItem("maps/parkour/jungle"), minimal.id),
            ResolvedListingItem(ListingItem("maps/parkour/cave"), minimal.id),
        ))

        assertEquals(expected, res)
    }

    @Test
    fun multiRepo_spleef_getListing_firstRepoHasPriority() = runTest {
        val advanced = repo(advancedRoot)
        val service = service(advanced, repo(minimalRoot))

        val res = service.getListing("maps/spleef").listing()

        assertEquals(setOf("maps/spleef/arena", "maps/spleef/snow_valley"), res.items.map { it.item.asset }.toSet())
        assertEquals(2, res.items.size, "Every asset should be listed exactly once")
        assertTrue(res.items.all { it.repoId == advanced.id })
    }

    @Test
    fun multiRepo_getListing_indexMissingInFirstRepo() = runTest {
        // advanced has maps/tnt_run/asset.yml but no index.yml; minimal provides a complete listing
        val minimal = repo(minimalRoot)
        val service = service(repo(advancedRoot), minimal)

        val res = service.getListing("maps/tnt_run").listing()

        val expected = ResolvedListing(items = listOf(
            ResolvedListingItem(ListingItem("maps/tnt_run/desert"), minimal.id),
        ))

        assertEquals(expected, res)
    }

    @Test
    fun unreachableRepo_get_otherReposAreUsed() = runTest {
        val service = service(unreachableRepo(), repo(minimalRoot))

        val res = service.get("maps/spleef/arena", "map.txt")

        assertEquals("This is map 'arena', version 2", res.readText())
    }

    @Test
    fun unreachableRepo_getListing_otherReposAreUsed() = runTest {
        val minimal = repo(minimalRoot)
        val service = service(unreachableRepo(), minimal)

        val res = service.getListing("maps/spleef").listing()

        val expected = ResolvedListing(items = listOf(
            ResolvedListingItem(ListingItem("maps/spleef/arena"), minimal.id),
            ResolvedListingItem(ListingItem("maps/spleef/snow_valley"), minimal.id),
        ))

        assertEquals(expected, res)
    }

    @Test
    fun unreachableRepo_only_repoUnavailable() = runTest {
        val service = service(unreachableRepo())

        assertInstanceOf(AssetFetchResult.RepoUnavailable::class.java, service.get("maps/spleef/arena", "map.txt"))
        assertInstanceOf(AssetListingResult.RepoUnavailable::class.java, service.getListing("maps/spleef"))
    }

    @Test
    fun unreachableRepo_assetMissingElsewhere_repoUnavailable() = runTest {
        // the unreachable repo might provide the asset, so "not found" would be wrong
        val service = service(unreachableRepo(), repo(minimalRoot))

        assertInstanceOf(AssetFetchResult.RepoUnavailable::class.java, service.get("maps/parkour/does_not_exist", "map.txt"))
    }

    @Test
    fun failingFileFetch_get_sameVersionFromOtherRepo() = runTest {
        // both repos provide arena version 2. the first one fails to serve its files
        val service = service(failingFilesRepo(minimalRoot), repo(advancedRoot), provides = mapOf("minecraft" to "26.3"))

        val res = service.get("maps/spleef/arena", "map.txt")

        assertEquals(advancedRoot.resolve("maps/spleef/arena/@2/map.txt").toFile().readText(), res.readText())
    }

    @Test
    fun failingFileFetch_noOtherRepoWithSameVersion_repoUnavailable() = runTest {
        val service = service(failingFilesRepo(minimalRoot))

        assertInstanceOf(AssetFetchResult.RepoUnavailable::class.java, service.get("maps/spleef/arena", "map.txt"))
    }

    @Test
    fun nonExistentRepoRoot_get_otherReposAreUsed() = runTest {
        val service = service(repo(nonExistentRoot), repo(minimalRoot))

        val res = service.get("maps/spleef/arena", "map.txt")

        assertEquals("This is map 'arena', version 2", res.readText())
    }

    @Test
    fun nonExistentRepoRoot_getListing_otherReposAreUsed() = runTest {
        val minimal = repo(minimalRoot)
        val service = service(repo(nonExistentRoot), minimal)

        val res = service.getListing("maps/tnt_run").listing()

        val expected = ResolvedListing(items = listOf(
            ResolvedListingItem(ListingItem("maps/tnt_run/desert"), minimal.id),
        ))

        assertEquals(expected, res)
    }

    @Test
    fun constraints_get_latestMatchingVersionIsPicked() = runTest {
        // advanced arena: v1 has no constraints, v2 requires minecraft >=26.3
        val advanced = repo(advancedRoot)

        val old = service(advanced, provides = mapOf("minecraft" to "26.2")).get("maps/spleef/arena", "map.txt")
        assertEquals("This is map 'arena', version 1", old.readText())

        val new = service(advanced, provides = mapOf("minecraft" to "26.3")).get("maps/spleef/arena", "map.txt")
        assertEquals("This is map 'arena', version 2 (only available in 26.3+)", new.readText())
    }

    @Test
    fun constraints_keyNotProvided_versionIsSkipped() = runTest {
        // without any provided versions, arena v2 (requires minecraft) can't match
        val service = service(repo(advancedRoot))

        val res = service.get("maps/spleef/arena", "map.txt")

        assertEquals("This is map 'arena', version 1", res.readText())
    }

    @Test
    fun constraints_maze_versionPerRange() = runTest {
        // maze: v1 requires minecraft <=26.1, v2 requires minecraft >=26.3
        val advanced = repo(advancedRoot)

        val old = service(advanced, provides = mapOf("minecraft" to "26.1")).get("maps/maze", "map.txt")
        assertEquals("This is map 'maze', version 1 (26.1 and older)", old.readText())

        val new = service(advanced, provides = mapOf("minecraft" to "26.4")).get("maps/maze", "map.txt")
        assertEquals("This is map 'maze', version 2 (26.3+)", new.readText())
    }

    @Test
    fun constraints_noVersionMatches_noCompatibleVersionFound() = runTest {
        // maze has no version for minecraft 26.2
        val service = service(repo(advancedRoot), provides = mapOf("minecraft" to "26.2"))

        assertInstanceOf(AssetFetchResult.NoCompatibleVersionFound::class.java, service.get("maps/maze", "map.txt"))
    }

    @Test
    fun constraints_keyNotProvided_noCompatibleVersionFound() = runTest {
        // every maze version requires minecraft
        val service = service(repo(advancedRoot))

        assertInstanceOf(AssetFetchResult.NoCompatibleVersionFound::class.java, service.get("maps/maze", "map.txt"))
    }

    @Test
    fun constraints_noVersionMatchesInAnyRepo_assetMissingElsewhere_noCompatibleVersionFound() = runTest {
        // maze only exists in advanced; minimal not having it must not turn the result into AssetNotFound
        val service = service(repo(minimalRoot), repo(advancedRoot), provides = mapOf("minecraft" to "26.2"))

        assertInstanceOf(AssetFetchResult.NoCompatibleVersionFound::class.java, service.get("maps/maze", "map.txt"))
    }

    @Test
    fun constraints_multiRepo_incompatibleVersionInOneRepo_otherRepoIsUsed() = runTest {
        // arena: advanced (first) v2 requires >=26.3, minimal (second) v2 has no constraints.
        // on 26.2, advanced only offers v1, so v2 from minimal wins (highest version among repos)
        val service = service(repo(advancedRoot), repo(minimalRoot), provides = mapOf("minecraft" to "26.2"))

        val res = service.get("maps/spleef/arena", "map.txt")

        assertEquals("This is map 'arena', version 2", res.readText())
    }

    @Test
    fun constraints_getListing_latestMatchingListingVersionIsPicked() = runTest {
        // advanced spleef listing: v2 has no constraints, v3 requires minecraft >=26.3.
        // only v3 has properties for snow_valley
        val advanced = repo(advancedRoot)

        val old = service(advanced, provides = mapOf("minecraft" to "26.2")).getListing("maps/spleef").listing()
        val oldSnowValley = old.items.single { it.item.asset == "maps/spleef/snow_valley" }
        assertEquals(mapOf<String, Any?>(), oldSnowValley.item.properties)

        val new = service(advanced, provides = mapOf("minecraft" to "26.3")).getListing("maps/spleef").listing()
        val newSnowValley = new.items.single { it.item.asset == "maps/spleef/snow_valley" }
        assertEquals("minecraft:snow_block", newSnowValley.item.properties["icon"])
    }

    @Test
    fun lock_get_lockedVersionIsPicked() = runTest {
        val service = service(repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena", "1")))

        assertEquals("This is map 'arena', version 1", service.get("maps/spleef/arena", "map.txt").readText())
    }

    @Test
    fun lock_versionComparedByScheme() = runTest {
        val service = service(repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena/", "01")))

        assertEquals("This is map 'arena', version 1", service.get("maps/spleef/arena", "map.txt").readText())
    }

    @Test
    fun lock_versionMissing_lockedVersionUnavailable() = runTest {
        val service = service(repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena", "5")))

        assertInstanceOf(AssetFetchResult.LockedVersionUnavailable::class.java, service.get("maps/spleef/arena", "map.txt"))
    }

    @Test
    fun lock_otherVersionFormat_lockedVersionUnavailable() = runTest {
        val service = service(repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena", "1.0.0")))

        assertInstanceOf(AssetFetchResult.LockedVersionUnavailable::class.java, service.get("maps/spleef/arena", "map.txt"))
    }

    @Test
    fun lock_constraintsUnsatisfied_noFallback() = runTest {
        // advanced arena v2 requires minecraft >=26.3, v1 would match but must not be used
        val service = service(repo(advancedRoot), locks = listOf(AssetLock("maps/spleef/arena", "2")))

        assertInstanceOf(AssetFetchResult.LockedVersionUnavailable::class.java, service.get("maps/spleef/arena", "map.txt"))
    }

    @Test
    fun lock_multiRepo_lockedVersionFromOtherRepo() = runTest {
        // advanced v2 doesn't satisfy its constraints, but minimal provides v2 without constraints
        val service = service(repo(advancedRoot), repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena", "2")))

        assertEquals("This is map 'arena', version 2", service.get("maps/spleef/arena", "map.txt").readText())
    }

    @Test
    fun lock_repoSpecific_onlyAppliesToThatRepo() = runTest {
        val service = service(
            repo(advancedRoot), repo(minimalRoot),
            provides = mapOf("minecraft" to "26.3"),
            locks = listOf(AssetLock("maps/spleef/arena", "1", repo = "advanced")),
        )

        // advanced is locked to v1, so minimal's v2 is the latest
        assertEquals("This is map 'arena', version 2", service.get("maps/spleef/arena", "map.txt").readText())
    }

    @Test
    fun lock_repoSpecific_overridesGlobal() = runTest {
        val service = service(repo(minimalRoot), locks = listOf(
            AssetLock("maps/spleef/arena", "1"),
            AssetLock("maps/spleef/arena", "2", repo = "minimal"),
        ))

        assertEquals("This is map 'arena', version 2", service.get("maps/spleef/arena", "map.txt").readText())
    }

    @Test
    fun lock_getListing_lockedListingVersion() = runTest {
        val minimal = repo(minimalRoot)
        val service = service(minimal, locks = listOf(AssetLock("maps/spleef", "1", repo = "minimal")))

        val res = service.getListing("maps/spleef").listing()

        assertEquals(ResolvedListing(listOf(ResolvedListingItem(ListingItem("maps/spleef/arena"), minimal.id))), res)
    }

    @Test
    fun lock_getListing_unavailable_repoSkipped() = runTest {
        val minimal = repo(minimalRoot)
        val service = service(repo(advancedRoot), minimal, locks = listOf(AssetLock("maps/spleef", "9", repo = "advanced")))

        val res = service.getListing("maps/spleef").listing()

        assertEquals(setOf("maps/spleef/arena", "maps/spleef/snow_valley"), res.items.map { it.item.asset }.toSet())
        assertTrue(res.items.all { it.repoId == minimal.id })
    }

    @Test
    fun exclude_getListing_exactPath() = runTest {
        val service = service(repo(minimalRoot), exclude = listOf("maps/spleef/arena"))

        val res = service.getListing("maps/spleef").listing()

        assertEquals(listOf("maps/spleef/snow_valley"), res.items.map { it.item.asset })
    }

    @Test
    fun exclude_getListing_glob() = runTest {
        val service = service(repo(minimalRoot), exclude = listOf("maps/parkour/*e*"))

        val res = service.getListing("maps/parkour").listing()

        // tower, jungle and cave contain an "e"
        assertEquals(setOf<String>(), res.items.map { it.item.asset }.toSet())
    }

    @Test
    fun exclude_get_stillFetchable() = runTest {
        val service = service(repo(minimalRoot), exclude = listOf("maps/**"))

        assertEquals(listOf<ResolvedListingItem>(), service.getListing("maps/spleef").listing().items)
        assertEquals("This is map 'arena', version 2", service.get("maps/spleef/arena", "map.txt").readText())
    }

    @Test
    fun invalidPath_get_invalidPath() = runTest {
        val service = service(repo(minimalRoot))

        val invalid = listOf(
            "../../.." to "etc/passwd",
            "maps/spleef/arena" to "../../../../etc/passwd",
            "maps/spleef/arena" to "/etc/passwd",
            "maps/spleef/arena" to "C:/Windows/win.ini",
            "maps/spleef/@1" to "index.yml",
            "maps/spleef/asset.yml" to "map.txt",
            "maps/INDEX.YML" to "map.txt",
            "maps//arena" to "map.txt",
            "" to "map.txt",
        )

        for ([asset, file] in invalid) {
            val res = service.get(asset, file)
            assertInstanceOf(AssetFetchResult.InvalidPath::class.java, res, "get($asset, $file)")
        }
    }

    @Test
    fun surroundingSlashes_get_normalized() = runTest {
        val service = service(repo(minimalRoot))

        val res = service.get("/maps/spleef/arena/", "map.txt")

        assertEquals("This is map 'arena', version 2", res.readText())
    }

    @Test
    fun invalidPath_getListing_invalidPath() = runTest {
        val service = service(repo(minimalRoot))

        assertInstanceOf(AssetListingResult.InvalidPath::class.java, service.getListing("maps/../maps/spleef"))
        assertInstanceOf(AssetListingResult.InvalidPath::class.java, service.getListing("maps/spleef/@1"))
    }

    @Test
    fun invalidListingItems_areIgnored() = runTest {
        val broken = repo(brokenRoot)
        val service = service(broken)

        val res = service.getListing("maps/parkour").listing()

        assertEquals(ResolvedListing(items = listOf(ResolvedListingItem(ListingItem("maps/parkour/canyon"), broken.id))), res)
    }

    @Test
    fun malformedIndex_getListing_otherReposAreUsed() = runTest {
        val minimal = repo(minimalRoot)
        val service = service(repo(brokenRoot), minimal)

        val res = service.getListing("maps/spleef").listing()

        val expected = ResolvedListing(items = listOf(
            ResolvedListingItem(ListingItem("maps/spleef/arena"), minimal.id),
            ResolvedListingItem(ListingItem("maps/spleef/snow_valley"), minimal.id),
        ))

        assertEquals(expected, res)
    }

    @Test
    fun invalidVersionId_get_otherReposAreUsed() = runTest {
        val service = service(repo(brokenRoot), repo(minimalRoot))

        val res = service.get("maps/spleef/arena", "map.txt")

        assertEquals("This is map 'arena', version 2", res.readText())
    }

    @Test
    fun mixedVersioningSchemes_get_firstRepoSchemeWins() = runTest {
        val brokenFirst = service(repo(brokenRoot), repo(minimalRoot))
        assertEquals("This is map 'desert' from the broken repo", brokenFirst.get("maps/tnt_run/desert", "map.txt").readText())

        val minimalFirst = service(repo(minimalRoot), repo(brokenRoot))
        assertEquals("This is map 'desert', version 1", minimalFirst.get("maps/tnt_run/desert", "map.txt").readText())
    }

    @Test
    fun unknownProperties_get_ignored() = runTest {
        val service = service(repo(lenientRoot))

        val res = service.get("maps/extra", "map.txt")

        assertEquals("This is map 'extra', version 1", res.readText())
    }

    @Test
    fun unknownProperties_getListing_ignored() = runTest {
        val lenient = repo(lenientRoot)
        val service = service(lenient)

        val res = service.getListing("maps/extras").listing()

        assertEquals(ResolvedListing(items = listOf(ResolvedListingItem(ListingItem("maps/extra"), lenient.id))), res)
    }

    @Test
    fun success_get_reportsResolvedVersionAndRepo() = runTest {
        // canyon v2 only exists in advanced
        val service = service(repo(minimalRoot), repo(advancedRoot))

        val res = assertInstanceOf(AssetFetchResult.Success::class.java, service.get("maps/parkour/canyon", "map.txt"))
        res.data.close()

        assertEquals(AssetDescriptor("maps/parkour/canyon", "2", "advanced"), res.asset)
    }

    @Test
    fun failingFileFetch_get_reportsRepoOfFallback() = runTest {
        val service = service(failingFilesRepo(minimalRoot), repo(advancedRoot), provides = mapOf("minecraft" to "26.3"))

        val res = assertInstanceOf(AssetFetchResult.Success::class.java, service.get("maps/spleef/arena", "map.txt"))
        res.data.close()

        assertEquals("advanced", res.asset.repoId)
    }

    @Test
    fun noCompatibleVersion_get_reportsReasonsPerRepo() = runTest {
        val service = service(repo(minimalRoot), repo(advancedRoot), provides = mapOf("minecraft" to "26.2"))

        val res = assertInstanceOf(AssetFetchResult.NoCompatibleVersionFound::class.java, service.get("maps/maze", "map.txt"))

        // minimal doesn't have the maze, so it has no problem to report
        val problem = res.problems.single()
        assertEquals("advanced", problem.repoId)
        assertTrue("version 1" in problem.message && "version 2" in problem.message, problem.message)
        assertTrue("minecraft" in problem.message, problem.message)
    }

    @Test
    fun lockedVersionUnavailable_get_reportsReason() = runTest {
        val service = service(repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena", "5")))

        val res = assertInstanceOf(AssetFetchResult.LockedVersionUnavailable::class.java, service.get("maps/spleef/arena", "map.txt"))

        val problem = res.problems.single()
        assertEquals("minimal", problem.repoId)
        assertTrue("5" in problem.message, problem.message)
    }

    @Test
    fun repoUnavailable_get_reportsFailure() = runTest {
        val service = service(unreachableRepo(), repo(minimalRoot))

        val res = assertInstanceOf(AssetFetchResult.RepoUnavailable::class.java, service.get("maps/parkour/does_not_exist", "map.txt"))

        val problem = res.problems.single()
        assertEquals("unreachable", problem.repoId)
        assertTrue("Simulated connection failure" in problem.message, problem.message)
    }

    @Test
    fun failingFileFetch_get_reportsFailure() = runTest {
        val service = service(failingFilesRepo(minimalRoot))

        val res = assertInstanceOf(AssetFetchResult.RepoUnavailable::class.java, service.get("maps/spleef/arena", "map.txt"))

        assertEquals(listOf("failing_files"), res.problems.map { it.repoId })
    }

    @Test
    fun unreachableRepo_getListing_partialSuccessReportsProblem() = runTest {
        val service = service(unreachableRepo(), repo(minimalRoot))

        val res = assertInstanceOf(AssetListingResult.Success::class.java, service.getListing("maps/spleef"))

        assertEquals(listOf("maps/spleef/arena", "maps/spleef/snow_valley"), res.listing.items.map { it.item.asset })
        assertEquals(listOf("unreachable"), res.problems.map { it.repoId })
    }

    @Test
    fun lockedVersionUnavailable_getListing_reportsReason() = runTest {
        // advanced spleef listing v2 and v3 both exist; lock to v3, which requires minecraft >=26.3
        val service = service(repo(advancedRoot), provides = mapOf("minecraft" to "26.2"), locks = listOf(AssetLock("maps/spleef", "3")))

        val res = assertInstanceOf(AssetListingResult.LockedVersionUnavailable::class.java, service.getListing("maps/spleef"))

        assertEquals(listOf("advanced"), res.problems.map { it.repoId })
    }

    @Test
    fun getListing_keepsOrder() = runTest {
        val service = service(repo(advancedRoot), repo(minimalRoot))

        val res = service.getListing("maps/parkour").listing()

        // advanced items first, in index.yml order, then the remaining items of minimal
        assertEquals(
            listOf("maps/parkour/tower", "maps/parkour/jungle", "maps/parkour/cave"),
            res.items.map { it.item.asset },
        )
    }

    @Test
    fun resolve_returnsLatestVersionAmongRepos() = runTest {
        // canyon v2 only exists in advanced
        val service = service(repo(minimalRoot), repo(advancedRoot))

        val res = service.resolve("maps/parkour/canyon")

        assertEquals(AssetResolveResult.Success(AssetDescriptor("maps/parkour/canyon", "2", "advanced")), res)
    }

    @Test
    fun resolve_sameVersion_firstRepoWins() = runTest {
        val service = service(repo(minimalRoot), repo(advancedRoot), provides = mapOf("minecraft" to "26.3"))

        val res = service.resolve("/maps/spleef/arena/")

        assertEquals(AssetResolveResult.Success(AssetDescriptor("maps/spleef/arena", "2", "minimal")), res)
    }

    @Test
    fun resolve_respectsLocks() = runTest {
        val service = service(repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena", "1")))

        val res = service.resolve("maps/spleef/arena")

        assertEquals(AssetResolveResult.Success(AssetDescriptor("maps/spleef/arena", "1", "minimal")), res)
    }

    @Test
    fun resolve_failures() = runTest {
        val service = service(repo(minimalRoot), repo(advancedRoot), provides = mapOf("minecraft" to "26.2"))

        assertEquals(AssetResolveResult.AssetNotFound, service.resolve("maps/does_not_exist"))
        assertInstanceOf(AssetResolveResult.InvalidPath::class.java, service.resolve("maps/../secret"))
        assertInstanceOf(AssetResolveResult.NoCompatibleVersionFound::class.java, service.resolve("maps/maze"))

        val unavailable = service(unreachableRepo()).resolve("maps/spleef/arena")
        assertEquals(listOf("unreachable"), assertInstanceOf(AssetResolveResult.RepoUnavailable::class.java, unavailable).problems.map { it.repoId })

        val locked = service(repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena", "5"))).resolve("maps/spleef/arena")
        assertInstanceOf(AssetResolveResult.LockedVersionUnavailable::class.java, locked)
    }

    @Test
    fun descriptor_get_fetchesExactVersion() = runTest {
        val service = service(repo(minimalRoot))

        val res = service.get(AssetDescriptor("maps/spleef/arena", "1", "minimal"), "map.txt")

        assertEquals("This is map 'arena', version 1", res.readText())
    }

    @Test
    fun descriptor_get_ignoresLocks() = runTest {
        val service = service(repo(minimalRoot), locks = listOf(AssetLock("maps/spleef/arena", "2")))

        val res = service.get(AssetDescriptor("maps/spleef/arena", "1", "minimal"), "map.txt")

        assertEquals("This is map 'arena', version 1", res.readText())
    }

    @Test
    fun descriptor_get_reportsNormalizedDescriptor() = runTest {
        val service = service(repo(minimalRoot))

        val res = service.get(AssetDescriptor("/maps/spleef/arena/", "1", "minimal"), "map.txt")

        val success = assertInstanceOf(AssetFetchResult.Success::class.java, res)
        success.data.close()

        assertEquals(AssetDescriptor("maps/spleef/arena", "1", "minimal"), success.asset)
    }

    @Test
    fun descriptor_get_noFallbackToOtherRepos() = runTest {
        // canyon v2 only exists in advanced
        val service = service(repo(minimalRoot), repo(advancedRoot))

        val res = service.get(AssetDescriptor("maps/parkour/canyon", "2", "minimal"), "map.txt")

        assertEquals(AssetFetchResult.VersionNotFound, res)
    }

    @Test
    fun descriptor_get_unknownRepo() = runTest {
        val service = service(repo(minimalRoot))

        val res = service.get(AssetDescriptor("maps/spleef/arena", "1", "does_not_exist"), "map.txt")

        assertEquals(AssetFetchResult.RepoNotFound("does_not_exist"), res)
    }

    @Test
    fun descriptor_get_missingAssetFileOrVersion() = runTest {
        val service = service(repo(minimalRoot), repo(advancedRoot))

        assertEquals(AssetFetchResult.AssetNotFound, service.get(AssetDescriptor("maps/maze", "1", "minimal"), "map.txt"))
        assertEquals(AssetFetchResult.VersionNotFound, service.get(AssetDescriptor("maps/spleef/arena", "3", "minimal"), "map.txt"))
        assertEquals(AssetFetchResult.FileNotFound, service.get(AssetDescriptor("maps/spleef/arena", "1", "minimal"), "missing.txt"))
    }

    @Test
    fun descriptor_get_invalidPaths() = runTest {
        val service = service(repo(minimalRoot))

        for (descriptor in listOf(
            AssetDescriptor("maps/../secret", "1", "minimal"),
            AssetDescriptor("maps/spleef/arena", "1/../..", "minimal"),
            AssetDescriptor("maps/spleef/arena", "..", "minimal"),
            AssetDescriptor("maps/spleef/arena", "", "minimal"),
        )) {
            assertInstanceOf(AssetFetchResult.InvalidPath::class.java, service.get(descriptor, "map.txt"), descriptor.toString())
        }

        assertInstanceOf(AssetFetchResult.InvalidPath::class.java, service.get(AssetDescriptor("maps/spleef/arena", "1", "minimal"), "../../asset.yml"))
    }

    @Test
    fun descriptor_get_failingRepo() = runTest {
        val service = service(failingFilesRepo(minimalRoot), repo(minimalRoot, id = "minimal"))

        val res = service.get(AssetDescriptor("maps/spleef/arena", "1", "failing_files"), "map.txt")

        assertEquals(listOf("failing_files"), assertInstanceOf(AssetFetchResult.RepoUnavailable::class.java, res).problems.map { it.repoId })
    }

    @Test
    fun descriptor_get_fetchesFurtherFilesOfResolvedVersion() = runTest {
        // jungle v1 exists in both repos, but only minimal has the preview
        val service = service(repo(minimalRoot), repo(advancedRoot))

        val first = assertInstanceOf(AssetFetchResult.Success::class.java, service.get("maps/parkour/jungle", "map.txt"))
        first.data.close()

        assertEquals("Preview of map 'jungle' (only present in the minimal repo)", service.get(first.asset, "preview.txt").readText())
    }

    @Test
    fun async_resolveAndGetByDescriptor() = runTest {
        val service = service(repo(minimalRoot))

        val resolved = assertInstanceOf(AssetResolveResult.Success::class.java, service.resolveAsync("maps/spleef/arena").join())

        assertEquals("This is map 'arena', version 2", service.getAsync(resolved.asset, "map.txt").join().readText())
    }

    @Test
    fun closed_requestsFail() = runTest {
        val service = service(repo(minimalRoot))
        service.close()

        assertInstanceOf(IllegalStateException::class.java, runCatching { service.get("maps/spleef/arena", "map.txt") }.exceptionOrNull())
        assertInstanceOf(IllegalStateException::class.java, runCatching { service.getListing("maps/spleef") }.exceptionOrNull())
        assertThrows(IllegalStateException::class.java) { service.getAsync("maps/spleef/arena", "map.txt") }
        assertThrows(IllegalStateException::class.java) { service.getListingAsync("maps/spleef") }
        assertInstanceOf(IllegalStateException::class.java, runCatching { service.resolve("maps/spleef/arena") }.exceptionOrNull())
        assertInstanceOf(IllegalStateException::class.java, runCatching { service.get(AssetDescriptor("maps/spleef/arena", "1", "minimal"), "map.txt") }.exceptionOrNull())
        assertThrows(IllegalStateException::class.java) { service.resolveAsync("maps/spleef/arena") }
        assertThrows(IllegalStateException::class.java) { service.getAsync(AssetDescriptor("maps/spleef/arena", "1", "minimal"), "map.txt") }

        // closing again has no effect
        service.close()
    }

    @Test
    fun results_readableToString() {
        assertEquals("AssetNotFound", AssetFetchResult.AssetNotFound.toString())
        assertEquals("FileNotFound", AssetFetchResult.FileNotFound.toString())
        assertEquals("AssetNotFound", AssetListingResult.AssetNotFound.toString())
        assertEquals("AssetNotFound", AssetResolveResult.AssetNotFound.toString())
        assertEquals("VersionNotFound", AssetFetchResult.VersionNotFound.toString())
    }

    private fun repo(root: Path, id: String = root.fileName.toString()) = AssetRepo(id, UriRepoTransport(root.toUri(), logger), logger)

    private fun unreachableRepo() = AssetRepo("unreachable", UnreachableRepoTransport(), logger)

    /** A repo that serves `asset.yml` files, but fails to fetch any file of an asset version. */
    private fun failingFilesRepo(root: Path): AssetRepo {
        val delegate = UriRepoTransport(root.toUri(), logger)

        val transport = object : RepoTransport {
            override suspend fun getFile(path: String): InputStream? {
                if (path.split('/').any { it.startsWith('@') }) {
                    throw IOException("Simulated failure while fetching file $path")
                }

                return delegate.getFile(path)
            }
        }

        return AssetRepo("failing_files", transport, logger)
    }

    private fun service(
        vararg repos: AssetRepo,
        provides: Map<String, Any> = mapOf(),
        locks: List<AssetLock> = listOf(),
        exclude: List<String> = listOf(),
    ) = AssetService(
        repos = repos.toList(),
        logger = logger,
        provides = ProvidedVersions.of(provides),
        locks = VersionLocks(locks),
        exclusions = ListingExclusions(exclude),
    )

    private suspend fun AssetFetchResult.readText(): String {
        val success = assertInstanceOf(AssetFetchResult.Success::class.java, this)

        return withContext(Dispatchers.IO) {
            success.data.use { it.readAllBytes().decodeToString() }
        }
    }

    private fun AssetListingResult.listing(): ResolvedListing =
        assertInstanceOf(AssetListingResult.Success::class.java, this).listing

    /**
     * Simulates a repo that can't be accessed, e.g. due to network issues.
     */
    private class UnreachableRepoTransport : RepoTransport {
        override suspend fun getFile(path: String): InputStream {
            throw IOException("Simulated connection failure while fetching file $path")
        }

        override fun toString(): String = "UnreachableRepoTransport"
    }
}
