# AegisGuard 1.4.5 Configuration Guide

This guide is meant to help server owners set up AegisGuard quickly without having to guess which settings matter first. Players looking for gameplay help should start with the wiki's [Player Handbook](../wiki/Player-Handbook.md); the full install flow is in [Installation](../wiki/Installation.md).

## Start Here

Review these sections in order:

1. `localization`
   Choose your default language and fallback language.
   Shipped packs: `old_english`, `modern_english`, `spanish_mx`, `spanish_ar`,
   `portuguese_br`, `french_fr`, `italian_it`, `german_de`, `polish_pl`.
   Schema migration adds any newly shipped IDs to `available_languages` without
   removing owner customizations.
2. `hooks`
   All hooks are **off by default**. Enable only the integrations you actually use.
3. `storage`
   Keep `yml` for smaller servers. Move to `sqlite`, `mysql`, or `mariadb` later if needed.
   Keep `storage.backend` and `storage.type` equal. Plot data only; satellite files stay YAML.
4. `economy`
   Decide whether plots use Vault, ClaimBlocks, or both.
5. `claims`
   Set your personal claim limits, max size, and world-specific rules.
6. `protections`
   Choose what is protected by default in every newly created plot.
7. `group_plots`
   Configure shared plots, treasury behavior, and starter group claim sizing.
8. `upkeep`
   Enable this only if you want recurring claim taxes.
9. `full_plot_renting`
   Set contract terms, deposits, reminders, and cancellation policy.
10. `plot_discovery`
   Choose whether public plot browsing is enabled and which categories owners can use.
11. `territory_activity`
   Set the durable history limit and decide whether ordinary visits should be logged.
12. `audit`
   Configure staff-only Audit Ledger retention and console logging.
13. `guest_passes`
   Set the Guest Pass duration limits and per-plot safety cap.
14. `lockdown`
   Choose which sensitive actions Emergency Lockdown may temporarily restrict.
15. `realm_profiles`
   Configure plot profiles and noticeboard limits.
16. `first_claim_walkthrough`
   Enable or disable the optional, replayable first-claim guide.
17. `routes`
   Configure staff-authored routes, checkpoints, rewards, and optional teleporting.
18. `alliance_access`
   Configure player alliance capacity; per-plot alliance permissions remain off until an owner enables them.
19. `arena`
   Optional cooperative PvE dungeon module (`arena.enabled` is on by default; set false to disable).
   Supports Paper and Folia via an internal `ArenaScheduler` (entity/region/global/async).
   On Folia, Arena refuses to enable if required schedulers are missing (`/ag arena diag` shows the path).
20. `self_backup`
   Owner restore points from `/ag backup`. Also gated by `modules.self_backup`.
21. `party`
   Open-ended groups from `/ag party`, including the sidebar roster. Also gated by `modules.party`.

## Recommended Profiles

### Small survival server

Use these ideas if your server is new, private, or lightly staffed:

- `storage.type: "yml"` (and matching `storage.backend`)
- `claim_blocks.exchange.profile: safe_small`
- `expansions.approval_mode: QUEUE`
- `upkeep.enabled: false`
- `group_plots.enabled: true`
- Leave map/Discord/protection hooks disabled unless you need them

Why:
This keeps the server easy to manage and lowers the chance of economy abuse.

### Medium community server

Use these ideas for a public SMP with active moderators:

- `storage.type: "yml"` is still fine unless your data becomes very large
- `claim_blocks.exchange.profile: balanced_mid`
- `expansions.approval_mode: QUEUE`
- `group_plots.notifications.enabled: true`
- `titles.claim_enter_exit.mode: PER_PLAYER`
- `upkeep.enabled: true` only if you want land pressure and plot turnover

Why:
This keeps player freedom high while still giving staff control over risky changes.

### Large network or busy economy server

Use these ideas when claims, trading, and staff activity are heavy:

