# Asset Repository
The asset repository API solves the problem of providing arbitrary asset files to games in a dynamic way.

**Example**: A game may have multiple maps to play on. 
These maps can be described as assets.
The asset repository acts as a provider and registry of those assets.

## Specification

- each asset repository is just a file tree and must be fully addressable by a plain HTTP index server
- directory listing is not supported, only downloading specific file paths is
- asset repositories contain "assets" as top-level items
- assets are identified by a unique path (e.g. maps/my_game/my_map)
- assets have versions (e.g. simple incrementing int)
- the content of a version of an asset is an arbitrary file tree
- assets versions are listed inside a special `asset.yml` file inside the asset dir
- asset versions can have arbitrary dependency constraints (dependency state providable by the consumer, e.g. app data version / save level data format)
- a special "listing" asset exists, which collects a bunch of assets by their path (the listing is a normal asset itself, also versioned)
- asset repo consumer api provides a way to merge listings from all configured repos (fetch listing asset from every repo, create combined list, dedup by asset path)
- asset repo api provides a way to fetch an asset by path, returning the best matching asset version among all repos (see version matching below) -> Output as blob (stream of the file content)
- the resolved asset version is reported as a descriptor (asset path, version, repository id). Consumers can resolve a descriptor without fetching a file, and fetch further files of exactly that version from that repository by descriptor. Fetching by descriptor skips version resolution: locks and `depends` constraints are not applied, and there is no fallback to other repositories
- clients using the asset repo api can use a shared config to define which repositories to access, version locks for specific assets, asset exclusions from listings and additional provided versions for dependency constraints
- asset cache needs to work per repository, instead of per asset because list assets
- version resolution is dynamic and fully handled by the consumer, the asset repository only describes which assets and which versions are available
- to differentiate an asset version directory from a regular asset, asset version directories start with the reserved '@' character
- asset.yml and index.yml are reserved names, which may not be used in asset paths
- version matching: if multiple asset versions match all constraints, the one with the highest version number wins. If both have the same version number, the repository defined first wins
- an asset version must have identical content in every repository that provides it. Listing assets are an exception: each repository maintains its own listing versions

## Example
The following tree describes an asset repository that stores maps for a game called "Spleef".

```mermaid
treeView-beta
maps/
    spleef/             ## listing asset: spleef maps
        arena/          ## map asset
            @1/         ## asset version, arbitrary content
                map.json
                world.tar.xz
            @2/
                map.json
                world.tar.xz
            asset.yml  ## asset version list for "arena"
        snow_valley/    ## map asset
            @1/
                map.json
                world.tar.xz
            asset.yml  ## asset version list for "snow_valley"
        @1/             ## spleef map listing, version 1
            index.yml
        @2/
            index.yml
        asset.yml      ## spleef maps version list
```

There are three assets within this example repo:
1. `maps/spleef` the listing asset describing which maps are available for spleef
2. `maps/spleef/arena` a map called "Arena"
3. `maps/spleef/snow_valley` another map called "Snow Valley"

There are two versions of the "Arena" map and the listing asset.
Asset content can be multiple files, such as `map.yml` + the world save for maps.

The first version of the listing asset may for example only refer to `{maps/spleef/arena}`, while the second version refers to `{maps/spleef/arena, maps/spleef/snow_valley}`.
Note that listings don't include the versions of the referred assets.
Version resolution is dynamic and always done by the consumer, since whether the asset dependencies are fulfilled is also dependent on the consumer.

### Minimal asset.yml
```yml
# maps/spleef/asset.yml
versions: 
  - id: 1
  - id: 2
```
This registers versions 1 and 2 of asset `maps/spleef`.
Versions can be semver strings or integers.

### Version constraints in asset.yml
Most of the time, you'll probably want to impose restrictions on asset versions.
Besides its `id`, each version entry can define additional properties, such as `depends`:

```yml
# maps/spleef/asset.yml
versions:
  - id: 1
    depends:
      minecraft: ">=26.1"
  - id: 2
    depends:
      minecraft: ">=26.3"
```

If the consumer is on Minecraft 26.1 or 26.2, requesting asset `maps/spleef` will return version 1.
In Minecraft 26.3 and later, it will return version 2 (maybe version 2 uses some feature that is only available from 26.3 onwards).
Consumers on Minecraft versions before 26.1 will receive an error if they request it.

## Minimal index.yml
Listing assets require `index.yml`:

```yml
# maps/spleef/@2/index.yml
items:
  - asset: maps/spleef/arena
  - asset: maps/spleef/snow_valley
```

