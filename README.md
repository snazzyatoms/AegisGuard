<p align="center">
  <img width="100%" alt="AegisGuard" src="listing/aegisguard-spigot-header-v2.png" />
</p>

<h1 align="center">AegisGuard 1.4.5</h1>

<p align="center">
  <strong>Protect your world. Empower your players. Ascend.</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/In_development-1.4.5-e67e22?style=for-the-badge" alt="1.4.5 in development" />
  <img src="https://img.shields.io/badge/Minecraft-1.20%2B-56a64b?style=for-the-badge" alt="Minecraft 1.20 or newer" />
  <img src="https://img.shields.io/badge/Java-21%2B-e76f00?style=for-the-badge" alt="Java 21 or newer" />
  <img src="https://img.shields.io/badge/Folia-Supported-2d7ff9?style=for-the-badge" alt="Folia supported" />
  <a href="https://discord.gg/nHwdhKzeKR"><img src="https://img.shields.io/badge/Discord-Join-5865F2?style=for-the-badge&logo=discord&logoColor=white" alt="Join Discord" /></a>
  <a href="https://github.com/snazzyatoms/AegisGuard"><img src="https://img.shields.io/badge/OPEN_SOURCE-GITHUB-24292f?style=for-the-badge&logo=github&logoColor=white" alt="Open Source on GitHub" /></a>
</p>

<p align="center">
  <a href="https://github.com/snazzyatoms/AegisGuard/wiki">Wiki</a> &bull;
  <a href="https://discord.gg/nHwdhKzeKR">Discord</a> &bull;
  <a href="https://github.com/snazzyatoms/AegisGuard/issues">Issues</a> &bull;
  <a href="https://github.com/snazzyatoms/AegisGuard/releases">Releases</a>
</p>

---

## A Living Territory System

**AegisGuard** is a Minecraft land-protection plugin that turns claims into a living territory. Players secure land, develop plots, manage roles and rentals, run local markets, host events, and pursue long-term progression — while the territory lifecycle underneath stays alive on its own: upkeep, rentals, auctions, settlements, and deposits collect, expire, and refund themselves in the background. Staff get recovery snapshots, migration tools, diagnostics, world controls, and an audit trail for high-impact actions. **For developers, AegisGuard is a first-class Bukkit service** — `AegisGuardAPI` registers with the `ServicesManager` on enable, ships a complete dev-api JAR, and fires documented events for role, flag, and guest-pass changes.

It runs on **Paper, Purpur, Spigot, and Folia** with **Java 21+**. **1.4.0** is the current public release; this branch builds **1.4.5**. Existing `1.2.7` and `1.3.x` data and configuration remain valid through automatic schema migration.

> Downloads live on the [1.4.0 GitHub Release](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.4.0) page. This README describes the in-development 1.4.5 line — see [`UPCOMING.md`](aegisguard-modern/UPCOMING.md) for the full roadmap.

## Coming In 1.4.5 — The Tempered Patch

1.4.0 connected the servers. 1.4.5 hardened them. **The Tempered Patch** is a release-wide audit of everything that already shipped — every open issue on the tracker resolved, every previously-closed fix re-verified against the live code, and the follow-up defects that audit surfaced fixed the same week. **77 issues closed** in one pass.

**Money can't leak anymore.** Cross-server beacon fees refund end-to-end on every denied path, expired paid arrivals are claimed atomically (no double-refunds between backends), auction escrow survives settlement races *and* plot deletion, outbid refunds fall back to the Settlements inbox when a provider rejects them, claim limits are enforced at bid time *and* settlement, and `modules.upkeep` actually gates the recurring collector.

**Claims mean what they say.** Only owners — or elevated staff — can delete a plot. Roles cannot self-escalate, flag editing lives behind its own `MANAGE_FLAGS` permission, border rulings are scoped to the right plot, villagers/golems/allays/water mobs and chest-vehicles are protected, and ban auto-wipe runs on a legal thread on Paper and Folia.

