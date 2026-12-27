![AegisGuard](listing/aegisguard-spigot-header-v2.png)

# AegisGuard 1.4.5

**Protect your world. Empower your players. Ascend.**

[![Version 1.4.5](https://img.shields.io/badge/Version-1.4.5-d9a441?style=for-the-badge)](https://github.com/snazzyatoms/AegisGuard/tree/1.4.5)
[![Minecraft 1.20+](https://img.shields.io/badge/Minecraft-1.20%2B-56a64b?style=for-the-badge)](https://github.com/snazzyatoms/AegisGuard)
[![Java 21+](https://img.shields.io/badge/Java-21%2B-e76f00?style=for-the-badge)](https://github.com/snazzyatoms/AegisGuard)
[![Folia Supported](https://img.shields.io/badge/Folia-Supported-2d7ff9?style=for-the-badge)](https://github.com/snazzyatoms/AegisGuard)
[![Discord](https://img.shields.io/badge/Discord-Join-5865F2?style=for-the-badge&logo=discord&logoColor=white)](https://discord.gg/nHwdhKzeKR)
[![GitHub](https://img.shields.io/badge/OPEN_SOURCE-GITHUB-24292f?style=for-the-badge&logo=github&logoColor=white)](https://github.com/snazzyatoms/AegisGuard)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow?style=for-the-badge)](LICENSE)

[Wiki](https://github.com/snazzyatoms/AegisGuard/wiki) ·
[Discord](https://discord.gg/nHwdhKzeKR) ·
[Issues](https://github.com/snazzyatoms/AegisGuard/issues) ·
[Releases](https://github.com/snazzyatoms/AegisGuard/releases)

---

## What AegisGuard Is

**AegisGuard** is a land-protection and living-territory plugin for Minecraft servers. Players claim land, lock it down, invite trusted members, grow the plot over time, and — when the server wants it — trade, rent, travel, host events, and run dungeons on that same land.

It is built for:

- **Survival, SMP, RPG, and network server owners** who need reliable claims plus optional economy, travel, and staff recovery tools
- **Players** who want a clear in-game path from first claim to a developed territory
- **Developers** who integrate through the public `AegisGuardAPI` service and documented Bukkit events

AegisGuard stands out because the same plugin can run as a **lightweight protection-only** install or as a **full RPG and economy suite**. Optional systems live on a `modules:` switchboard in `config.yml`. Claiming, plot protection, member roles, Settings, the guidebook, and Staff Tools stay available even when every optional module is off. The plugin runs on **Paper, Purpur, Spigot, and Folia** (`folia-supported: true`) with **Java 21+** and **Minecraft 1.20+**.

**1.4.5 — The Tempered Patch** is the current public release. Server owners install `AegisGuard-1.4.5.jar`. Developers compile against `AegisGuard-1.4.5-dev-api.jar`. Data from previous public lines **1.2.7**, **1.3.x**, and **1.4.0** remains valid through automatic schema migration to `config_schema: 1319`.

Build both artifacts from this repository with the Maven commands in [Building from Source](#building-from-source). Published jars for earlier public lines remain on [GitHub Releases](https://github.com/snazzyatoms/AegisGuard/releases).

---

## What's New in 1.4.5 — The Tempered Patch

1.4.0 connected the servers. **1.4.5** hardens that platform and adds the recovery and group tools that make claimed land feel owned.

| Area | What 1.4.5 adds or hardens over 1.4.0 |
|---|---|
| Self-backups | Plot owners snapshot their land with `/ag backup`, name restore points, and roll back themselves or through a staff restore queue |
| Built-in block restores | A native capture engine restores blocks, container contents, and sign text on Paper, Purpur, Spigot, and Folia with no extra plugins. WorldEdit/FAWE remain optional |
| Parties | `/ag party` forms open-ended groups with a live sidebar roster, rally points, tracker HUD, pings, and a head-icon radar map |
| Network radios | Plot, alliance, group, and party frequencies relay to members on other BungeeCord/Velocity backends when network sync is enabled |
| Arena polish | Live match HUD (wave, run clock, survivors) and owner-tunable reward pots, MVP share, and XP |
| Caravan polish | Bidirectional return dispatches, a shipment ledger in the caravan GUI, and per-route pricing and cargo caps |
| Schema | `config_schema` moves to **1319**. Missing keys merge automatically and the previous config is copied to a timestamped backup |
| Staff recovery | `/agadmin restores` reviews owner restore requests. `/agadmin setowner` reassigns a disputed claim. Privileged actions persist in `audit-log.yml` |

1.4.5 keeps the 1.4.0 platform: Travel Atlas, Teleport Beacons, instanced Arena Dungeons, trade caravans, Guardian Succession, plot and alliance radios, Hearth rooms, the ClaimBlocks exchange, sanctuary settings, and BungeeCord/Velocity network sync for shared discovery, rosters, beacons, and arenas. Previous public notes: [1.4.0](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.4.0), [1.3.5](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.3.5), [1.3.0](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.3.0).

---

## Feature Set

Optional systems default **on**, except **wilderness revert**, which ships **off** and is SQL-only. Menus hide disabled modules. Claiming and core protection stay available when optional modules are off.

### Land Protection and Claiming

| Feature | What it does |
|---|---|
| Plot claiming | Wand selection (`/ag wand` + `/ag claim`) or `/ag quickclaim [radius]`. `claims.min_radius` applies on both axes |
| Flags and wards | Per-plot protection for build, interact, containers, entities, vehicles, PvP, hoppers, liquids, teleports, storms, mob griefing, and interactables |
| Member roles | Trusted roles with scoped permissions. Flag editing requires the `MANAGE_FLAGS` role permission |
| Guest passes | Temporary visitor access that expires on its own (`modules.guest_passes`) |
| Lockdown | Owner or staff panic switch that freezes sensitive actions during griefing (`modules.lockdown`) |
| Alliance access | Opt-in cross-plot friend groups. Membership alone grants nothing; risky toggles default off (`modules.alliance_access`) |
| Zoning and sub-zones | Rentable rooms and named subplots inside a claim (`/ag zone`, `/ag subplot`) |
| Expansions | Frontier Expansion growth, admin-approved or instant, plus claim merge for aligned neighbors |
| Group plots | Shared ownership, treasury, and starter-size bonus (`/ag group`) |
| Wilderness revert | Restores aged wilderness block changes. **Off by default. SQL-only.** YAML storage is a no-op |

New plots are fully protected when created. Server zones use the Sentinel's Scepter (`/agadmin wand server` then `/agadmin claim`).

### Living Territory and Progression

| Feature | What it does |
|---|---|
| Plot leveling | `/ag level` opens Plot Ascension. Level 30 is the configured cap and opens Horizon progression |
| Ascension | Per-level rewards, optional utility disciplines (Stonewright, Verdant Keeper, Wayfinder), and level-30 flight |
| Horizons | Post-level-30 Expansion Horizons: Renown, named ranks, bound Sigils, and controlled growth |
| Guardian Succession | Named heirs, inactive-owner takeover, transfer cooldown, and staff rollback (`/ag heir`, `/ag succession`) |
| Hearth rooms | Safety toggle that scopes public chat to a 3D subplot or the rest of the plot. Simple Voice Chat turns those rooms into isolated voice groups |
| Cosmetics, titles, biomes | Plot borders and entry effects, entry/exit titles, and per-plot biome changes (`/ag biome`) |
| Starter kit | First-join wand and quickstart note for brand-new players |
| First-claim walkthrough | Two-page onboarding after the first claim. Replay with `/ag guide` |
| Realm profiles | Plot name, description, category, greeting, and noticeboard |

### Economy, Markets, and Trade

| Feature | What it does |
|---|---|
| Vault integration | Claim costs, fees, sales, upkeep, and optional beacon or route charges. Coffers and CoffersLegacy can connect directly |
| ClaimBlocks | Land currency earned from playtime, gifted with `/ag giftblocks`, and tracked in `/ag ledger` |
| ClaimBlock Exchange | `/ag blocks buy` and `/ag blocks sell` with rates, cooldowns, and sell locks |
| Local plot markets and stalls | Plot listings, local and global market views, and built-in TradeStalls |
| Rentals | Full-plot rental contracts with deposits, renewals, and `/ag settlements` payouts |
| Auctions | Public plot auctions with bidding (`/ag auction`) |
| Upkeep | Recurring plot taxes with grace periods. Gated by `modules.upkeep` |
| Trade caravans | Timed cargo between public beacon pads, insurance, escorts, road events, and **bidirectional return dispatches** |
| Settlements and refunds | Settlements inbox for rental, market, auction, and failed-payout returns |

Vault plus a supported economy provider is required for money-based features. Servers can run ClaimBlocks, Vault, or both.

### Travel, Social, and Events

| Feature | What it does |
|---|---|
| Travel Atlas | `/ag visit` and `/ag travel` open destinations, beacons, arrival rules, and caravans |
| Teleport Beacons | Linked pads on managed claims. `/ag arrival <classic\|beacon>` sets public listing landings |
| Routes | Staff-authored exploration routes with ordered checkpoints |
| Plot discovery | Public listings, categories, featured pins, likes, and favorites |
| Plot and alliance radios | `/ag chat`, `/ag chat alliance`, `/ag chat group`, `/ag chat party`, and staff chat |
| Gatherings / Open House | `/ag gathering` (alias `/ag openhouse`) hosts timed public events on managed plots |
| Parties | `/ag party` create, invite, rally, ping, map, hide, and track |
| Unstuck | `/ag stuck` escapes a player trapped in a claim |

Safe Travel looks for a clear landing before a warp. `/ag home` stays the personal plot spawn.

### Arenas, Dungeons, and Cross-Server Network

| Feature | What it does |
|---|---|
| Instanced Arena Dungeons | `/ag arena` browses, joins, spectates, and parties for PvE waves, boss finales, and opt-in PvP on bound plots |
| Arena HUDs | Live action-bar HUD during combat waves (`arena.hud`) plus configurable rewards (`arena.rewards`) |
| Network sync | On BungeeCord or Velocity, linked backends share discovery, radios, rosters, beacons, and player data through one MySQL/MariaDB database. No proxy-side jar is required |

**Arena and dungeon scope for server owners:** cross-world arenas, cross-world dungeons, and cross-server dungeons are not fully implemented yet. **Only main-world dungeons and arenas are currently supported.** Bind floors and spawns in the world named by `arena.main_world`, or in the first loaded world when that key is blank. `network.arenas.publish` defaults **off**.

Network features require `network.enabled: true`, a unique `network.server_name`, and shared MySQL/MariaDB storage. YAML and SQLite stay per-server.

### Administration, Safety, and Backups

| Feature | What it does |
|---|---|
| Self-backups | `/ag backup` creates owner restore points. Default cooldown 30 minutes, five restore points per plot, optional Vault cost. `self_backup.restore_mode` is `self` or `staff` |
| Staff recovery | `/agadmin snapshot`, `/agadmin restore`, and `/agadmin restores` for staff snapshots, previewed restores, and owner restore requests |
| Migration tools | `/agadmin migrate` imports GriefPrevention, GriefDefender, Lands, and PlotSquared claims, and converts YAML ↔ SQL plot storage |
| Upgrade confirm | `/agadmin transition` (aliases `upgrade`, `v130`, `v140`) reports schema and upgrade status |
| Diagnostics | `/agadmin doctor` and `/agadmin health` |
| Audit trails | Staff Audit Ledger (`/agadmin audit`) and persistent `plugins/AegisGuard/audit-log.yml` |
| Storage | YAML file storage, or SQL through HikariCP (`sqlite`, `mysql`, `mariadb`) |
| Schema migration | Automatic merge to `config_schema: 1319` with a timestamped backup of the previous config |
| Localization | **Nine** language packs: `old_english`, `modern_english`, `spanish_mx`, `spanish_ar`, `portuguese_br`, `french_fr`, `italian_it`, `german_de`, `polish_pl`. Console output stays plain English |

Staff snapshots always store claim data. Optional build copies use `snapshots.build_backup.engine`: `auto`, `native`, or `worldedit`. Self-service block copies stay off until `self_backup.block_copies` is true.

---

## Requirements and Compatibility

| Requirement | Support |
|---|---|
| Java | **21** or newer |
| Minecraft | **1.20** or newer (`api-version: "1.20"`) |
| Platforms | Paper, Purpur, Spigot, Folia, and compatible Bukkit forks |
| Folia | Native support (`folia-supported: true`) |
| Economy | Vault with a supported provider, or Coffers / CoffersLegacy |
| Networks | BungeeCord or Velocity with shared MySQL/MariaDB |
| Storage | `yml`, `sqlite`, `mysql`, or `mariadb`. Keep `storage.backend` and `storage.type` equal |

One artifact runs on every supported platform. The default Maven build compiles against the Paper API. `mvn -f aegisguard-modern/pom.xml -Pspigot-api compile` proves the same sources compile against the Spigot API. Paper-only listeners skip registration on pure Spigot.

### Optional soft dependencies

Every name below is listed in `plugin.yml` `softdepend`. AegisGuard stays fully functional when any of them is absent. Map, Discord, and protection-compat hooks stay **off** in `config.yml` until you enable them.

| Plugin | Role |
|---|---|
| Coffers, CoffersLegacy, Vault | Economy providers |
| PlaceholderAPI | Chat, scoreboard, and menu placeholders |
| CoreProtect | Logs backup restores and wilderness reverts when `hooks.coreprotect.enabled` is true |
| Dynmap, BlueMap, Pl3xMap, Squaremap | Claim outlines on web maps |
| WorldEdit, FastAsyncWorldEdit | Optional WorldEdit-engine build copies |
| WorldGuard, GriefPrevention, GriefDefender, Towny, Residence | Optional overlap compatibility when `hooks.protection_compat` is enabled |
| PlotSquared, Lands | Claim importers in the migration wizard |
| voicechat | Simple Voice Chat groups for Hearth rooms |
| ProtocolLib | Optional packet visuals |
| QuickShop, Shopkeepers, ChestShop, ExcellentShop | Local Market shop bridges |
| floodgate, Geyser-Spigot | Bedrock GUI click mapping (`gui.bedrock.detect`, default on) |

LuckPerms is a recommended permission manager. It is not a `softdepend` entry.

Test new Minecraft or server-software releases on a staging server before updating a public world.

---

## Quick Start

### Fresh install

1. Stop the Minecraft server.
2. Confirm the host is running **Java 21 or newer**.
3. Place `AegisGuard-1.4.5.jar` in the server's `plugins/` directory. Do **not** install `AegisGuard-1.4.5-dev-api.jar` as a server plugin.
4. Install Vault and an economy provider if money-based features are required.
5. Start the server. AegisGuard writes `plugins/AegisGuard/config.yml` and language files.
6. Review the `modules:` switchboard if you want a protection-only server. Optional modules default on except wilderness revert.
7. Confirm `/ag wand`, `/ag claim`, and `/ag menu` for a test player.

Do not use Bukkit's global `/reload` command. Use `/agadmin reload` for supported configuration and language reloads, and restart after changing integrations or storage settings.

Player first steps:

```text
/ag wand                     Get the Aegis Scepter
/ag claim                    Create a claim from the current selection
/ag quickclaim [radius]      Claim a square around you
/ag menu                     Open the territory dashboard
/ag guide                    Replay the first-claim walkthrough
```

The configuration guide shipped with the plugin is [`aegisguard-modern/CONFIGURATION.md`](aegisguard-modern/CONFIGURATION.md).

### Upgrading from 1.2.7, 1.3.x, or 1.4.0

1. Stop the server completely.
2. Confirm **Java 21+**.
3. Replace the previous AegisGuard jar with `AegisGuard-1.4.5.jar`.
4. Start the server. Config and language merge run on enable. Existing plots load as-is.
5. Confirm the upgrade with `/agadmin transition`.
6. Run `/agadmin doctor` only if something looks wrong.

Updating is a drop-in jar swap. Schema migration brings `config_schema` to **1319** and writes a timestamped backup of the previous config. A folder copy of `plugins/AegisGuard/` is recommended. Claims, language files, and YAML or SQL plot data stay in place.

After updating, `/ag backup` and `/ag party` are available when `modules.self_backup` and `modules.party` are on.

---

## Key Commands and Permissions

Player commands use `/ag` (aliases `/aegis`, `/guard`) and require `aegis.use`. Staff commands use `/agadmin` (aliases `/aegisadmin`, `/aga`) and require `aegis.admin.access`. Recommended bundles: `aegis.user` for players, `aegis.admin` for staff.

### Player commands

| Command | Permission | Purpose |
|---|---|---|
| `/ag wand` | `aegis.wand` | Receive the Aegis Scepter |
| `/ag claim` / `/ag quickclaim` | `aegis.claim` | Create a personal claim |
| `/ag menu` | `aegis.menu` | Open the territory dashboard |
| `/ag backup` | `aegis.backup` | Create, list, or restore owner restore points |
| `/ag party` | `aegis.party` | Form and manage a party |
| `/ag visit` / `/ag travel` | `aegis.use` | Open the Travel Atlas or Travel Hub |
| `/ag beacon` | `aegis.beacon` | Manage Teleport Beacon pads |
| `/ag caravan` | `aegis.use` | Dispatch and track trade caravans |
| `/ag gathering` | `aegis.gathering` | Host or browse Open House events |
| `/ag chat` | `aegis.chat` | Toggle plot Frequency |
| `/ag arena` | `aegis.arena.use` | Browse, join, and party for arena runs |
| `/ag blocks buy\|sell` | `aegis.claimblocks.buy` / `sell` | Trade ClaimBlocks through the exchange |
| `/ag market` / `/ag auction` / `/ag rent` | `aegis.use` / `aegis.rent` | Markets, auctions, and rentals |
| `/ag level` | `aegis.use` | Open Plot Ascension |
| `/ag stuck` | `aegis.use` | Escape a trap inside a claim |
| `/ag guide` | `aegis.use` | Replay the first-claim walkthrough |

`aegis.claimblocks.exchange`, `aegis.claimblocks.buy`, and `aegis.claimblocks.sell` default to **false** and must be granted when the exchange is enabled.

### Staff commands

| Command | Permission | Purpose |
|---|---|---|
| `/agadmin menu` | `aegis.admin` | Open the Staff Command Center |
| `/agadmin transition` | `aegis.admin` | Confirm upgrade status from 1.2.7, 1.3.x, or 1.4.0 |
| `/agadmin reload` | `aegis.admin.reload` | Reload configuration and language packs |
| `/agadmin doctor` / `/agadmin health` | `aegis.admin` / `aegis.admin.health` | Diagnostics and health checks |
| `/agadmin snapshot` / `/agadmin restore` | `aegis.admin.snapshot` / `aegis.admin.restore` | Staff recovery snapshots and restores |
| `/agadmin restores` | `aegis.admin.restorequeue` | Approve or deny owner restore requests |
| `/agadmin migrate` | `aegis.admin.migrate` | Claim import and YAML ↔ SQL storage migration |
| `/agadmin audit` | `aegis.admin.audit` | Open the Staff Audit Ledger |
| `/agadmin inspect` / `/agadmin plots` | `aegis.admin.inspect` / `aegis.admin.plots` | Inspect claims |
| `/agadmin setowner` | `aegis.admin.manage` | Reassign a disputed claim |
| `/agadmin network` | `aegis.admin.network` | View linked servers, find players, broadcast |

The full command and permission reference is on the [Wiki](https://github.com/snazzyatoms/AegisGuard/wiki) and in [`wiki/Permissions-and-Commands.md`](wiki/Permissions-and-Commands.md).

---

## Building from Source

Requirements: **Java 21** and Maven 3.8+.

```bash
mvn -f aegisguard-modern/pom.xml verify
mvn -f aegisguard-modern/pom.xml -Pspigot-api compile
```

`verify` compiles the plugin, runs the automated tests, and packages:

| Artifact | Purpose |
|---|---|
| `AegisGuard-1.4.5.jar` | Server plugin. Install this in `plugins/` |
| `AegisGuard-1.4.5-dev-api.jar` | Compile-time developer API. Keep it out of `plugins/` |

Packaged copies are also written under `releases/` after a successful package. See [`aegisguard-modern/DIRECT_RELEASES.md`](aegisguard-modern/DIRECT_RELEASES.md) and [`aegisguard-modern/CONTRIBUTING.md`](aegisguard-modern/CONTRIBUTING.md).

### Developer API

`AegisGuard-1.4.5-dev-api.jar` is a compile-time dependency. At runtime, resolve `AegisGuardAPI` from Bukkit's `ServicesManager`:

```java
RegisteredServiceProvider<AegisGuardAPI> provider =
        Bukkit.getServicesManager().getRegistration(AegisGuardAPI.class);

if (provider != null) {
    AegisGuardAPI api = provider.getProvider();
}
```

`AegisGuardProvider.get()` returns the same live instance. Public events and accessors live under `com.aegisguard.api`, including plot, ClaimBlock, economy, selection, and protection services, plus events such as `PlotClaimEvent`, `PlotRoleChangeEvent`, `PlotFlagChangeEvent`, and guest-pass grant/revoke events.

Add AegisGuard as a softdepend in the integrating plugin:

```yaml
softdepend: [AegisGuard]
```

A working example lives in [`examples/api-addon/`](examples/api-addon/). Full API notes: [`wiki/AegisGuard-API.md`](wiki/AegisGuard-API.md).

---

## Repository Layout

| Place | What it is |
|---|---|
| [`1.4.5`](https://github.com/snazzyatoms/AegisGuard/tree/1.4.5) | Current release line — AegisGuard 1.4.5, The Tempered Patch |
| [`V1.4.0`](https://github.com/snazzyatoms/AegisGuard/tree/V1.4.0) | Previous public line — [1.4.0](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.4.0) |
| [`V1.3.5`](https://github.com/snazzyatoms/AegisGuard/tree/V1.3.5) | Previous public line — [1.3.5](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.3.5) |
| [`V1.3.0`](https://github.com/snazzyatoms/AegisGuard/tree/V1.3.0) | Previous public line — [1.3.0](https://github.com/snazzyatoms/AegisGuard/releases/tag/1.3.0) |
| [`aegisguard-modern/`](aegisguard-modern/) | Plugin source (Maven, Java 21) |
| [`examples/api-addon/`](examples/api-addon/) | Example plugin that compiles against the public API |
| [`wiki/`](wiki/) | Pages to paste into the GitHub Wiki |
| [`listing/`](listing/) | Spigot/CurseForge listing art |
| [`media/`](media/) | Showcase media used by listing pages |
| [`LICENSE`](LICENSE) | MIT License |

---

## Support

- [Wiki](https://github.com/snazzyatoms/AegisGuard/wiki)
- [GitHub Issues](https://github.com/snazzyatoms/AegisGuard/issues)
- [Discord](https://discord.gg/nHwdhKzeKR)
- [GitHub Releases](https://github.com/snazzyatoms/AegisGuard/releases) for previous public jars

---

**Simple. Steadfast. Eternal.**  
Forged by Aegis Divine.