## Properties in index.yml
You can define custom properties for assets in collections.
This can be useful if you have a lot of assets in a list and don't want fetch each individual one to read information from it.
For example, games could read a custom name property for maps, in order to display them in a map list or similar:

```yml
# maps/spleef/@2/index.yml
items:
  - asset: maps/spleef/arena
    properties:
      icon: minecraft:spruce_planks
      authors: ["@person.lclp"]
      name:
        en: Arena
        de: Spleef-Arena

  - asset: maps/spleef/snow_valley
    properties:
      icon: minecraft:snow_block
      authors: 
        - "@person.bops"
        - "@person.lclp"
      name:
        en: Snow Valley
        de: Schneetal
```

## Client Config
Some kind of client config should exist for the end-consumer app in order to determine how the asset repository is being used.
While this can technically also be hardcoded, consumer apps are encouraged to use the provided shared config and factory.

### Example repository config YAML
```yml
# config/<app>/assets.yml
version: 1
repositories:
  - id: release
    uri: https://assets.lclpnet.work/v1/assets/release/
  - id: private
    uri: https://assets.lclpnet.work/v1/assets/private/
    auth:
      type: header
      header: Authorization   # default when type=header
      value: Bearer ${env:PRIVATE_REPO_AUTH_TOKEN}
  - id: internal_repo
    uri: https://10.153.1.1/assets/
    auth:
      type: basic
      user: user
      password: ${file:/run/secrets/internal_repo}
    cache: false              # default: true
  - id: local
    uri: assets/dev           # local path, resolved against the working directory
    enabled: false            # default: true
```

Each repository needs at least an `id` and a `uri` attribute.
The id is used for repository version pins and for cache storage, if applicable.

Uri values can either be a URI or a local file path.
Please note that the trailing slash at the end of the source is implicit; the loader will add it automatically if it's missing.

The order in which repositories are defined determines the priority in case multiple repositories have the same artifacts.
First = highest priority.

### Version locks
Locks pin an asset to an exact version:

```yml
locks:
  - asset: maps/spleef/arena   # applies to all repositories
    version: 2
  - asset: maps/spleef         # pins the listing of internal_repo only
    version: 5
    repo: internal_repo
```

- Without `repo`, a lock applies to all repositories.
- With `repo`, a lock applies only to that repository.
  This is mainly useful for listings, because listing versions differ between repositories.
- If an asset has both kinds of locks, the lock with `repo` wins for that repository.
- Each asset may have at most one lock without `repo` and one lock per repository. Duplicates are a config error.
- Locks whose `repo` doesn't name an active repository are ignored with a warning.
- Lock versions are compared using the asset's versioning scheme, e.g. `02` equals `2`.
- Listing locks should always set `repo`.
  Repositories without a lock resolve their listing as usual.
- If the locked version doesn't exist or doesn't satisfy its `depends` constraints, requesting the asset fails.
  There is no fallback to another version.
  Other repositories that provide the locked version can still serve it (version matching rules apply).
- For listings, a repository whose locked listing version is unavailable is skipped with a warning.
  Listings from the other repositories are still merged.

### Provided versions
The consumer app builds a set of key->version pairs from its environment (e.g. `minecraft: 26.3`, the app data version, the save format version).
These pairs are passed to the version constraint matcher to check `depends` constraints.

The client config can add more pairs or override the ones the app provides:

```yml
provides:
  minecraft: "26.3"       # overrides the version the app detected
  map_format: 4           # adds a key the app doesn't provide
```

- Config pairs are merged into the app-defined pairs. On a key conflict, the config value wins.
- Values are versions, either semver strings or integers, just like version ids in `asset.yml`.
  Quote values that look like decimal numbers, since YAML would otherwise parse `26.10` as the float `26.1`.
