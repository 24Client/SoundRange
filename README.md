# SoundRange

Client-side Minecraft `1.8.9` (Ornithe) mod that overhauls spatial sound distance, psychoacoustic depth cues (perceptual inverse-distance decay, air-absorption low-pass filtering, open-air distant reverb, and block/floor occlusion), remote player audio synthesis, and binaural directional audio for competitive multiplayer.

## Features
- **Psychoacoustic Distance Model:** Combines four natural real-world distance cues so your ears read player and explosion distance subconsciously while staying clearly audible far past vanilla's 16-block cutoff:
  - **Perceptual $1/r^p$ Decay:** Full crisp volume up close (`0–4.5` blocks), smooth natural decay through mid-range (`16–30` blocks remain clearly audible), and a smoothstep fade-out tail near max range.
  - **Air-Absorption Low-Pass Filter (OpenAL EFX) with Loudness Compensation:** Warmly softens high frequencies over distance (`~1.6 kHz` at 16m, `~500–800 Hz` at 30–38m, `~210 Hz` for cross-map explosions) with gentle makeup gain so muffling shifts timbre without crushing audibility.
  - **Direct-to-Reverberant Ratio (OpenAL EFX Outdoor Reverb):** Shared open-air auxiliary reverb bus (`55 ms` late pre-delay, dark `0.25` HF decay ratio) — `0%` wet up close so nearby sounds stay tight and punchy, blooming smoothly into a spacious outdoor tail on distant footsteps, combat, pearls, and cross-map explosions.
  - **Logarithmic Block & Floor Occlusion:** Lightweight line-of-sight raycast gently damps and warmly muffles sounds through solid walls and floors without making nearby players above/below you silent.
- **Tiered Ranges & Anti-Noise Budget:** `Loud & Map-Wide` (`220` blocks default), `Combat & Projectiles` (`72` blocks), `Footsteps` (`44` blocks), `Local Actions` (`44` blocks), while UI, music, jingles, pickup pops, XP orbs, villagers, and your own close sounds stay untouched vanilla.
- **Remote Player Footsteps, Blocks, Combat & Distant Explosions:** Synthesizes footsteps, sprint-jump landings, block placements/breaks, PvP hits, projectile launches, and beyond-64b explosions using client-visible packets with strict server-sound deduplication.
- **Projectile Flight Audio & Physics Doppler (`Projectiles` category):** Synthesizes seamless procedural 3D mono flight audio directly into OpenAL Soft for flying arrows, fireballs, ender pearls, thrown items (bridge eggs, snowballs, splash potions), and falling primed TNT — with frame-rate interpolated HRTF positioning, classical acoustic Doppler shift ($c = 343\text{ m/s}$), configurable hearing range (`48` blocks default) and volume, plus full distance LPF, reverb, and occlusion.
- **Binaural Audio (HRTF):** Syncs SoundFix's OpenAL Soft HRTF directional audio directly from OneConfig.