**Merges are lossless.** Claim merges carry TradeStalls — listings, prices, and stock — onto the surviving plot, with full rollback if the merge fails.

**The network got protocol armor.** Atomic arrival handoffs, persistent event-bus cursors that resume exactly where a backend left off, protocol-versioned sync that degrades gracefully on mixed-version networks.

**Folia and Bedrock are first-class.** Auction operations that can't acquire their lock abort cleanly instead of mutating over a contested plot; every GUI action is reachable from a Bedrock client; and Master Key admin bypass now drops on disconnect — it can never survive into the next session.

**Accountability is airtight.** `/agadmin setowner` is a full dispute path — tenants settled, auctions refunded, ownership reassigned — and every privileged action persists to `audit-log.yml` across restarts.

**For the admin reading this:** drop in `AegisGuard-1.4.5.jar`, restart — config merges to schema `1319` automatically with a timestamped backup — and run `/agadmin transition` to confirm. Self-backups (`/ag backup`), parties, network sync, arena HUDs, and bidirectional caravans still land in this release on top of the hardening; the full story is in [`UPCOMING.md`](aegisguard-modern/UPCOMING.md).

1.4.5 builds on the 1.4.0 platform — the Travel Atlas, instanced Arena Dungeons on your own maps, trade caravans, Guardian Succession, plot and alliance radios, Hearth rooms, the ClaimBlocks exchange, sanctuary settings — and the flagship — one AegisGuard network spanning BungeeCord/Velocity proxies with shared discovery, rosters, beacons, and arenas. Full notes on the [1.4.0 release](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.4.0) and [Release Highlights](wiki/Release-Highlights.md) pages.

## Core Systems

| System | Capabilities |
|---|---|
| Protection | Claims, server zones, sub-zones, interactions, containers, entities, vehicles, hostile-mob controls, lockdown, hopper/liquid/teleport/storm/mob-griefing/interactables wards, potion and entity-placement filtering, and boundary enforcement |
| Progression | Plot Ascension, utility disciplines, Frontier Expansion, Expansion Horizons, Renown, and Sigils |
| Economy | ClaimBlocks with buy/sell exchange and ledger, Vault support, real-estate listings, auctions, local markets, TradeStalls, GiftBlocks, and rentals |
| Community | Roles, locked members, Guest Passes, Alliance Access, group plots, Realm Profiles, noticeboards, Safe Travel, Teleport Beacons, Travel Atlas, Guardian Succession, trade caravans, open-house gatherings, Aegis Frequency radios, Hearth text-chat rooms, and an optional Simple Voice Chat hook |
| Arenas | Optional party dungeons on bound server plots — PvE waves, boss finales, opt-in PvP, custom floors and schematics, staging hubs, matchmaking queues, sealed runs, and Folia-safe scheduling |
| Administration | Doctor tools, recovery snapshots, restoration, migration, Audit Ledger, `/agadmin health`, `/agadmin inspect`, grief-attempt alerts, staff seasons and flight skills, diagnostics, world controls, bypass tools, convert-to-server, and activity history |
| Modularity | `modules:` switchboard — optional systems default **on** except wilderness revert (**off**, SQL-only); menus hide disabled modules |
| Localization | Direct language picker across nine packs with synced Codex fallbacks; console output stays plain English |

## Compatibility

| Requirement | Support |
|---|---|
| Minecraft | `1.20+` |
| Java | `21+` |
| Platforms | Spigot, Paper, Purpur, Folia, and compatible Bukkit server forks |
| Server API | One artifact for every platform — the plugin compiles against the **Spigot API** (`mvn -Pspigot-api clean compile` proves it in CI) while Paper and Folia features are bound reflectively at runtime through `Compat`/`FoliaBridge`. Paper-only listeners (mob-boundary moves, TNT priming) skip registration on pure Spigot |
| Economy | Vault with a supported economy provider |
| Networks | BungeeCord or Velocity for cross-server travel, remote arenas, and broadcasts |
| Maps | Dynmap, BlueMap, and Pl3xMap integration paths |
| Extensions | PlaceholderAPI, the public `AegisGuardAPI` registered as a standard Bukkit service (`ServicesManager`) with a complete dev-api JAR, built-in plot build backups (WorldEdit/FAWE used when present), and an optional Simple Voice Chat hook for Hearth rooms |
| Upgrade path | From AegisGuard `1.2.7` or `1.3.x` with automatic config schema migration (`config_schema` → `1319`) |

