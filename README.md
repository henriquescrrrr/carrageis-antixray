# AntiXRAY

A custom anti-xray plugin for **Paper/Purpur 1.21.1** that uses **ghost ore obfuscation** to prevent X-Ray cheats. Instead of hiding ores, this plugin sends **fake ore block data** to clients for blocks that haven't been legitimately exposed, making X-Ray users see misleading ores everywhere.

Key features:
- **Y-level aware ore distribution** — fake ores only appear at Y levels where they naturally generate in vanilla Minecraft (e.g., diamonds only below Y 16, coal only above Y 0), so knowledgeable X-Ray users can't filter fakes by depth.
- **Fake amethyst geodes** — randomly generates fake geode structures (smooth basalt → calcite → amethyst) underground, so X-Ray users see multiple "geode" signatures and can't trust any of them.
- **Vein-based generation** — fake ores form realistic connected clusters matching vanilla vein shapes.

> **Note:** Paper already has a built-in Anti-Xray feature (`paper-world-defaults.yml`). This plugin is a separate, highly configurable custom implementation. You may want to **disable Paper's built-in anti-xray** (set `engine-mode: 0`) to avoid conflicts and double-processing.

## How It Works

The core principle: **fake ores only exist where a player CANNOT see them without X-Ray.** This means:

- **Legit players** exploring caves will **never** encounter a fake ore — they are all behind solid walls, invisible in normal gameplay.
- **X-Ray users** see hundreds of fake ore veins underground, mixed in with real ones — they can't tell the difference.
- **The troll:** When an X-Ray user mines toward a "diamond" they spotted with X-Ray, the fake ore is **instantly reverted to real stone** as they break the adjacent block. The ore vanishes right as they reach it. They wasted their time mining for nothing.

### Technical Flow

1. **Chunk Scanning:** When a player enters a chunk or a chunk loads nearby, the plugin scans the chunk using a `ChunkSnapshot` (thread-safe, read-only) to find "eligible" blocks — rock that can host a vanilla ore (stone, granite, diorite, andesite, deepslate, tuff; netherrack, basalt, blackstone) and is **completely hidden** (all 6 faces touching opaque blocks — not touching air, water, lava, or any transparent block on any face).

2. **Deterministic Fake Ore Selection:** Using a seed derived from `worldSeed XOR chunkCoordinates` (optionally XOR playerUUID), the plugin deterministically selects which eligible blocks become fake ores and what type. This means the same chunk always produces the same fake ores — no re-randomization every tick.

3. **Y-Level Aware Vein Generation:** Each ore type has a configured Y range matching vanilla Minecraft distribution. Fake diamond veins only appear below Y 16, coal only above Y 0, gold below Y 32, etc. A knowledgeable X-Ray user can't filter out fakes by checking Y levels — the distribution matches real ore generation.

4. **Vein Growth:** Fake ore veins grow through any adjacent host block for realistic shapes (just like vanilla ore generation), but **only the hidden portions** are actually sent to the client. Blocks near caves/air are silently excluded. X-Ray users see realistic vein clusters; legit players see nothing.

