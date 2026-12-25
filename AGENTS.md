# Working on OtoHari

Before changing UI, read [DESIGN.md](DESIGN.md). Reuse its control roles, check both mobile platforms and update the shared examples with any new pattern. Run `node scripts/check-design.mjs` from `mobile/` for the theme and brand checks.

OtoHari is a native-only codebase (`mobile/android/` for Android & Android TV, `mobile/ios/` for iOS, iPadOS & tvOS). See [CONTRIBUTING.md](CONTRIBUTING.md) for repo layout, build/test commands and contribution guidelines, and [docs/RELEASE_METHODOLOGY.md](docs/RELEASE_METHODOLOGY.md) for release tracks and promotion gates.

When implementing a feature also available on DroppedNeedle, check the released API for its account scope, stable IDs and read/write semantics. Use the same server object for shared edits from mobile and web. Offer an explicit device or account choice where a device-only equivalent exists. Preserve existing local data and unsupported fields, rules, ordering and limits. Only enable a mapping the connected server can represent. Keep physical player layouts device-specific unless the listener opts into a supported shared setting. Cover changes made from both clients, older-server fallback and conflicting edits in the relevant tests.

Run the affected native tests and design/project checks before review. Installations and downloads rely on the existing platform application identifiers, Android package signature and updater asset names.

Keep signing material outside Git. Release tags, signing, publishing, or TestFlight uploads need explicit authorization. Stage files by name, use conventional commit subjects and describe the reason for the change in the commit body.
