package work.lclpnet.gaco.asset.internal.format

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration

/** Parses files of the repository format. Lenient, so that newer repositories can add properties. */
internal val RepoYaml = Yaml(configuration = YamlConfiguration(strictMode = false))
