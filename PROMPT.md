# SoundRange Feature Specification

## Goal
Build a standalone Minecraft `1.8.9` Ornithe client mod (**SoundRange**) with OneConfig v1 configuration that overhauls spatial audio range, distance-based low-pass muffling, floor/wall occlusion, remote player action audio, and binaural directional audio for competitive multiplayer (especially Hypixel BedWars / SkyWars / PvP) without creating excess audio clutter.

## Requirements
1. **Tiered Sound Range, Strictly Monotonic Distance Decay & Anti-Noise Budget (`SoundRangeEngine`):**
   - Classify 1.8.9 sound events into 5 acoustic tiers:
     - `MAP_WIDE` (default `200` blocks): `random.explode`, `mob.endermen.portal`, `ambient.weather.thunder`, dragon/wither cues, `portal.travel`.
     - `LOUD_COMBAT` (default `64` blocks): `mob.ghast.fireball`, `game.tnt.primed`, `creeper.primed`, `random.bow`, `random.bowhit`, `random.glass`, `random.anvil_*`, `random.splash`, `random.fizz`, big fall damage, golem/silverfish/blaze combat sounds, fireworks.
     - `FOOTSTEPS` (default `38` blocks): `step.*`, `game.player.swim*`, small fall damage.
     - `LOCAL_ACTION` (default `38` blocks): `dig.*`, player/neutral hurt/die, `random.drink`, `random.eat`, `random.burp`, chests, doors, pistons, `random.break`.
     - `EXEMPT` (untouched vanilla): UI (`gui.*`), music/records, note block jingles (`note.*`), `random.pop`, `random.orb`, `random.levelup`, `random.click`, `random.successful_hit`, villagers, cave ambience, fire/liquid/portal loops, and unrecognized sounds.
   - Use a shifted inverse-distance attenuation curve (`1 / (1 + k * (d - ref))`, normalized to reach `0` cleanly at `maxDistance`) so volume is strictly monotonically decreasing with distance (close is always louder than mid-range, which is always louder than far).
   - Keep the local player's own footsteps, block placing/breaking, drinking/eating, and own ender pearls at vanilla volume and clarity.
   - Preserve a configurable minimum volume floor (`Distant Pearl Floor`, default `15%`) for distant `mob.endermen.portal` sounds so cross-map pearls remain audible while clearly dampened and muffled by distance.
2. **Frequency-Calibrated OpenAL EFX Low-Pass Filtering & Block/Floor Occlusion (`SoundRangeOpenAL`, `SoundOcclusion`, SoundFix Mixins):**
   - Map target `-3 dB` low-pass cutoff frequencies in log-Hz space directly into OpenAL Soft's 1-pole `AL_LOWPASS_GAINHF` (`fc / sqrt(fc^2 + 5000^2)`, down to `0.003f`) so close sounds stay crystal clear, mid-range (`~16` blocks) sounds are unmistakably audible yet muffled (`~480 Hz` at 100% strength), and far sounds roll off deeply (`~75–110 Hz`) as they fade out.
   - Trace a lightweight straight-line solid-block occlusion ray (`SoundOcclusion`) from the listener eye to the sound source (elevating footstep targets slightly so flat bridges never self-occlude) so players behind walls or below a floor are immediately muffled and damped rather than sounding close.
   - Integrate with SoundFix's LWJGL3 OpenAL Soft `SoundEngine` and `Channel` via an `IMixinConfigPlugin`-guarded mixin set, cleaning up EFX filters on `Channel.destroy()` and resetting capabilities on reload/destroy.
3. **Binaural Audio (HRTF) Integration (`SoundFixCompat`):**
   - Sync a `Binaural Audio (HRTF)` OneConfig toggle (default ON) with SoundFix's OpenAL Soft HRTF setting (`hrtfEnabled`), enabling it prior to initial OpenAL context creation and reloading the sound engine when toggled in-game.
4. **Remote Player Footsteps, Blocks & Combat Synthesis (`RemoteFootstepTracker`, `RemoteActionTracker`):**
   - Synthesize material-accurate footsteps and sprint-jump landings for tracked `RemoteClientPlayerEntity` instances moving between `15` blocks and `Footstep Range` (beyond the server's 16-block sound packet radius), skipping sneaking, spectating, flying, dead, and non-tab-list NPC/bot entities with server-packet deduplication and an 8-player/tick crowd cap.
   - Synthesize distant block placements & breaks (`ClientWorld.setBlockStateFromPacket` when near a real remote player), player hurt sounds (`EntityEventS2CPacket` event `2`), and projectile/TNT launches (`AddEntityS2CPacket` for arrows, fireballs, primed TNT) beyond 15 blocks with server-sound deduplication and cooldowns.
5. **Distant Explosion Detection (`DistantExplosionTracker`):**
   - Synthesize distant muffled `random.explode` audio for detonating `PrimedTntEntity` (`fuseTimer <= 2`) or `EXPLOSION_HUGE`/`EXPLOSION_LARGE` particle bursts beyond vanilla's server packet radius (`>= 54` blocks) when no matching explosion sound was recently played nearby.
6. **Testing:**
   - Include `MixinTest` (Mixin audit) and JUnit 5 unit tests covering sound classification, strict distance monotonicity, 16m/far EFX LPF calibration, block/floor occlusion, pearl floor volume, remote walk/jump/sneak/teleport tracking, and remote block/hurt/explosion deduplication.