- Values may use [placeholders](#placeholders), e.g. `${env:MAP_FORMAT:-4}`.
- The merged pairs apply to all repositories and to every asset request, including listings and locked versions.

### Listing exclusions
Exclusions hide assets from merged listings:

```yml
exclude:
  - maps/spleef/arena        # exact asset path
  - maps/spleef/test_*       # * matches within one path segment
  - maps/experimental/**     # ** matches any number of segments
```

- `**` must be a whole path segment. As the last segment, it matches at least one segment:
  `maps/experimental/**` hides `maps/experimental/a`, but not `maps/experimental` itself.
- Leading and trailing slashes are ignored.

Excluded assets can still be fetched directly by their path.

### Placeholders
Scalar values in the client config (not map keys) can use placeholders in the form `${prefix:name}`.
The syntax follows the conventions of Apache Commons Text `StringSubstitutor`:

| Placeholder             | Resolves to                                                    |
|-------------------------|----------------------------------------------------------------|
| `${env:NAME}`           | the value of the environment variable `NAME`                   |
| `${file:/path/to/file}` | the content of the file, read as UTF-8                         |
| `${env:NAME:-fallback}` | the value of `NAME`, or `fallback` if it is unset              |
| `${env:NAME:-}`         | the value of `NAME`, or an empty string if it is unset         |
| `$${...}`               | the literal text `${...}` (escape)                             |

```yml
value: Bearer ${env:PRIVATE_REPO_AUTH_TOKEN}
password: ${file:/run/secrets/internal_repo}
```

Rules:
- Only the `env` and `file` prefixes are supported. Any other prefix, or a placeholder without a prefix, is an error.
- If a placeholder without a default cannot be resolved (unset env variable, unreadable file), the repo is skipped with an error.
  Outside of `repositories`, an unresolvable placeholder fails loading the whole config.
- For file placeholders, the one final newline is removed if there is one.
  Relative files are resolved against the program's working directory.
- Placeholders are substituted in the parsed YAML values.
- Substitution is a single pass: resolved values are inserted as-is and never expanded again, and placeholders cannot be nested.
- Placeholders are only resolved in the local client config, never in data fetched from a repository (`asset.yml`, `index.yml`, properties, ...).

#### Implementation notes
Use `StringSubstitutor` with an interpolator limited to the two supported lookups:

```java
StringLookup lookup = StringLookupFactory.INSTANCE.interpolatorStringLookup(
        Map.of("env", envLookup, "file", fileLookup), null, false);

StringSubstitutor substitutor = new StringSubstitutor(lookup)
        .setEnableUndefinedVariableException(true)
        .setEnableSubstitutionInVariables(false)
        .setDisableSubstitutionInValues(true);
```

Never use `StringSubstitutor.createInterpolator()` or the default lookups.
Open-ended lookups such as `script`, `dns` or `url` were the cause of CVE-2022-42889 ("Text4Shell").
`fileLookup` should be a custom `StringLookup`, because Commons Text's built-in file lookup expects `${file:UTF-8:path}` and does not strip the final newline.

## Credentials
Secrets like auth header values are only sent to the origin; they are dropped on redirect to another site for HTTP sources.

Credentials should also never appear in log messages or `toString()` impl.

## Repository auth
Repository authentication is configurable on a per-repository basis.

Supported methods include:
- HTTP basic auth
- HTTP header (e.g. Authorization)

If a repository is accessed via plain HTTP **AND** also has auth configured, it will be rejected (auth only for https).
The following addresses are exempt from this:
- `localhost`
- `127.0.0.1`
- `::1`

Auth tokens can be configured in the [client config](#client-config) and may use [placeholders](#placeholders) like `${env:SECRET_ENV_VAR}` or `${file:/path/to/secret}`.

## Caching
Assets may be cached locally. 
This is useful to prevent re-fetches from remote repos.

Individual artifact versions are quasi immutable, so the actual files belonging to an asset version can be cached indefinitely.

The artifact version list files `asset.yml` are mutable, so they should be cached for short durations, e.g. TTL of 1h.

Repositories accessed via HTTP can optionally add Cache-Control HTTP headers in order to control the TTL and caching strategy.
Clients are free to utilize or ignore these headers.
See RFC 9111.

Local repositories, i.e. with a `file://` or local file path source, should not be cached.

### Implementation recommendation
Store asset files of versioned files indefinitely.
Each repo needs an individual local cache, because of listing files (each repo may have its own version).
For asset.yml manifest files, store a sidecar file that tracks: fetchedAt, etag, lastModified, maxAge.
If an asset.yml has expired according to sidecar metadata, send GET with If-None-Match / If-Modified-Since headers.

- 304: reset fetchedAt and serve the cached copy
- 200: replace the file and its sidecar
- 404: drop the cache entry and return null
- Network error or 5xx: serve the stale copy (offline mode)

This requires no specifics from the file server, though the file server should ideally support If-Modified-Since and send date and lastmodified headers.

Optionally, if the server supports it, default cache settings can be set:
- Version paths: Cache-Control: public, max-age=31536000, immutable (or private for private repos)
- asset.yml: Cache-Control: max-age=3600 (or no-cache), including a content-hash ETag