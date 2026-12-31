[![Android CI](https://github.com/ImAno177/PaperReader-sources/actions/workflows/android-ci.yml/badge.svg)](https://github.com/ImAno177/PaperReader-sources/actions/workflows/android-ci.yml)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

# PaperReader sources

Official source extensions for [PaperReader](https://github.com/ImAno177/PaperReader), plus sample source
and theme extensions to start your own.

Status: separate Android APKs over the versioned PaperReader extension API. The host app never loads
provider code into its own process.

## Table of contents

- [About the project](#about-the-project)
- [Built with](#built-with)
- [Available sources](#available-sources)
- [Extension samples](#extension-samples)
- [Getting started](#getting-started)
- [Usage](#usage)
- [Release and registry](#release-and-registry)
- [Roadmap](#roadmap)
- [Contributing](#contributing)
- [Security](#security)
- [License](#license)
- [Contact](#contact)
- [Acknowledgments](#acknowledgments)

## About the project

This repository owns the official provider implementations, their deterministic fixtures, release
APKs, and signed registry. Keeping providers separate lets them follow upstream API changes without
rebuilding the PaperReader host.

Each source runs in its own Android package and UID. Requests cross a bounded, cancellable AIDL
contract. The host owns identity, persistence, routing, trust, and UI; a source owns one upstream API,
its request policy, and its parser. The arXiv source also owns exact-version readable-HTML parsing and
sanitization; the host receives that document through bounded Binder chunks and fetches its validated
same-document assets on a separate lane.

## Built with

| Area | Technology |
| --- | --- |
| Android | Kotlin, min SDK 28, target SDK 36, Android SDK Platform 37.1 |
| Contract | `dev.paperreader:extension-api:0.2.0` over API 2 versioned AIDL |
| Shared transport | Bounded HTTP, rate gating, cancellation, and caller verification |
| Build | Gradle wrapper, Java and Kotlin target 17, JDK 21 in CI |
| Release | Signed APKs, Ed25519 registry, SHA-256 and exact byte-size checks |

## Available sources

| Source | Role | Current behavior |
| --- | --- | --- |
| Semantic Scholar | Search engine | Preferred free-text relevance search, citation observations, and references and citing papers, with bounded anonymous-quota cooldowns |
| Crossref | Metadata engine | Exact normalized DOI metadata enrichment only |
| arXiv | Content source | Phrase-aware discovery, metadata, exact identifier/version lookup, landing pages, PDF manifestations, and the opt-in readable_document capability |
| Europe PMC | Content source | Biomedical discovery, DOI/PMID/PMCID lookup, and licensed open-access manifestations |
| OpenAlex | Content source | DOI/PMID and OpenAlex ID lookup, first-page relevance search, and open-access PDF manifestations; runs without an API key on OpenAlex's shared keyless budget, and paging past the first page needs a free key (not yet supported) |
| dblp | Search engine | Computer science bibliography discovery and dblp key details; electronic-edition links are unlicensed manifestations |
| OpenReview | Content source | Free-text search over OpenReview articles, with the article's PDF link and license as the API returns them |
| INSPIRE-HEP | Content source | High-energy physics discovery, DOI and arXiv lookup, references and citing papers, and open full-text manifestations with the license the API returns |

The host can use arXiv and Europe PMC as authoritative discovery fallbacks when they advertise the
matching capability. Crossref is not a fuzzy search provider.

## Extension samples

[`samples/`](samples/) holds one source and one theme extension for authors to copy. They build and run
their tests with the official sources, so a host contract change breaks them in the same CI run. They
are not released and are not in the signed registry.

## Getting started

### Prerequisites

- A PaperReader checkout containing the `:extension-api` module
- JDK 21
- Android SDK Platform 37.1 and Build-Tools 36.1.0

Place the PaperReader checkout in a directory named `PaperReader` under this repository, or set
`PAPERREADER_SDK_PATH` to another absolute path. Run the local gate in
[`CONTRIBUTING.md`](CONTRIBUTING.md#local-gate).

For a local runtime install, also pass the 64-character SHA-256 certificate digest of the PaperReader
host through `PAPERREADER_HOST_SIGNER_SHA256`:

```powershell
.\gradlew.bat `
  "-PpaperReaderSdkPath=$env:PAPERREADER_SDK_PATH" `
  "-PpaperReaderHostSignerSha256=$env:PAPERREADER_HOST_SIGNER_SHA256" `
  assembleDebug
```

Each provider APK is written under that provider module's `build/outputs/apk/` directory. The
on-demand CI and release workflows use the same local build contract, but live provider calls are
not deterministic tests.

CI checks out the host SDK from the immutable `PAPERREADER_SDK_REF` repository variable. A manual
dispatch may supply a different full commit SHA. Source releases require the matching host SDK commit,
a successful host release workflow run for that commit, and a host APK whose certificate matches the
configured signer pin. Each release also runs the Android gate on the release commit before publishing.
CI runs on pushes to `main` and on demand (see [CONTRIBUTING.md](CONTRIBUTING.md#continuous-integration)).

The local host demo enables the arXiv readable-document capability with
`paperReaderDevSourceCapabilities=search,details,pdf_link,readable_document` and must use the same
debug signer digest for the host and source APK. The signed registry remains the release source of
truth and is not modified by this local-only configuration.

## Usage

Install compatible signed APKs from the [repository releases](https://github.com/ImAno177/PaperReader-sources/releases)
or build a local debug set for a matching PaperReader host signer. PaperReader discovers the
extensions through its trusted store, verifies their package, version, API range, signer, and
artifact digest, then asks Android to confirm installation or update.

If a provider is unavailable, the host keeps other provider results and exposes a source-specific
failure or retry action. Disabling a source excludes it from new discovery without deleting saved
records or their provenance.

For a readable-document request, the arXiv service resolves the exact version, sanitizes the HTML,
returns sections/warnings/asset references, and streams the UTF-8 body through
`IPaperReadableDocumentCallback`. The service caps the body at 4 MiB and each callback chunk at
384 KiB; the host independently validates hashes and materializes the referenced assets. No
arbitrary figure-count limit is used.

## Release and registry

New API 2 source releases publish the signed catalog at `registry/v2/index.signed.json`. The existing
`registry/index.signed.json` remains the API 1 catalog for older PaperReader hosts. Each envelope signs
the exact UTF-8 index bytes with Ed25519. Each installable entry binds the package, version code, host
API range, extension kind, APK URL, SHA-256, byte size, signer certificate, and provider capabilities.

Release APKs are signed only by GitHub Actions. Private APK and registry signing keys are never stored
in this repository. The registry tooling and the tracked public key are in [`scripts/`](scripts/) and
[`registry/`](registry/).

Release dispatches must still match current `main` before publishing; queued runs with stale catalogs
fail and must be redispatched. Catalog updates use a normal fast-forward push from that verified commit.
The API 2 channel is published and may lag the source modules in this repository until the next release.
For each release, build against a signed host prerelease, publish and verify this channel, then promote
the tested host according to its
[release order](https://github.com/ImAno177/PaperReader/blob/main/docs/TESTING.md#host-and-source-release-order).

## Roadmap

- Keep each provider aligned with its official upstream API and documented rate policy.
- Add an official provider only when the host contract, routing policy, and provenance rules support it.
- Keep release metadata reproducible and independently verifiable.

## Contributing

Keep a pull request focused on one upstream API or shared transport concern. Add deterministic local
fixtures for parser and routing changes, document identifier and rate-limit behavior, and run the
[local gate](CONTRIBUTING.md#local-gate).

Do not commit API keys, downloaded papers, live-response snapshots containing personal data, signing
keys, or keystore material. Read [`CONTRIBUTING.md`](CONTRIBUTING.md) and the host's
[extension guide](https://github.com/ImAno177/PaperReader/blob/main/docs/EXTENSIONS.md) before changing
the contract boundary.

## Security

Report vulnerabilities through the [PaperReader security policy](https://github.com/ImAno177/PaperReader/security/policy)
or the repository maintainers' private reporting channel. Do not publish exploit details in an issue.

The shared source service verifies the calling PaperReader package and signer on Binder entry points,
keeps network work bounded and cancellable, and never receives host database or filesystem paths.

## License

Licensed under the [Apache License 2.0](LICENSE). Provider APIs, paper records, and upstream content
remain subject to their own terms. See [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Contact

Use the [PaperReader-sources issue tracker](https://github.com/ImAno177/PaperReader-sources/issues) for
provider corrections, release questions, and focused contribution discussions.

## Acknowledgments

Provider behavior follows the official [Semantic Scholar](https://www.semanticscholar.org/product/api),
[Crossref](https://www.crossref.org/documentation/retrieve-metadata/rest-api/),
[arXiv](https://info.arxiv.org/help/api/user-manual.html),
[Europe PMC](https://europepmc.org/RestfulWebService), and
[OpenAlex](https://docs.openalex.org) APIs. The INSPIRE-HEP source uses the
[INSPIRE-HEP REST API](https://github.com/inspirehep/rest-api-doc). The OpenReview source uses the
[OpenReview API v2](https://docs.openreview.net/reference/api-v2). The dblp source uses the
[dblp search and record API](https://dblp.org/faq/How+to+use+the+dblp+search+API.html) on the dedicated
[api.dblp.org](https://blog.dblp.org/2026/12/16/introducing-our-new-dedicated-home-for-automated-api-access-to-dblp/)
server. Bibliographic metadata is provided by dblp under CC0 1.0; dblp is credited as its source.