- Move away from `yml` storage when your dataset grows (`sqlite`/`mysql`/`mariadb`)
- `claim_blocks.exchange.profile: fast_large`
- Enable only the protection-compat plugins you actually run
- Leave unused map hooks disabled
- Keep `snapshots.enabled: true` (claim-data snapshots only; full world-block plot backup is planned later)
- Keep `expansions.audit.enabled: true`
- Keep `territory_activity.enabled: true`
- Run `/agadmin doctor scan` after migrations or large administrative changes
- Leave `wilderness_revert` **off** unless you want it **and** storage is SQL (YAML is a no-op; SQL being on does not auto-enable it)

Why:
Large servers benefit most from auditability, tuned exchange limits, and fewer unnecessary hooks.

## Most Important Sections

### `economy`

This controls how claims and upgrades are paid for.

- `use_vault`: legacy master switch
- `vault.enabled`: newer Vault toggle
- `vault.fallback_to_blocks`: lets systems fall back to ClaimBlocks if Vault is unavailable
- `fair_pricing.enabled`: strongly recommended so large first claims are not underpriced

### `claims`

This is your main land-claim behavior section.

- `max_claims_per_player`: total personal plot count
- `min_radius` and `max_radius`: claim size limits
- `max_area`: upper claim area cap
- `per_world`: lets you disable or tighten claiming in specific worlds

### `claim_blocks`

This section controls progression and exchange.

- `starting_blocks`: first balance for new players
- `earn.playtime`: passive rewards
- `earn.player_opt_out_allowed`: lets players disable passive earnings
- `exchange.profile`: best place to tune the buy and sell system quickly
- `gift.enabled` / `gift.permission` (`aegis.claimblocks.gift`) / `gift.daily_limit` / `gift.max_amount`: player-to-player ClaimBlocks gifts via `/ag giftblocks` or the Gift GUI

### `group_plots`

This controls shared plots and group treasury behavior.

- `invite_max_distance`: keeps invites local and harder to abuse
- `min_members_to_claim`: minimum group size before claiming
- `starter.base_area`: free starter group claim size
- `starter.member_age_minutes`: anti-abuse delay before members count toward free size
- `starter.removal_lock_minutes`: stops instant kick abuse after using starter sizing

### `protections`

These are the defaults for brand new plots.

- `pvp_protection`
- `container_protection`
- `entities_protection`
- `farm_protection`
- `tnt-damage`
- `fire-spread`
- `piston-use`

If you want a more survival-friendly setup, leave most of these enabled.

### `staff_access`

This is where you define elevated server-plot management permissions.

- `global_manage_permissions`
- `server_zone_manage_permissions` — required to manage **server zones** (Flags / Roles / `/agadmin manage`). Blanket `isAdmin` is not enough by itself; give staff `aegis.serverzone.manage` (included under `aegis.admin`) or `aegis.staff.co_owner`. Trusted operators (`admin.trust_operators`) and emergency bypass still work.
- `market_plot_manage_permissions`

**Create and convert stewardship:** Wand-claiming a server zone or converting a personal plot to a server zone grants the acting staffer the **Steward** plot role, sends a localized “Steward access granted” message, and opens Claim Settings when `admin.wand.open_settings_after_claim` is true. Convert always clears the previous owner, friends, roles, and Guest Passes first.

**Sell-to-server (recommended workflow):** A player lists their plot for sale on the market. Staff buy it (or otherwise acquire ownership), then use Convert → Server Plot. The shared stewardship pipeline then grants Steward to the converting staffer. A dedicated “buy for government” button is not required for this flow.

Use this if you want admins or delegated staff to manage server plots without relying on bypass mode.

### `full_plot_renting`

This controls Rental Contracts 2.0.

- `duration_days`: default term used when an owner omits a term
- `maximum_duration_days`: longest owner-selectable contract term
- `reminder_hours`: when the renter receives an expiry reminder
- `maximum_deposit`: hard safety cap for refundable deposits
- `allow_owner_early_cancel`: whether owners may end active contracts before expiry
- `max_active_rentals_per_player`: renter-side anti-abuse limit

Owners list a plot with `/ag rent <price> [days] [deposit]`. Players confirm rent charges in a GUI before Vault withdraws funds. Contract participants use **My Rentals** (menu or `/ag rental status`), renew/extend/leave from there, or `/ag rental renew` / `/ag rental cancel` (both open confirm GUIs). Landlords use **My Tenants** from Local Market.

