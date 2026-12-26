<h1 align="center">
  <img src="logo.png" width="128" height="128" alt="">
  <br>
  VulkanMod Next
</h1>

<p align="center">
  <b>Minecraft draws its world with Vulkan instead of OpenGL.</b><br>
  More frames at high render distances, a menu of effects you assemble yourself,<br>
  and the performance settings the game never had.
</p>

<p align="center">
  <b>1.12.2</b> is the main release (0.11.0) with Vulkan rendering, ray-traced shadows, and Full Compute Path Tracing.<br>
  <b>1.16.5</b> port is not ready for 0.11.0 yet (the older build in <code>1.16.5/</code> has terrain, water, entities, particles, presets, and post-processing without ray tracing).
</p>

<p align="center">
  <a href="https://www.curseforge.com/minecraft/mc-mods/vulkanmod-next"><img src="https://cf.way2muchnoise.eu/full_1624664_downloads.svg?badge_style=flat" alt="CurseForge"></a>
  <a href="https://github.com/VLOD-ZDOV/VulkanMod-Next/releases"><img src="https://img.shields.io/github/downloads/VLOD-ZDOV/VulkanMod-Next/total?style=flat&logo=github&label=GitHub" alt="GitHub downloads"></a>
  <img src="https://img.shields.io/badge/Minecraft-1.12.2-brightgreen?style=flat" alt="Minecraft 1.12.2">
  <img src="https://img.shields.io/badge/Minecraft-1.16.5-brightgreen?style=flat" alt="Minecraft 1.16.5">
  <img src="https://img.shields.io/badge/licence-LGPL--3.0-blue?style=flat" alt="LGPL-3.0">
</p>

---

## Get it

