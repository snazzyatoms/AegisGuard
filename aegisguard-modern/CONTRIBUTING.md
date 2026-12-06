# Contributing to AegisGuard

Thank you for contributing to AegisGuard 1.4.5. This project is a Paper/Folia territory-protection plugin built with Maven and Java 21.

## Development requirements

- Java 21
- Maven 3.8 or later
- Git
- A Paper or Folia test server for gameplay verification

## Build and test

From the `aegisguard-modern` directory, run:

```bash
mvn clean verify
```

This compiles the plugin, runs the automated tests, and creates these artifacts in `releases/`:

- `AegisGuard-1.4.5.jar` — the server plugin
- `AegisGuard-1.4.5-api.jar` — the public developer API library, not a server plugin
- `AegisGuard-1.4.5-dev-api.jar` — a compatibility copy of the developer API, not a server plugin

Only the standard server JAR belongs in a Minecraft server's `plugins` directory.

## Testing changes

Run the full Maven verification suite before opening a pull request. For changes affecting protection, persistence, migrations, GUIs, or scheduling, also test on a copy of a real server data folder.

When a change touches Guest Pass expiry and revocation, Emergency Lockdown, Audit Ledger access, routes, or Alliance Access toggles, test with at least two player accounts. Test both Paper and Folia where the change touches movement, entities, scheduling, or world access.

## Contribution rules

- Preserve existing plot ownership, roles, rentals, markets, and progression unless a change is explicitly documented as a migration.
- Keep new gameplay behaviour opt-in or non-disruptive by default.
- Add or update tests for every behaviour change.
- Every bug fix ships with a behavioral regression test named after the issue (`issueNNNShortName`) that fails before the fix and passes after it.
- Write tests that exercise the code's behavior — `src/test` sources named `*ContractTest` that grep class source for strings are only for resource/config linting (lang parity, key coverage). Prefer pure JUnit against pure-rule classes; when Bukkit objects are unavoidable, mock them via Mockito and the `com.aegisguard.testkit` doubles (`TestPlugin.create()`, `FakeDataStore`, `ImmediateScheduler`, `FakeEconomy`) rather than pinning source text.
- Keep all language packs and GUI navigation in parity.
- Recurring `start*Task` methods on `AegisGuard` only wire and schedule classes in `com.aegisguard.tasks` — put collection, eviction, charging, and notification logic in the task class (or a service), never inline in the scheduled lambda. `ArchitectureRulesTest` enforces this.
- Use clear, focused commits and describe player-facing changes in the pull request.

## Reporting issues

Include the AegisGuard version, Java version, server software/version, relevant configuration, steps to reproduce, and the applicable server log excerpt. Do not post secrets, database credentials, or player private data.

## License

Contributions are provided under the repository's MIT License.