- `auto_renew.enabled`: allows renters to opt into Vault auto-renew at expiry (default on; per-contract toggle still required)

### `plot_discovery`

- `enabled`: enables `/ag discover` and the public discovery menu
- `max_results`: caps the candidate set used to build the menu
- `categories`: owner-selectable discovery categories

Owners can use `/ag discover category <name>` and `/ag discover visibility <on|off>`. Players can use `/ag favorite` or `/ag discover favorites`. Staff may feature or hide the current plot with `/agadmin discover <feature|unfeature|show|hide>`.

### `territory_activity`

- `enabled`: records durable territory lifecycle and marketplace events
- `max_entries`: global retention cap; the oldest entries are removed first
- `log_visits`: includes ordinary discovery/travel visits when enabled

Owners and authorized members use `/ag activity`. Staff use `/agadmin activity` while standing in a plot.

### Configuration migration

`config_schema` is maintained by AegisGuard (current schema `1319` on 1.4.5). Updating from 1.2.7, 1.3.x, or 1.4.0 is a jar swap and server start: missing keys are merged, live values are kept, and existing plots load as-is. When an older config is detected, AegisGuard creates a timestamped file under `plugins/AegisGuard/backups/`, validates critical bounds, and writes a report under `plugins/AegisGuard/reports/`. Migration is refused if the safety backup cannot be created. Staff can confirm with `/agadmin transition` (alias `/agadmin upgrade`). Doctor is optional (`/agadmin doctor scan`) and is not required to keep claims.

### Doctor repair tools

Open the visual Doctor tools from the Admin menu or sneak-right-click with the Sentinel's Scepter. Commands remain available: use `/agadmin doctor scan` to inspect plot, marketplace, rental-contract, overlap, and pending-settlement consistency. `/agadmin doctor repair confirm` repairs only deterministic state and creates a plot snapshot before each automatic plot repair. The GUI and command both require a second confirmation before repair. Overlaps, duplicate IDs, missing owners, and unavailable worlds are reported for manual review rather than guessed.

During startup and `/agadmin reload`, AegisGuard adds newly packaged language keys to existing language files without replacing custom values. Before the first merge, the previous file is preserved under `plugins/AegisGuard/backups/language-sync-1.2.7/`.

### Access and operations settings

### `audit`

- `enabled`: enables the staff-only Audit Ledger and `/agadmin audit`
- `max_entries`: caps the retained audit records
- `retention_days`: removes records older than the chosen number of days; set `0` to rely only on the entry cap

### `guest_passes`

- `enabled`: enables temporary, plot-specific Guest Passes
- `max_active_per_plot`: limits the number of active passes on one plot
- `max_duration_minutes`: prevents excessively long temporary access
- `duration_presets_minutes`: controls the choices shown in the Guest Pass GUI

Guest Passes do not replace permanent trust. On expiry or revocation, the player returns to their existing role or normal visitor access.

### `lockdown`

- `enabled`: allows owners or authorized staff to use Emergency Lockdown
- `restricted_permissions`: lists the sensitive actions a lockdown can restrict
- `require_confirmation`: requires an extra GUI confirmation before changing the state

Lockdown never changes ownership, permanent roles, or Guest Pass records. Movement and normal door interaction remain available so players can leave safely.

### `realm_profiles`

- `enabled`: enables Realm Profile editing
- `noticeboard.enabled`: enables owner-moderated plot notices
- `noticeboard.max_entries` and `noticeboard.max_length`: bound noticeboard storage and message size

### `routes`

- `enabled`: enables staff-authored routes and checkpoints
- `default_checkpoint_radius`: sets how close a player must be to reach a checkpoint
- `allow_optional_teleport`: offers an optional next-checkpoint teleport without forcing travel (default off)
- `guidance.enabled` / `guidance.action_bar` / `guidance.particles`: next-checkpoint distance on the action bar and sparse particles
- `rewards.enabled`: controls optional route-completion rewards

