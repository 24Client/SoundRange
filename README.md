# SoundRange

Client-side Minecraft `1.8.9` (Ornithe) mod that overhauls spatial sound distance, low-pass muffling, block/floor occlusion, remote player footsteps & actions, and binaural directional audio for competitive multiplayer.

## Features
- **Tiered Sound Range & Monotonic Distance Decay:** Extends audible range selectively with a shifted inverse-distance curve so close sounds are always louder and clearer than mid-range or far sounds:
  - **Loud & Map-Wide (`200` blocks default):** Explosions (`random.explode`), ender pearls (`mob.endermen.portal`, with configurable minimum floor volume), thunder, dragon/wither cues.
  - **Combat & Projectiles (`64` blocks default):** Fireball launches, TNT fuses, bow shots/hits, glass shatters, water splashes, big falls, and golem/silverfish/blaze cues.
  - **Footsteps & Movement (`38` blocks default):** Block footsteps (`step.*`) and landings while keeping your own footsteps at vanilla volume.
  - **Local Actions (`38` blocks default):** Block placing/breaking (`dig.*`), PvP hits (`game.player.hurt`), potions/eating, and chests.
  - **Exempt (Vanilla):** UI clicks, music, note block jingles, item pickup pops, XP orbs, bow hit dings, and shopkeeper villager sounds stay untouched.
- **Frequency-Calibrated Distance Muffling (OpenAL EFX):** Maps log-Hz cutoff frequencies into OpenAL Soft's `AL_FILTER_LOWPASS` so close sounds stay crystal clear, ~16-block sounds are audible yet distinctly muffled, and far sounds roll off deeply as they fade out.
- **Block & Floor Occlusion:** Lightweight line-of-sight solid-block raycast muffles and gently damps sounds passing through floors and walls so players below you or behind cover never sound right next to you.
- **Remote Player Footsteps, Blocks & Combat:** Synthesizes footsteps, sprint-jump landings, block placements/breaks, PvP hits, and bow/fireball/TNT launches for visible players beyond the server's 16-block sound packet radius, with strict server-packet deduplication and anti-noise guards.
- **Distant Explosion Detection:** Triggers distant muffled explosion audio when primed TNT detonates or explosion particles appear beyond vanilla's 64-block packet radius.
- **Binaural Audio (HRTF):** Exposes and syncs SoundFix's OpenAL Soft HRTF directional audio directly from OneConfig.
