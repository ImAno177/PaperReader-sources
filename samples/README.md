# Extension samples

Educational API 2 extensions that you can copy to start your own source or theme. They are separate
from the official sources: the release workflow does not sign them, publish them, or list them in the
signed registry.

| Module | Package | Shows |
| --- | --- | --- |
| [`:samples:source`](source) | `dev.paperreader.extensions.sample.source` | Exact DOI lookup through the [Crossref REST API](https://www.crossref.org/documentation/retrieve-metadata/rest-api/), without the shared `source-common` module |
| [`:samples:theme`](theme) | `dev.paperreader.extensions.sample.theme` | Light and dark palettes, typography, shape tokens, and the complete semantic icon set |

The source sample advertises search and details only. Its readable-document and citation-graph methods
return `UNAVAILABLE`. The theme sample is declarative: the host validates and renders every value, and
the extension supplies no executable UI code.

## Build

Set up the prerequisites in the [root README](../README.md#getting-started), then run:

```powershell
.\gradlew.bat "-PpaperReaderSdkPath=$env:PAPERREADER_SDK_PATH" `
  :samples:source:testDebugUnitTest :samples:source:lintDebug :samples:source:assembleDebug `
  :samples:theme:testDebugUnitTest :samples:theme:lintDebug :samples:theme:assembleDebug
```

The APKs are in `samples/source/build/outputs/apk/debug/` and `samples/theme/build/outputs/apk/debug/`.
The unit tests use local fixtures and never call a live API. They also check that the theme has one
valid path for every host icon, and that its text colors keep a 4.5:1 contrast ratio.

## Test with a local host

Add `-PpaperReaderHostSignerSha256=<host certificate SHA-256>` to the build. Without it, a sample
deliberately rejects every host call. The host must also trust the sample's package, service, API
version, version code, and certificate. See
[local host development](https://github.com/ImAno177/PaperReader/blob/main/docs/EXTENSIONS.md#local-host-development).

For the source, search for an exact DOI. For the theme, check light mode, dark mode, and every icon.

## Start your own extension

1. Copy `source/` or `theme/` as the application module of a new Gradle project. Declare the plugin
   versions from this repository's [`build.gradle.kts`](../build.gradle.kts) and the `includeBuild`
   from [`settings.gradle.kts`](../settings.gradle.kts).
2. Change `namespace`, `applicationId`, the Kotlin package, the manifest label, and the descriptor's
   package, ID, and display name.
3. Publish through your own [signed store](https://github.com/ImAno177/PaperReader/blob/main/docs/EXTENSIONS.md#signed-stores).
   A new official source follows [`AGENTS.md`](../AGENTS.md#adding-a-source) instead.

## Boundary and licenses

An extension runs in its own Android package and UID. It never receives the host database,
private-storage paths, or credentials.

The code is licensed under the [Apache License 2.0](../LICENSE). The theme icons come from
[Tabler Icons 3.46.0](https://tabler.io/icons), under the [MIT license](theme/Tabler-Icons-MIT.txt).
