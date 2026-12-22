import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import work.lclpnet.gaco.assetv2.AssetService;
import work.lclpnet.gaco.assetv2.AssetServiceFactory;
import work.lclpnet.gaco.assetv2.config.AssetRepoConfig;
import work.lclpnet.gaco.assetv2.config.AssetRepoConfigParser;
import work.lclpnet.gaco.assetv2.config.ConfigLoadResult;

void main() throws IOException {
    Logger logger = LoggerFactory.getLogger("example");

    InputStream input = getClass().getResourceAsStream("/example-asset-config.yml");

    if (input == null) {
        throw new IllegalStateException("example-asset-config.yml not found on classpath");
    }

    String yml;

    try (input) {
        yml = new String(input.readAllBytes(), StandardCharsets.UTF_8);
    }

    var parser = new AssetRepoConfigParser(logger);

    ConfigLoadResult res = parser.load(yml);

    AssetRepoConfig cfg = switch (res) {
        case ConfigLoadResult.Success success -> success.getConfig();
        case ConfigLoadResult.Failure failure ->
            throw new IllegalStateException("Unexpected config parse failure: " + failure.getError());
        default -> throw new IllegalStateException("Unexpected value: " + res);
    };

    var factory = new AssetServiceFactory(logger, AssetServiceFactory.getSharedCacheDir("example"));

    AssetService assetService = factory.create(cfg, Map.of("app_version", "1.1.0"));

    IO.println(assetService);
}
