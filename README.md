# GatoUHC Vanilla Core & AntiCheat (Minestom 26.3)

Standalone, reusable Minestom 26.3 Vanilla mechanics & AntiCheat bundle — **no Duels, Lobby, VIP, Elo, or Network systems included**.

## Included Modules
- **AntiCheat & Protections** (`net.kryven.duels.anticheat`):
  - `GatoAntiCheat`: Reach, KillAura, AutoClicker, Speed, Flight, Timer (lag-tolerant), GroundSpoof, AutoTotem, InventoryMove, IntOverflowCrash, Auto-Kick/Ban
  - `AntiHealthIndicator`: Spoofs opponent HP metadata to `1.0f` to defeat Health Indicator mods
  - `ClientModBlocker`: Blocks ViaFabricPlus, Freecam, Freelook & hacked clients via Brand/Channel + mod-disabler signals + `/modcheck` Sign probe
- **Vanilla Combat & World Mechanics** (`net.kryven.duels.combat`):
  - `VanillaCombat` (1:1 PvP glue, Attribute Swapping, full-inventory pickup protection)
  - `BlockBreaking` (Vanilla break times, Cobweb shears/sword drops, Silk Touch/Fortune/XP)
  - `FluidBuckets` (Waterlogging incl. Leaves + Sneak-to-place-outside, Obsidian/Cobblestone/Basalt, Cobweb-safe water)
  - `VibenillaCrafting` (all 2,107 official Vanilla recipes + 241 item tags in 2x2 & 3x3 grids)
  - `Durability`, `LootTables`, `VanillaReimplFeatures`
- **Vendored Vibenilla Libraries**:
  - `io.github.togar2.pvp` (with Shield zero-KB, true 1:1 vertical KB, ping-compensated melee, 0.35F arrow hit margin)
  - `io.github.togar2.fluids`
  - `rocks.minestom.placement`
  - `rocks.minestom.crafting`
