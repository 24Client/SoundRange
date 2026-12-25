# SoundRange Feature Specification

## Goal
Build a standalone Minecraft `1.8.9` Ornithe client mod (**SoundRange**) with OneConfig v1 configuration that overhauls spatial audio using real-world psychoacoustic depth cues (perceptual inverse-distance decay, air-absorption low-pass filtering with loudness compensation, open-air Direct-to-Reverberant Ratio reverb, logarithmic floor/wall occlusion, remote player action synthesis, and binaural HRTF) for competitive multiplayer without excess audio clutter.

## Requirements
1. **Psychoacoustic Distance Model (`SoundRangeEngine`):**
   - Classify 1.8.9 sound events into 5 tiers: `MAP_WIDE` (`220` blocks default), `LOUD_COMBAT` (`72` blocks), `FOOTSTEPS` (`44` blocks), `LOCAL_ACTION` (`44` blocks), and `EXEMPT` (UI, music, jingles, pickup pops, XP orbs, villagers, ambient loops, unrecognized sounds — untouched vanilla).
   - Use a perceptual inverse-distance curve `(ref / d)^p` (`p ≈ 0.76–0.78`, `ref = 4.5` blocks for footsteps/local, `5.0` for combat, `10.0` for explosions) with a smoothstep fade-out window over the final 28% of range so `0–4.5` blocks stays at full crisp volume, `16–30` blocks remains clearly audible, and far range fades smoothly to silence.
   - Keep the local player's own footsteps, block placing/breaking, drinking/eating, and own ender pearls untouched vanilla, and keep a configurable `Distant Pearl Floor` (`15%` default) for map-wide `mob.endermen.portal`.
2. **Air-Absorption LPF, Loudness Compensation, Open-Air Reverb & Occlusion (`SoundRangeOpenAL`, `SoundOcclusion`, SoundFix Mixins):**
   - Map warm, physically-inspired log-Hz cutoff frequencies into OpenAL Soft's `AL_FILTER_LOWPASS` (`AL_LOWPASS_GAINHF = fc / sqrt(fc^2 + 5000^2)`) with gentle broadband makeup gain so muffling signals distance without crushing audibility.
   - Drive a shared OpenAL EFX `AL_EFFECT_REVERB` outdoor auxiliary bus (`AL_AUXILIARY_EFFECT_SLOT`, ~55 ms late pre-delay, dark `0.25` HF decay ratio) via per-channel `AL_AUXILIARY_SEND_FILTER`: `0%` wet up close, scaling smoothly with distance so Direct-to-Reverberant Ratio provides subconscious depth perception.
   - Compress straight-line solid-block occlusion logarithmically (`ln(1 + 1.15 * rawOcclusion)`) so a player 4–6 blocks away behind a wall or above/below a floor stays clearly audible yet warmly muffled.
   - Clean up direct and auxiliary send filters on `Channel.destroy()` and reset EFX/reverb state on OpenAL context reload/destroy.
3. **Binaural Audio (HRTF) Sync (`SoundFixCompat`):**
   - Sync `Binaural Audio (HRTF)` OneConfig toggle (default ON) with SoundFix's OpenAL Soft HRTF engine (`hrtfEnabled`).
4. **Remote Player Footsteps, Blocks, Combat & Distant Explosions (`RemoteFootstepTracker`, `RemoteActionTracker`, `DistantExplosionTracker`):**
   - Synthesize block-accurate footsteps, sprint-jump landings, block placements/breaks (near real remote players), PvP hits (`EntityEvent` 2), projectile/TNT spawns (`AddEntity`), and beyond-64b explosions (`PrimedTntEntity` fuse / `EXPLOSION_HUGE`/`LARGE` particles) with strict server-sound deduplication and anti-noise guards.
5. **Procedural Projectile Flight Audio & Physics Doppler (`ProjectileSynth`, `ProjectileAcoustics`, `ProjectileAudioManager`):**
   - Synthesize seamless 44.1 kHz 16-bit mono PCM looping OpenAL buffers using a shared aerodynamic air-whoosh base layer across arrows, fireballs, and ender pearls, RMS-matched and mixed with soft-compressed vanilla overlays (`sounds/portal/portal.ogg` dominant on ender pearls; `sounds/fire/fire.ogg` + flame roar dominant on fireballs, selecting the loudest active 2.0s window from each clip) via `ResourceManager` + `JOrbisAudioStream` with graceful procedural fallback.
   - Track flying projectile displacement/velocity on client tick (guarding against `NaN` entity coordinates/velocities) and extrapolate at render frame rate (`SoundEngine.updateSource`) for silky-smooth HRTF panning and classical acoustic Doppler pitch shift ($c / (c + v_{\text{rel}})$, $c = 343\text{ m/s}$), with broader acoustic presence for fast arrows and balanced RMS base gains (`Projectile Volume` default `40%`, `Projectile Hearing Range` default `48` blocks).
6. **Testing:**
   - Include `MixinTest` and JUnit 5 tests covering tier classification, full crisp 4m volume, clear 16m/30m audibility with monotonic decay/LPF/reverb cues, close floor/wall occlusion audibility, pearl floor volume, remote walk/jump/sneak/teleport tracking, server-sound deduplication, procedural PCM synthesis, and Doppler pitch shift.