Server implementations evolve independently. Test new Minecraft server releases in a staging environment before updating a public server.

## Installation

1. Stop the Minecraft server.
2. Confirm the host is running **Java 21 or newer**.
3. Place `AegisGuard-1.4.5.jar` in the server's `plugins` directory.
4. Install Vault and an economy provider if money-based features are required.
5. Start the server. On a JAR swap from 1.2.7 or 1.3.x, config and language merge run automatically and existing plots load as-is.
6. Review `plugins/AegisGuard/config.yml` and the files under `plugins/AegisGuard/lang/`.
7. Confirm status with `/agadmin transition` (aliases `upgrade`, `v130`, `v140`). A folder backup of `plugins/AegisGuard/` is recommended, not required to keep claims.
8. Run `/agadmin doctor` only if something looks wrong.

Do not use Bukkit's global `/reload` command. Use `/agadmin reload` for supported AegisGuard configuration and language reloads, and perform a full restart after changing integrations or storage settings.

## Quick Start

```text
/ag wand                     Get the Aegis Scepter
/ag claim                    Create a claim from the current selection
/ag quickclaim [radius]      Claim a square around you, no wand needed
/ag menu                     Open the territory dashboard
/ag travel                   Open the Travel Hub
/ag visit                    Open the Travel Atlas
/ag beacon                   Manage Teleport Beacons
/ag arena                    Browse, join, and party for arena runs
/ag caravan                  Dispatch and track trade caravans
/ag gathering                Host or browse open-house gatherings
/ag chat                     Toggle plot chat (alliance and group radios available)
/ag blocks buy|sell          Trade ClaimBlocks through the exchange
/ag guide                    Replay the first-claim walkthrough

/agadmin menu                Open the Staff Command Center
/agadmin transition          Confirm upgrade status from 1.2.7 or 1.3.x
/agadmin reload              Reload editable settings and languages
```

See the [Wiki](https://github.com/snazzyatoms/AegisGuard/wiki) for detailed commands, permissions, configuration, economy, migration, and player guides.

## Repository Layout

| Place | What it is |
|---|---|
| [`1.4.5`](https://github.com/snazzyatoms/AegisGuard/tree/1.4.5) | Next point release — The Tempered Patch, in development |
| [`V1.4.0`](https://github.com/snazzyatoms/AegisGuard/tree/V1.4.0) | Current release line — GitHub Release **1.4.0** |
| [`V1.3.5`](https://github.com/snazzyatoms/AegisGuard/tree/V1.3.5) | Previous public line — GitHub Release **1.3.5** |
| [`V1.3.0`](https://github.com/snazzyatoms/AegisGuard/tree/V1.3.0) | Earlier public 1.3.0 line |
| [`aegisguard-modern/`](aegisguard-modern/) | Plugin source (Maven, Java 21) |
| [`examples/api-addon/`](examples/api-addon/) | Example plugin that compiles against the public API |
| [`wiki/`](wiki/) | Pages to paste into the GitHub Wiki |
| [`listing/`](listing/) | Spigot/CurseForge listing art |
| [`media/`](media/) | Showcase GIFs hotlinked by the listing pages |
| [`aegisguard-modern/UPCOMING.md`](aegisguard-modern/UPCOMING.md) | Roadmap beyond the current line |

## For Developers

`AegisGuard-1.4.5-dev-api.jar` ships with each [release](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.4.0) as a compile-time dependency — it does not belong in a server's `plugins` folder. Public events and service accessors live under `com.aegisguard.api` with Javadocs.

---

<p align="center">
  <strong>Simple. Steadfast. Eternal.</strong><br />
  Forged by Aegis Divine.
</p>