### `claims.merging`

- `enabled`: allows adjacent same-owner claim merge (`/ag merge`). Default **false** until operators opt in.
- `cost`: ClaimBlocks charged for a successful merge (`0` = free)
- `require_alignment`: when true (default), plots must share a full edge so the merged bounding box never claims unowned land (L-shapes blocked)

### `claims.travel_system` vs `travel`

- `claims.travel_system.*`: legacy Travel/Visit menu and home/visit teleport enable flags
- `travel.*`: Safe Travel cooldowns, confirmation, combat tag, and safe-search radius for voluntary teleports

### `auction`

- `enabled` (aliases: `auctions.enabled`, `market.auctions.enabled`): shows the Auctions button on the main menu when true. This is independent of `upkeep.enabled`.

### `alliance_access`

- `enabled`: enables player alliances and per-plot Alliance Access controls
- `max_members`: caps alliance membership
- `invite_expire_minutes`: pending invites older than this many minutes are ignored/pruned; `0` keeps invites indefinitely (legacy)

Alliance membership alone grants no plot access. Plot owners opt in separately for entry, interaction, containers, building, animals/farms, and friendly PvP; all risky access begins disabled.

### `teleport_beacons` (Teleport Beacons and Travel Atlas arrival)

Teleport Beacons are pad-to-pad travel placed on claims a player manages. Each plot owner also chooses how their **public listings** (Visit Discover/Warps, auction visit, market jump) let visitors land. `/ag home` always stays personal plot spawn regardless of these settings.

- `enabled`: master switch for pad tools (set `modules.teleport_beacons` and this to `false` to hide pad tools entirely)
- `force_public_arrival`: network-wide override (default **false**). When `true`, every public listing behaves as if its owner chose beacon arrival (1.3.5-style mandatory pads), ignoring the per-plot choice
- `max_per_plot` / `max_per_server_zone`: pad count caps
- `stand_radius`: how close a player must stand to a pad for the stand prompt
- `prompt_cooldown_seconds`: how long (seconds) a player lingers near a linked pad before the stand confirm opens, and the minimum gap between repeat prompts (default `7`, raised from the old hard-coded 2.5s so a quick walk-over no longer pops the menu)
- `create_cooldown_seconds`: minimum gap (seconds) between sneak-binding new pads so a manager cannot spam duplicate rows (default `8`; one create wizard runs at a time)
- `charges.mode`: fee policy — `owner_choice` (pads may be free or paid), `always` (server-wide fee), or `off`

**Per-plot arrival choice.** Each plot has an arrival mode:

- **classic** — Safe Travel to the plot spawn / listing point (1.3.0 style), even when pads exist
- **beacon** — visitors **must** land on a public arrival pad; if none exists the trip **fails closed** (`beacon_no_public_arrival`), never a silent fallback

Existing plots default to **classic**, so an upgrade never suddenly gates old servers on pads. A plot manager sets the mode with `/ag arrival <classic|beacon>` (running `/ag arrival` with no argument reports the current mode). The choice is persisted in YML, SQL, and versioned plot snapshots, so restores keep it. One block holds at most one pad; startup de-duplicates pads by world/x/y/z, and links stay one directed A→B.

### `travel` (Safe Travel)

Shared safety gate for Travel, Routes, checkpoints, plot visits, markets, zones, Spawn, and staff destinations.

- `enabled`: master switch for the shared travel service
- `cooldown_seconds`: seconds between voluntary teleports (`0` = no cooldown)
- `require_confirmation` / `confirmation_seconds`: optional second-click confirm before teleporting
- `block_while_in_combat` / `combat_tag_seconds`: optional combat tag block
- `safe_search_radius`: Chebyshev radius when searching for a standable block (default `4`)
- `apply_to_staff`: when false, staff destination teleports skip cooldown/confirm/combat
- `honor_bypass_permission`: honor `aegis.admin.bypass` / OP for voluntary travel guards

### `storage`