5. **Host-Rock Matching:** A vein is only ever painted into rock the same ore can replace in vanilla, and the ore state follows the rock: deepslate gets the `DEEPSLATE_` variant, stone, granite, diorite and andesite get the plain one, and tuff follows the height (plain from y 4 up). In the ice caves of 26.4 the vein comes with the pocket of stone or deepslate that vanilla puts around it. See [Host rock](#host-rock) — this is what stops a client sorting real ore from fake by looking at what surrounds it.

6. **Fake Amethyst Geodes:** With configurable probability, the plugin generates fake geode structures underground — a smooth basalt shell around calcite around amethyst blocks, matching vanilla geode structure. X-Ray users see multiple "geode" signatures and can't tell which are real.

7. **Client-Side Sending:** Fake ore data is sent to the client via `Player#sendBlockChange()`. The real world is **never** modified. A throttled queue system limits block changes per tick.

8. **Instant Revert (The Troll):** When a block is broken, placed, or exploded, all adjacent spoofed blocks are immediately reverted to their real data for all nearby players. The fake ore disappears the moment the X-Ray user gets close enough to expose it. This makes X-Ray completely useless — every "ore" they find behind walls turns into stone when they try to mine it.

## Features

- **Per-player, per-chunk caching** — never re-randomize the same chunk
- **Deterministic seeded randomness** — consistent fake ore placement
- **Y-level aware ore distribution** — each ore respects vanilla Y ranges (diamonds ≤ Y 16, coal ≥ Y 0, etc.)
- **Fake amethyst geodes** — convincing multi-layer geode structures (basalt → calcite → amethyst)
- **Rate limiting** — configurable max chunks/tick and max block changes/tick
- **Async computation** — heavy scanning runs off the main thread
- **Full configurability** — ore types, weights, Y ranges, placement modes, radius, visibility rules
- **Overworld + Nether support** — with per-ore host rock and variant selection
- **Host-rock matching** — fakes only go into rock that can host that ore in vanilla, and never into rock that cannot, so the host block gives nothing away
- **Multiple trigger events** — move, teleport, chunk load, client chunk receive, break, place, explosions, pistons, liquid flow, falling blocks, fade/decay/burn
- **Delivery guarantee** — fake ores are (re-)sent when the client actually receives the chunk (Paper packet events), so fast travel and elytra flight can't outrun the spoofs
- **Shared chunk cache** — in `seed-mode: WORLD` each chunk is computed once and shared by every player (large CPU/heap win on busy servers)
- **World-aware caching** — caches and the send queue are keyed by world UID, so overworld/nether coordinate collisions are impossible
- **Cross-chunk border checks** — hidden/exposed decisions consult neighbouring chunk snapshots, so fake ores never leak into a cave wall of the adjacent chunk
- **Integration API** — `AntiXrayApi` registered in the ServicesManager (`notifyBlockBroken` / `notifyBlocksBroken`), so area-mining plugins (e.g. ToolMods) can reveal fakes for blocks they remove without events
- **Bypass permission** — staff can see real blocks
- **Admin commands** — reload, debug, flush

## Limitations (honest notes)

- This is **noise + troll**, not true ore hiding: real ores are never hidden from the
  client, so an X-Ray user still sees every real ore — buried in fakes they cannot
  trust. For real hiding on top of the noise, combine with Paper's built-in anti-xray
  (`engine-mode: 1`).
- Fake ores are only placed on blocks that are **provably hidden** (all 6 faces against
  occluding blocks, checked across chunk borders). A border column whose neighbour
  chunk is not loaded yet is treated as exposed and left alone.
- Distant fakes are deliberately NOT reverted while the chunk stays visible: reverting
  at a distance would be an oracle (fakes vanish when you walk away, real ores stay).
  Fakes die when the client unloads the chunk and reappear deterministically on return.
- Because fakes are only placed on hidden blocks, an ore with a face against air is
  always real. This is inherent: showing fakes on exposed faces would show them to
  players who are not cheating. It costs the cheater a mine either way.
- Placement is not biome-aware. Vanilla emerald is mountain-only and badlands gold above
  Y 32 is badlands-only, so a fake emerald outside a mountain biome can be recognised as
  fake. It reveals no real ore; set `weight: 0` on `EMERALD_ORE` if you would rather not
  show it at all.
- Fake ore depth is uniform inside each ore's Y range, while vanilla is triangle or
  trapezoid weighted. This is only visible in aggregate statistics, never on one ore.

## Commands

| Command | Permission | Description |
|---|---|---|
| `/antixray reload` | `antixray.admin` | Reload configuration |
| `/antixray debug <on\|off>` | `antixray.admin` | Toggle debug logging |
| `/antixray flush <player\|all>` | `antixray.admin` | Clear spoof caches, resend real blocks |
| `/antixray info` | `antixray.admin` | Show debug info (spoofed count, queue size) |

## Permissions

| Permission | Default | Description |
|---|---|---|
| `antixray.admin` | OP | Access admin commands |
| `antixray.bypass` | false | Bypass obfuscation (see real blocks) |

## Configuration

See `config.yml` for the full configuration. Key sections:

### General
```yaml
general:
  enabled: true    # Master toggle
  debug: false     # Debug logging
```

### Radius
```yaml
radius:
  mode: "CHUNKS"   # CHUNKS or BLOCKS
  chunks: 4        # Process chunks within this radius
  blocks: 64       # If mode=BLOCKS, radius in blocks
```

### Performance Tuning
```yaml
updates:
  refresh-interval-ticks: 60       # Periodic refresh (0 to disable)
  max-chunks-per-tick: 4           # Max chunks scanned per tick
  max-blockchanges-per-tick: 8000  # Max block changes sent per tick
  async-compute: true              # Run scanning off main thread
```

**Tuning tips:**
- **`max-chunks-per-tick`**: Lower = less lag per tick, but slower initial loading. Default 4.
- **`max-blockchanges-per-tick`**: Lower = smoother TPS, higher = faster visual updates. Default 8000 to handle dense fake ores.
- **`refresh-interval-ticks`**: Higher = less overhead, but stale caches may persist longer. 60 (3 seconds) is reasonable.
- **`radius.chunks`**: Each extra chunk radius adds significantly more processing. 4 is the default for good coverage.

### Visibility
```yaml
visibility:
  consider-water-exposed: true    # Blocks touching water are "exposed"
  consider-lava-exposed: true     # Blocks touching lava are "exposed"
  consider-leaves-exposed: false  # Blocks touching leaves are "exposed"
```

### Ore Configuration
```yaml
general:
  enforce-vanilla-ore-hosts: true

overworld:
  enabled: true
  base-blocks: [STONE, DEEPSLATE, GRANITE, DIORITE, ANDESITE, TUFF]
  deepslate-y-threshold: 0       # fallback only, see Host rock below
  ice-cave-pockets: true         # see Ice caves below
  fake-ores:
    DIAMOND_ORE:
      stone-variant: DIAMOND_ORE
      deepslate-variant: DEEPSLATE_DIAMOND_ORE
      weight: 2                   # Lower weight = rarer fake ore
      min-vein-size: 2            # Minimum blocks in a vein
      max-vein-size: 8            # Maximum blocks in a vein (vanilla diamond = 1-8)
      min-y: -64                  # Lowest Y level this ore can appear
      max-y: 16                   # Highest Y level this ore can appear
    # ... more ores
  placement:
    mode: "VEINS"                 # DENSITY, PERCENT, or VEINS
    density-per-chunk: 800        # Fixed count per chunk (if mode=DENSITY)
    percent: 8.0                  # % of hidden eligible blocks (if mode=PERCENT)
    veins-per-chunk: 60           # Number of fake veins per chunk (if mode=VEINS)
```

### Host rock

Vanilla decides where an ore may sit, and a client can see that rock. Ore features replace
`#minecraft:stone_ore_replaceables` (stone, granite, diorite, andesite),
`#minecraft:deepslate_ore_replaceables` (deepslate) and
`#minecraft:height_specific_ore_replaceables` (tuff); in the nether, gold and quartz are a
block match on netherrack alone while ancient debris uses `#minecraft:base_stone_nether`
(netherrack, basalt, blackstone). Every fake ore this plugin sends obeys the same rule, and the
ore state follows the rock: deepslate always carries the `DEEPSLATE_` variant, stone, granite,
diorite and andesite never do, and tuff takes the plain ore from y 4 up and the `DEEPSLATE_` one
below (Minecraft 26.4; the limit was y 0 in 26.3).

Getting this wrong is fatal in both directions:

- Painting a fake ore into rock that **cannot** host it (cinnabar, sulfur, planks, sand; basalt
  for gold) produces a state the generator can never make, so every such ore is provably fake.
  **26.2 added `SULFUR` and `CINNABAR` — do not add them to `base-blocks`.** They are bulk
  terrain written by the noise router; no ore feature targets them. Real ore still generates in
  sulfur caves wherever the router fell through to stone, and the stone/deepslate handling
  already covers that.
- Leaving out rock that **does** host ore (granite, diorite, andesite, tuff; basalt and
  blackstone for ancient debris) is worse: real ore generates there and fake ore never would,
  so every ore in it is provably real.

`general.enforce-vanilla-ore-hosts: true` (default) repairs the lists on load and logs what it changed.
Set it to `false` only for a world whose generator places ore somewhere else; then `base-blocks`
and the per-ore `hosts:` lists are used exactly as written.

### Ice caves (26.4)

The `ice_caves` biome is mostly packed ice and calcite, and no ore feature turns those blocks into
ore. Each ore feature of the biome first replaces the ice with a pocket of stone (deepslate below
y 4), 20 to 50 blocks, and then puts the ore inside. So `PACKED_ICE` and `CALCITE` do not belong in
`base-blocks`, and an existing config needs no edit.

With `overworld.ice-cave-pockets: true` (the default, also when the key is missing) a fake vein that
starts in that biome is painted together with such a pocket. Packed ice and calcite outside the
biome (icebergs, ice spikes, igloos, geodes, builds) are never painted. It works in `VEINS` mode; in
`DENSITY` and `PERCENT` mode the ice is left alone and only rock receives fakes.

### Y-Level Ore Distribution (matches the vanilla placed features)

Each fake ore type only generates within its configured Y range, matching real Minecraft ore
distribution. A knowledgeable X-Ray user cannot filter out fakes by checking depth — the ranges
below are the full vanilla ranges, including the `_upper` features that reach the world top.

| Ore | Min Y | Max Y | Notes |
|---|---|---|---|
| Coal | 0 | 320 | `ore_coal_lower` 0-192 plus `ore_coal_upper` 136-top |
| Copper | -16 | 112 | Peaks at Y 48 |
| Iron | -64 | 320 | `ore_iron_small`/`_middle` low, `ore_iron_upper` 80-384 |
| Gold | -64 | 32 | Peaks at Y -16 (badlands `ore_gold_extra` not faked) |
| Lapis | -64 | 64 | Peaks at Y 0 |
| Redstone | -64 | 15 | `ore_redstone` tops out at 15 |
| Diamond | -64 | 16 | Concentrated deep, peaks at Y -59 |
| Emerald | -16 | 320 | Rare, small veins; vanilla is mountain biomes only |
| Ancient Debris (Nether) | 8 | 126 | Peaks at Y 15, very rare |
| Nether Gold | 10 | 126 | Throughout the nether |
| Nether Quartz | 10 | 126 | Throughout the nether |

### Fake Amethyst Geodes

The plugin can generate fake amethyst geode structures underground. In vanilla Minecraft, geodes generate between Y -58 and Y 30 with three layers: smooth basalt (outer), calcite (middle), and amethyst blocks (inner, with some budding amethyst).

```yaml
overworld:
  fake-geodes:
    enabled: true
    chance-per-chunk: 0.10    # 10% of chunks get a fake geode
    min-y: -58                # vanilla amethyst_geode starts at bottom+6
    max-y: 30
    min-radius: 3
    max-radius: 5
    outer-shell: SMOOTH_BASALT
    middle-layer: CALCITE
    inner-block: AMETHYST_BLOCK
    budding-block: BUDDING_AMETHYST
    budding-chance: 0.15      # 15% of inner blocks are budding amethyst
    place-clusters: true
    cluster-block: AMETHYST_CLUSTER
```

With X-Ray, real geodes show a distinctive layered sphere signature. Fake geodes replicate this exact structure — basalt shell, calcite layer, amethyst core — making it impossible for X-Ray users to tell which geodes are real. Like fake ores, geode blocks are only placed where hidden (not exposed to air/caves), so legit players never encounter them.

### Placement Modes
- **VEINS** (Recommended): Generates realistic ore veins — connected clusters of blocks that look like vanilla ore generation. Veins grow through **any adjacent host block** (the rock that ore can replace in vanilla) for realistic shapes, but **only the hidden portions** (blocks completely surrounded by opaque blocks, not exposed to air/caves) are actually sent as fake ores. **Legit players will never see or mine fake ores** — they only exist behind solid walls where only X-Ray can see them. When an X-Ray user mines toward a fake vein, the adjacent spoofed blocks are instantly reverted to real stone, so the "ore" vanishes as they approach — trolling the cheater. With 60 veins/chunk and vanilla-like sizes, X-Ray users cannot tell fake from real.
- **DENSITY**: Places a fixed number of scattered fake ore blocks per chunk. Easy to tune but looks unrealistic.
- **PERCENT**: Places fake ores as a percentage of eligible hidden blocks. High coverage but scattered, not vein-shaped.

### Vein Sizes (Defaults match vanilla ore generation)
| Ore | Min Vein | Max Vein | Y Range | Notes |
|---|---|---|---|---|
| Diamond | 2 | 8 | -64 to 16 | Vanilla: 1-8 blocks, deep only |
| Iron | 3 | 9 | -64 to 320 | Vanilla: up to 9 |
| Gold | 2 | 9 | -64 to 32 | Vanilla: up to 9, deep |
| Lapis | 2 | 7 | -64 to 64 | Vanilla: up to 7 |
| Coal | 4 | 17 | 0 to 320 | Vanilla: large veins, above surface |
| Copper | 4 | 10 | -16 to 112 | Vanilla: up to 10 |
| Redstone | 3 | 8 | -64 to 15 | Vanilla: up to 8, deep |
| Emerald | 1 | 2 | -16 to 320 | Vanilla: 1 block (rare) |
| Ancient Debris (Nether) | 1 | 3 | 8 to 126 | Vanilla: 1-3 blocks, also in basalt/blackstone |
| Nether Gold | 2 | 6 | 10 to 126 | Vanilla: small veins, netherrack only |
| Nether Quartz | 3 | 8 | 10 to 126 | Vanilla: medium veins, netherrack only |

### Nether Tuning
The nether uses **8 veins per chunk** by default — placing ancient debris and nether ores occasionally, matching vanilla's sparse distribution. X-Ray users will see occasional fake ancient debris veins scattered around, making it impossible to trust any find.

### World Filtering
```yaml
worlds:
  enabled-worlds: []              # Empty = all worlds enabled
  disabled-worlds: ["world_the_end"]  # Explicitly disabled worlds
```

## Performance Considerations

⚠️ **This plugin can be heavy.** Here's what to know:

1. **Chunk scanning** iterates every block in a chunk section. With async-compute enabled, this runs off the main thread, but still uses CPU.

2. **Block sending** uses `Player#sendBlockChange()` which sends individual packets. The throttle system limits packets per tick.

3. **Memory**: Each spoofed block position is cached per-player. With VEINS mode (~60 veins × ~6 avg blocks = ~360/chunk, plus occasional geode structures) and radius 4 (81 chunks), that's ~30K-35K positions per player — very lightweight.

4. **Recommended settings for large servers (100+ players)**:
   ```yaml
   radius:
     chunks: 2
   updates:
     max-chunks-per-tick: 2
     max-blockchanges-per-tick: 4000
     refresh-interval-ticks: 100
   overworld:
     placement:
       mode: "VEINS"
       veins-per-chunk: 30
   nether:
     placement:
       mode: "VEINS"
       veins-per-chunk: 4
   ```

## Compatibility

- **Paper 1.21.1** or **Purpur 1.21.1** (uses Paper API)
- **Java 21**
- **No dependencies** — uses only the Paper API (`Player#sendBlockChange`)
- **Paper's built-in Anti-Xray**: Disable it (`engine-mode: 0` in `paper-world-defaults.yml`) or use both (they don't conflict functionally, but add overhead)

## Building

```bash
./gradlew build
```

The output JAR will be at `build/libs/AntiXRAY-1.0.jar`.

## Installation

1. Build or download the JAR
2. Place in your server's `plugins/` folder
3. Start/restart the server
4. Edit `plugins/AntiXRAY/config.yml` to your needs
5. Run `/antixray reload`

## License

Licensed under the **GNU General Public License v3.0** — see [LICENSE](LICENSE).