| | |
|---|---|
| **[CurseForge](https://www.curseforge.com/minecraft/mc-mods/vulkanmod-next)** | the published build |
| **[Releases](https://github.com/VLOD-ZDOV/VulkanMod-Next/releases)** | the same jars, and the alphas that go out ahead of them |

Everything below describes the **1.12.2** build — the one that works today and the one worth
installing. Work on it carries on; it is not a final version, and the alphas are where it
goes first.

**You also need [MixinBooter](https://www.curseforge.com/minecraft/mc-mods/mixinbooter) 10.7
or newer in your mods folder.** No launcher installs it for you, and without it the game
stops during coremod discovery on `ClassNotFoundException: zone.rong.mixinbooter.IEarlyMixinLoader`.

---

## What it is

The game still owns the window and the OpenGL context. This mod mirrors vanilla's chunk
geometry into Vulkan, draws the world's blocks and its creatures there, and hands the colour
and the depth back into the game's own frame through shared GPU memory — so both halves line
up, and everything this mod does not draw is drawn exactly as it always was.

If Vulkan is missing, the driver is old, or the two graphics cards in a laptop disagree, the
game renders the way it always did and the log says why.

**Named after VulkanMod, and not a port of it.**
[VulkanMod](https://github.com/xCollateral/VulkanMod) is a Fabric mod for 1.17 and later that
replaces the game's renderer outright. This one is written for Forge 1.12.2, leaves the game
holding its window and its OpenGL context, and draws the terrain in Vulkan beside it. **No code
is shared between the two.** What was taken is the idea, and a reading of that project's public
release notes: where a fault it had fixed could exist here too, this code was checked for it
rather than copied from theirs.

---

## What you get

**More frames**, most of all at high render distances and on ordinary screens. The savings are
in work the game does per chunk rather than per pixel, so they grow with the distance and
shrink as the window grows: at 1080p and thirty-two chunks this draws about five times the
game's own rate, at 4K about three and a half.
→ [the numbers, at four screen sizes](BENCHMARKS.md) · [what shipped when](ROADMAP.md#done)

**Hardware Ray Tracing & Full Compute Path Tracing (RT cores).** Real hardware-accelerated
ray tracing using GPU RT cores via `VK_KHR_acceleration_structure` (BLAS/TLAS) and
`VK_KHR_ray_query` (not software or screen-space emulation; requires NVIDIA GeForce RTX 2000+,
AMD Radeon RX 6000+ / RDNA2+, or Intel Arc). Includes alpha-tested foliage shadows, Temporal ReSTIR DI for
torches and lava, multi-bounce global illumination (1 to 6 bounces), world-locked
water/ice/glass reflections and refractions, procedural sunlit clouds, Split Direct/Indirect
SVGF denoising, and five curated looks (**Natural**, **Golden Hour**, **SEUS PTGI**,
**Complementary**, **BSL Soft**).

<details>
<summary><b>Screenshots (Full Path Tracing)</b> — click to expand</summary>

<p align="center">
  <img src="screenshots/pt-01.png" alt="Path Tracing 1"><br>
  <img src="screenshots/pt-02.png" alt="Path Tracing 2"><br>
  <img src="screenshots/pt-03.png" alt="Path Tracing 3"><br>
  <img src="screenshots/pt-04.png" alt="Path Tracing 4"><br>
  <img src="screenshots/pt-05.png" alt="Path Tracing 5"><br>
  <img src="screenshots/pt-06.png" alt="Path Tracing 6"><br>
  <img src="screenshots/pt-07.png" alt="Path Tracing 7"><br>
  <img src="screenshots/pt-08.png" alt="Path Tracing 8"><br>
  <img src="screenshots/pt-09.png" alt="Path Tracing 9">
</p>

</details>

**Effects with a slider each.** Waves, reflections, refraction, bloom, occlusion, swaying
grass, god rays, ray-traced shadows, a round sun and moon. Every one off by default, and
every one a row in a menu rather than a zip to load — turning one on costs a frame, not a
recompile. → [the full list](ADVANCED.md#what-it-draws-in-full)

**Dynamic lights.** A torch in your hand lights the world. So does one you dropped, and a
mob that is on fire. No chunk is rebuilt for it.

**The settings 1.12.2 never gave you.** Entity draw distance, animated-texture control, a
background framerate cap, render distance to 64 chunks, hold-to-zoom, world render scale
(50-100%), smart leaves, particle frustum culling and cap, sign text distance, and
OpenGL facing-group culling when running without Vulkan.
→ [all of them](ADVANCED.md#settings-that-are-not-effects)

**It steps aside rather than fighting.** Another renderer in the folder, a driver without an
extension, a model built some way this mod does not understand: each one is a fallback, not
a crash. → [when a pack fights back](ADVANCED.md#when-a-pack-fights-back)

Open the menu at **Options → Video Settings → VulkanModNext Settings…**, or press **F6**.
Every row states what it costs on your processor, your graphics card and in video memory
separately, because which of the three you are short of decides whether a setting helps you
at all. Nine presets do the choosing if you would rather not: **Stable**, **Beautiful**,
**I have NASA PC**, **Golden Hour**, **Cold Front**, **Soft Film**, **Balanced**, **Performance**, and **Potato**.

---

## Where it is known to run

|              | Windows | Linux | macOS |
|--------------|:-------:|:-----:|:-----:|
| **NVIDIA**   | ✅ run  | ✅ run | ❌ |
| **AMD**      | ✅ run  | ✅ run | ❌ |
| **Intel**    | ⚠️ untried | ⚠️ untried | ❌ |

✅ run — exercised deliberately, not assumed. AMD and NVIDIA are **not the same path**: where
a card cannot hand its depth back in the format the game keeps, this mod hands it over through
a shader instead. That second path is easy to get wrong and hard to notice, so it is tested on
purpose rather than hoped for.

⚠️ untried — no reason it should not work, nobody has reported either way. If you are on one,
a bug report with the diagnostics file is genuinely useful.

❌ — macOS is out of scope. MoltenVK would supply the Vulkan half, but the frame sharing
between the game's OpenGL context and the Vulkan renderer has no implementation there:
Apple's OpenGL is frozen at 4.1 and never gained the external memory extensions this
mod needs.

---

## Other optimisation mods

| | | |
|---|:---:|---|
| **Phosphor**, **Alfheim** | 🟢 | Lighting engines. They work on the world, this works on the picture. Keep them. |
| **FoamFix**, **LoliASM / CensoredASM** | 🟢 | Memory. Nothing in common with this. |
| **VintageFix** | 🟢 | Resource and model loading, before a frame is ever drawn. |
| **BetterFps**, **Clumps**, **FastFurnace**, **AI Improvements**, **RandomPatches** | 🟢 | Server-side and tick-side work. Untouched by any of this. |
| **Particle Culling**, **Chunk Pregenerator**, **RoughlyEnoughIDs** | 🟢 | Run alongside; all three are in the pack below. |
| **OptiFine** | 🟡 | Replaces the same part of the game. The Vulkan renderer does not load; its settings and speed options stay. |
| **Shaders Mod** (the old GLSL one) | 🟡 | Same as OptiFine, same outcome. |
| **Celeritas**, **Actinium** | 🟡 | Sodium ports — a second terrain renderer. This one steps aside. |
| **Nothirium** | 🟡 | Rewrites the chunk rendering engine. This one steps aside. |
| **Vintagium**, **Relictium**, **Neonium** | 🟡 | A Sodium port and two forks of it. Same story, same outcome. |
| **Vulcanizator** | 🟡 | A second Vulkan renderer, and it takes over presentation as well. This one steps aside. |
| anything else | 🔴 | **None known.** No mod has yet been found that cannot be in the folder at all. |
| **All the Mods 3 Remix** — around **340 mods** | 🟢 | Loads, draws its world through this renderer, on the Beautiful preset with every effect on. Confirmed, not assumed. |

🟢 runs alongside, nothing to do · 🟡 the Vulkan renderer stands aside and the rest of the mod
stays · 🔴 cannot be installed together

Standing aside is automatic and silent. You keep the settings screen, the draw distances, the
background cap, the zoom and every speed option — you just do not get the Vulkan terrain,
because two renderers cannot own the world between them. One this build has not heard of can
be named by hand in `config/vulkanmodnext-standaside.txt`.

---

## Requirements

- Minecraft **1.12.2** with Forge 14.23.5.2857 or compatible, or **Cleanroom** — both tested
- **MixinBooter 10.7 or newer**, installed by hand
- A 64-bit **Vulkan driver** on Windows or Linux
- For the terrain path, matching external-memory and semaphore extensions on both sides:
  `GL_EXT_memory_object_fd` / `GL_EXT_semaphore_fd` with `VK_KHR_external_memory_fd` /
  `VK_KHR_external_semaphore_fd` on Linux, and the `_win32` variants of the same four on
  Windows. The right pair is chosen for the host automatically; without them the mod loads
  safely and leaves terrain to OpenGL.
- One graphics card doing both halves. On a machine with two, the mod compares device UUIDs
  at startup and stays on vanilla rendering if they differ, naming both in the log.

---

## Honest limits

This is not a drop-in OptiFine replacement, and it is not finished.

- **Not every effect reaches everything.** The ones that run over the finished picture —
  occlusion, contact and cloud shadows, god rays, grading — reach creatures, particles and
  other mods' content for free. The rest are worked out while the blocks are drawn and stop
  there: a burning creeper does not glow, because what glows is recorded per block while a
  chunk is built and a creeper is not a block.
- **A mod that builds its creatures with its own drawing code** rather than out of the game's
  model parts is left to the game, as are chests, signs and machines.
- **Screen reflections reflect what is on the screen** — nothing off the edge of the frame,
  nothing hidden behind something nearer. Treat this one as unfinished.
- **Chunk building dominates the frame while you move** at high render distances. Standing
  still is much faster than turning, and that is the game's own work rather than this mod's.
- **No connected textures, and no shader pack support.**

---

## The game stopped after adding another mod

Some mods change the same parts of the game this one does. When that happens, this mod turns
off its own part that collides and keeps the rest.

- **Start the game a second time.** On 1.16.5 the first launch usually keeps going without the
  colliding part. If it stops instead, the part is now written down and the second launch
  starts without it. On 1.12.2 the first launch stops and the second one starts without it.
- **What was turned off stays off** until you delete the file below. On 1.16.5 a new version
  of this mod also clears it by itself and tries again.
  - 1.16.5: `config/vulkanmodnext-patches.properties`
  - 1.12.2: `config/vulkanmodnext-patches.cfg`, or **Settings → Advanced → Diagnostics →
    Class Patches** in the game
- **If the colliding part is the renderer itself**, the mod stands aside completely and the
  game draws the way it does without it. It is still installed and does nothing until the
  file is deleted.
- Either way, the log says which part and why. Please report it with `logs/latest.log` and
  that file, so the collision can be fixed rather than only avoided.

## Something looks wrong

**Send one file: `logs/latest.log`.** Play for about a minute with the world visible first;
that is the whole of the preparation.

A picture that comes out wrong has a handful of causes that look identical on screen — the
world never arrived, a copy the driver refused, a pass that stood down, an effect that graded
it away. So the renderer reads back a pixel of its own frame at three points and writes what
it found, in plain numbers, into that file, unasked and whatever the settings are. Those
numbers separate all four before anyone has to ask you anything.

Going further is optional: turn on **Ultra Logging** and send
`logs/vulkanmodnext-diagnostics.log` as well. → [what else is in there](ADVANCED.md#diagnostics)

---

## More

| | |
|---|---|
| [BENCHMARKS.md](BENCHMARKS.md) | frame rates against the game's own renderer and the other renderer replacements, with the method |
| [howItWork.md](howItWork.md) | how the renderer is built: what a chunk goes through, how a frame is put together, what happens when it fails |
| [ROADMAP.md](ROADMAP.md) | what is [done](ROADMAP.md#done), [planned](ROADMAP.md#planned) and [not planned](ROADMAP.md#not-planned) |
| [CHANGELOG.md](CHANGELOG.md) | every release, in detail |
| [ADVANCED.md](ADVANCED.md) | the full feature list, the JVM switches, building, diagnostics |
| [1.16.5/](1.16.5) | the 1.16.5 build |
| [Issues](https://github.com/VLOD-ZDOV/VulkanMod-Next/issues) | bugs and requests |

---

## The 1.16.5 build

In this repository under `1.16.5/`, and attached to the
[releases](https://github.com/VLOD-ZDOV/VulkanMod-Next/releases) as
`vulkanmodnext-1.16.5-<version>.jar`. It needs Forge 36 and nothing else: no MixinBooter, and
the Vulkan bindings the game does not ship are inside the jar.

What it includes:

- the terrain, water, creatures, particles, rain and snow are drawn by Vulkan, on by default;
- HDR framing, material tags, dynamic lights, all eight presets, low-end optimization controls
  (render scale, smart leaves, particle cap, sign distance), seven menu languages, and automatic
  mixin quarantine;
- the 1.12.2 build's settings for the game itself (fog, time and weather, zoom, frame graph,
  render distance past 32, chunk build threads) and the CPU savings that apply to this
  version's engine.

What it cannot do: **ray tracing**, nor the settings built on it. The Vulkan bindings this
version of the game ships are older than ray tracing in Vulkan, and they are the ones the game
loads. The menu says "not on 1.16.5" rather than "not yet".

A part of it that collides with another mod is switched off rather than stopping the game;
see [The game stopped after adding another mod](#the-game-stopped-after-adding-another-mod).

Two things about it are better than the 1.12.2 build, and both come from the version rather
than from us: the game is on LWJGL 3 already, so the whole two-class-loader construction is
gone, and a 1.16.5 vertex carries its own normal.

---

## Licence

GNU LGPL v3. See [LICENSE](LICENSE).