- Allowed values: `yml`, `sqlite`, `mysql`, `mariadb` (legacy `sql` → SQLite)
- Keep `storage.backend` and `storage.type` **equal**
- Covers plot/zone/stall records only; `alliances.yml`, `territory-life.yml`, audit, routes, and player prefs stay YAML
- SQLite honors `storage.database.file` (relative paths resolve under the plugin data folder; absolute paths are accepted)
- Use Doctor **Storage Migrate** or `/agadmin migrate` for YML ↔ SQL plot conversion with timestamped backups
- Do not commit real MySQL/MariaDB credentials

### `hooks`

All hooks ship **disabled**. Existing installs that already set `enabled: true` keep that value on migration; missing keys are filled as `false`.

`hooks.coreprotect.enabled` (default **false**) logs AegisGuard block edits — backup restores and wilderness reverts — into CoreProtect under `hooks.coreprotect.user` (default `#aegisguard`). The plugin still starts when CoreProtect is not installed. Leave this off unless you want those plugin-driven edits in `/co inspect`.

Discord webhook event keys under `hooks.discord.events` are also opt-in (default `false` for new events such as `market_sale`, `rental_start`, `rental_end`, `lockdown`, and `guest_pass`). Dynmap `for_rent_color` controls For Rent marker coloring when Dynmap is enabled.

## Good Default Choices

If you want a clean, approachable setup for most servers:

- Keep `fair_pricing.enabled: true`
- Keep `snapshots.enabled: true`
- Keep `expansions.snapshots.enabled: true`
- Keep `group_plots.notifications.enabled: true`
- Keep `titles.claim_enter_exit.mode: PER_PLAYER`
- Keep `protections.container_protection: true`
- Keep `protections.entities_protection: true`
- Keep `protections.farm_protection: true`

## Settings To Review Carefully

These toggles are powerful and should be chosen intentionally:

- `upkeep.enabled`
- `upkeep.unclaim_on_fail`
- `wilderness_revert.enabled` (ships **off**; SQL-only opt-in; YAML does nothing)
- `admin.unlimited_plots`
- `admin.trust_operators`
- `hooks.protection_compat.overlap_policy`

## Permissions Notes

The cleaned `plugin.yml` groups permissions into:

- player permissions
- admin permissions
- notification permissions
- staff/server-plot permissions
- ClaimBlocks exchange permissions

If players should use the ClaimBlocks exchange, remember to grant the relevant permission nodes:

- `aegis.claimblocks.exchange`
- `aegis.claimblocks.buy`
- `aegis.claimblocks.sell`

## Safe Editing Workflow

1. Change only one section at a time.
2. Save the file.
3. Run `/agadmin reload`.
4. Check the console for YAML or hook errors.
5. Test with a normal player account and an admin account.

## Practical Maintenance Advice

- Keep snapshots enabled if your server uses expansions or admin recovery tools.
- Disable hooks you do not use.
- Use `QUEUE` expansion approval if you want staff oversight.
- Keep player notification toggles available unless you want a stricter server style.
- Review your `group_plots` anti-abuse values before advertising shared plots to players.
- Run `/agadmin doctor scan` before and after bulk imports or manual data maintenance.
- Keep the generated config backup and migration report until the upgraded server has been verified.

### `self_backup`

Owner restore points for the plot they are standing on (`/ag backup`). Also gated by `modules.self_backup`. A restore rewinds the community layer (roles, members, bans, boards, looks) through the same pipeline staff use. Block copies are separate and off until `block_copies` is true.

- `enabled`: master switch
- `cooldown_minutes`: minutes between self-backups per player (`0` disables the cooldown; default `30`)
- `max_per_plot`: self-created restore points kept per plot; the oldest prune past this (default `5`)
- `cost`: optional Vault charge per self-backup (`0` = free)
- `restore_mode`: `self` lets owners roll back themselves; `staff` files a request instead — nothing restores until a reviewer approves (see below)
- `restore_cooldown_minutes`: minutes between self-restores per player (`0` disables; default `10`)
- `block_copies`: include build copies in self-service restores (default `false`). Uses the engine selected by `snapshots.build_backup.engine` (`auto`, `native`, or `worldedit`)

