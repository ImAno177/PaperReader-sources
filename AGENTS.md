# PaperReader source-extension instructions

Shared PaperReader rules live in the host repository. This file holds only the rules specific to
the source repository.

- Branch and commit naming: host [CONTRIBUTING.md](https://github.com/ImAno177/PaperReader/blob/main/CONTRIBUTING.md#development-workflow).
- Process isolation and the trust boundary for extension code: host
  [docs/EXTENSIONS.md](https://github.com/ImAno177/PaperReader/blob/main/docs/EXTENSIONS.md#trust-and-data-boundary).
- Safety rules: host
  [AGENTS.md](https://github.com/ImAno177/PaperReader/blob/main/AGENTS.md#safety-rules).
- Gate: the [local gate](CONTRIBUTING.md#local-gate), run on the pull request head before
  merging.

## Module rules

- Put each provider in its own `source-*` Android application module, except `source-common`, which
  is a library. A provider runs in its own package and UID, so its failures stay in its process.
- `samples/` holds the educational extensions. Keep them independent of `source-common`, so that an
  author can copy one module. Never add them to `SOURCES`, because that would publish them.
- `source-common` owns only Binder, caller verification, bounded HTTP transport, cancellation, and
  rate gating. Provider request construction and parsing stay in the provider module, so an
  upstream API change does not touch shared code.
- Depend only on PaperReader `:extension-api`, never on host `:logic` or `:app`. The source must
  stay a separately signed APK that talks to the host only through the public contract.
- Preserve cancellation, response-size limits, host signer verification, and separate-process
  services.

## Provider roles

- Design rule: Semantic Scholar is the preferred search engine. Crossref supplies exact-DOI metadata
  only and is never a fuzzy search provider. arXiv and Europe PMC are content sources that may also
  advertise discovery, so the host can use them as authoritative fallbacks.
- `SOURCES` in [`scripts/build_registry.py`](scripts/build_registry.py) is the single declaration of
  each provider's roles, capabilities, and identifier types. Change it first, then update the README
  table to match.

## Tests

- Add a deterministic fixture test for every parser or routing change. Live API calls are
  diagnostics, not CI assertions, because upstream data changes without a commit.
- `scripts/test_registry_contract.py` checks that each `SOURCES` entry matches its descriptor, that
  module names are unique, and that each display name appears in the README table and
  `THIRD_PARTY_NOTICES.md`. It checks that the samples match the contract and stay out of `SOURCES`.
  It also checks the signatures and schema of the tracked catalogs.
  It does not check that a catalog is current with `SOURCES`.

## Registry catalogs

- Only `release.yml` regenerates and signs the catalogs, and it publishes
  `registry/v2/index.signed.json`. Never edit a `*.signed.json` file by hand. The signing key is not
  in this repository, and a hand-edited payload fails signature verification.
- A catalog that lacks the newest sources is expected until the next release.

## Adding a source

Taken from the changes in #43, #45, #46, and #47:

1. Create `source-<name>/` with its build file, manifest, `PaperSourceService` subclass, parser,
   unit tests, and fixtures under `src/test/resources`.
2. Add the module to the `include(...)` line in `settings.gradle.kts`.
3. Add a `SOURCES` entry in `scripts/build_registry.py`.
4. Add a row to the README "Available sources" table and an acknowledgment in "Acknowledgments".
5. After a license and terms review of the provider, add its entry to `THIRD_PARTY_NOTICES.md`.

No `release.yml` edit is needed, because #44 publishes every module listed in `SOURCES`. No test
edit is needed, because the contract test derives its checks from `SOURCES`. The Semgrep job in
`android-ci.yml` does not scan `src/test/`, so fixtures need no secret-scanner allowlist.
