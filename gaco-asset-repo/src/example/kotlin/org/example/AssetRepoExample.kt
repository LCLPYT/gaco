package org.example

import org.slf4j.LoggerFactory
import work.lclpnet.gaco.assetv2.AssetRepo
import work.lclpnet.gaco.assetv2.AssetService
import work.lclpnet.gaco.assetv2.AssetServiceFactory
import work.lclpnet.gaco.assetv2.UriRepoTransport
import work.lclpnet.gaco.assetv2.cache.RepoCache
import work.lclpnet.gaco.assetv2.config.AssetRepoConfigParser
import work.lclpnet.gaco.assetv2.config.ConfigLoadResult
import java.nio.file.Path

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

    println(assetService)
}