### `party`

Open-ended parties (`/ag party`) for dungeon runs, build sessions, or exploring. Also gated by `modules.party`. Arena-run parties use the same sidebar while grouped. Party chat (`/ag chat party`) relays across the network when `network.chat.relay_channels` is on.

- `enabled`: master switch
- `max_size`: maximum members, leader included (default `8`)
- `invite_expire_seconds`: how long a `/ag party invite` stays valid (default `60`)
- `rally_enabled`: leader-planted rally points members can teleport to
- `rally_expire_seconds`: how long a rally point stays live (default `120`)
- `tracking_enabled`: direction and distance above the hotbar, plus `/ag party ping`. Players opt out with `/ag party track` and `/ag party hide`
- `tracker_interval_ticks`: ticks between tracker refreshes (`20` = 1 second; default `40`)
- `tracker_max_entries`: HUD rows, nearest members first (default `3`)
- `ping_enabled`: `/ag party ping` marks a spot on the tracker and party map
- `ping_expire_seconds`: how long a ping stays marked (default `90`)
- `ping_beam`: light beam on a ping
- `map_enabled`: `/ag party map` hands out a radar map with member head icons
- `network_sync`: publish rosters over the network event bus so the party follows members across backends. Requires `network.enabled`. Remote members show as `name @server`
- `sync_interval_seconds`: seconds between full roster republications; roster changes also publish immediately (default `60`)
- `sidebar.enabled`: member roster on the right of the screen; players toggle their own with `/ag party hud`
- `sidebar.refresh_ticks`: ticks between health and name refreshes (default `20`)
- `sidebar.max_lines`: member rows before the list collapses into "+N more…" (max `13`; default `12`)
- `sidebar.show_health`: health on each row. Players can go names-only with `/ag party hud compact`
- `sidebar.show_distance`: same-world distance such as `35m`. Turn off on strict Folia setups if cross-region reads are a concern
- `sidebar.show_offline`: list offline members, greyed

### Staff restore requests (`restore_mode: staff`)

Staff with `aegis.admin.restorequeue` (included in `aegis.admin`) list the queue with `/agadmin restores`, and approve or deny with `/agadmin restores approve <id>` / `deny <id>` — the same queue is the **Restore Requests** button in the Staff Command Center **Recovery** menu. Online reviewers are told when `staff_requests.notify_staff` is true. The owner is told the outcome immediately, or on next join if offline.

One pending request is kept per plot; filing a different restore point replaces the older one. `request_expiry_hours` (default 72, `0` never) drops stale requests; `staff_requests.sweep_minutes` drives the sweep. Approved restores use the same safe owner scope (roles, members, boards, and looks — not money, bounds, sale or rent state, or live chest contents) and the same `restore_cooldown_minutes` — checked at filing and again at approval, stamped only on success.

`staff_requests.cost` (default `0`) is separate from the snapshot-creation fee. It is withdrawn only after an approved restore succeeds; filing, denying, withdrawing, and expiry never charge, and a failed restore is refunded. Requests persist in `plugins/AegisGuard/restore-requests.yml` and decisions go to the Audit Ledger.

## Arena (optional)

`arena.enabled` is on by default; set false to disable. When enabled, Arena runs cooperative PvE party dungeons on bound server plots.

- **Paper:** Arena work runs inline on the main thread through `ArenaScheduler`.
- **Folia:** Entity, location, global, and async work is routed to Folia-safe schedulers. Startup logs the active path (`Paper` or `Folia`). If Folia schedulers are missing, Arena stays effective-off even when `arena.enabled` is true — check `/ag arena diag`.
- Keep `arena.defaults.max_active_runs_per_arena: 1` unless you intentionally allow overlapping runs on the same map definition.
- Persistence (rewards, boards, pending recovery) stays on the Arena IO queue, not on region tick threads.

## Files To Keep Together

For the cleanest setup, review these files as a set:

- `src/main/resources/config.yml`
- `src/main/resources/plugin.yml`
- `src/main/resources/lang/*`

That gives you the behavior, the permissions, and the player-facing wording in one pass.
