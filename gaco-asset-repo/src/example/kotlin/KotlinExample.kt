import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import work.lclpnet.gaco.assetv2.AssetFetchResult
import work.lclpnet.gaco.assetv2.AssetServiceFactory
import work.lclpnet.gaco.assetv2.config.AssetRepoConfigParser
import work.lclpnet.gaco.assetv2.config.ConfigLoadResult

// run from the project root: ./gradlew gaco-asset-repo:runJavaExample
fun main() {
    val logger = LoggerFactory.getLogger("example")

    val yml = object {}.javaClass.getResource("/example-asset-config.yml")
        ?.readText()
        ?: error("example-asset-config.yml not found on classpath")

    val parser = AssetRepoConfigParser(logger)

    val cfg = when (val res = parser.load(yml)) {
        is ConfigLoadResult.Success -> res.config
        is ConfigLoadResult.Failure -> error("Unexpected config parse failure: ${res.error}")
    }

    val factory = AssetServiceFactory(logger, cacheDir = AssetServiceFactory.getSharedCacheDir("example"))

    val assetService = factory.create(
        config = cfg,
        provides = mapOf(
            "app_version" to "1.1.0",
        ),
    )

    // make sure to close the assetService when done
    assetService.use {
        println(assetService)

        runBlocking {
            val data = when (val res = assetService.get("foo/bar", "test.txt")) {
                is AssetFetchResult.Success -> res.data.use {
                    it.readAllBytes().decodeToString()
                }

                else -> error("Unexpected asset get error: $res")
            }

            print(data)
        }
    }
}
