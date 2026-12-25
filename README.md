# Genomeia Mod Loader

A mod loader for **Genomeia 0.2.4** (`Genomeia-0.2.4.jar`, Kotlin/libGDX on Java 21).

The game's exe is a JNI launcher: it creates an embedded JVM (its `runtime/` has no
`java.exe` and no `java.instrument` module, so a `-javaagent` loader cannot work) and
reads `app/Genomeia.json` for `classPath`, `mainClass` and `vmArgs`. This loader uses
exactly that: it installs itself as the `mainClass`, then launches the real game main
class through a **transforming classloader** (ASM) that mods can hook game methods with.

## Build

Requires a JDK 21+ on PATH (build only; output is `--release 21`).

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

Outputs in `dist\`: `genomeia-modloader.jar` (ASM merged in), `mods\hello-mod.jar`,
`mods\mutation-logger.jar`, `Launch-Modded.ps1`, `Install-ModLoader.ps1`.

## Run without modifying the game (portable)

Uses a system Java 21+:

```powershell
.\Launch-Modded.ps1            # play modded
.\Launch-Modded.ps1 -DryRun    # load mods + verify hooks transform, then exit (no game window)
```

## Install into the game (normal Genomeia.exe launches modded)

```powershell
.\dist\Install-ModLoader.ps1                  # backs up app\Genomeia.json, copies loader + example mods
.\Install-ModLoader.ps1 -Uninstall            # (from dist\) restores the backup, removes loader jar
```

Install changes only: `app\Genomeia.json` (`classPath` + `genomeia-modloader.jar` first,
`mainClass` = `genomeia.modloader.BootstrapMain`), `genomeia-modloader.jar` in the game
root, and a new `mods\` folder. Uninstall restores the original JSON; your mods stay.

Log file: `mods\genomeia-modloader.log` (next to wherever the mods folder is).

## In-game GUI (F8 overlay)

The loader draws an overlay **inside the game window**, styled after the game's own
VisUI skin (dark `#252526` window, `#333333` buttons, vis-blue `#1BA1E2` accents, and
MyGame's GenomeiaSans fonts). A persistent **Mods** button at the top-right (below the
game's own top-right buttons; blue while open, like a pressed VisUI button) opens/closes
it — **F8** and the panel's `X` button do the same. (It deliberately avoids the
bottom-right corner, where the map editor's Launch button lives.) It lists loaded mods with checkbox toggles (click a row), shows
FPS / mod count / hooked-class count, and the tail of the loader log in an inset box. Toggling is
honoured immediately by mods that check `ModRuntime.instance().isEnabled("<mod-id>")`
in their hooks (the example Mutation Logger does). Already-loaded mod classes can't be
unloaded mid-session, which is why mods must self-skip when disabled. For
screenshots/testing it can start visible with `-Dgenomeia.ingameGuiStartVisible=true`
or env var `GENOMEIA_INGAME_GUI_SHOW=1`.

There is also an optional standalone manager window (`GenomeiaModLoaderGUI.bat`, in the
project root / `dist\` / game folder after install) for enabling/disabling mods before
launch, installing/uninstalling the loader, and browsing logs. The game itself only
needs the F8 overlay.

## Writing a mod

Drop a jar in `mods\` containing `genomeia.mod.json` at the jar root and an entrypoint
class implementing `genomeia.modloader.api.GenomeiaMod` (compile against
`genomeia-modloader.jar`):

```json
{ "id": "my-mod", "name": "My Mod", "version": "1.0.0", "entrypoint": "com.example.MyMod" }
```

```java
package com.example;
import genomeia.modloader.api.*;

public class MyMod implements GenomeiaMod {
    public void onLoad(ModContext ctx) {
        ctx.log("hello from my mod, data dir: " + ctx.dataDir());
        // Hook MutateManager.mutateCell(int,int) - called for living cells while an organism grows
        ctx.registerMethodEntryHook(
            "io.github.some_example_name.old.systems.genomics.MutateManager",
            "mutateCell", "(II)V",
            "com/example/MyHooks", "onMutateCell", "()V");
        // ...or register a raw ASM transformer:
        // ctx.registerTransformer("com/badlogic/gdx/...", (className, bytes) -> bytes);
    }
}
```

Notes for mod authors:
- Game classes live in `io.github.some_example_name.*` and are loaded child-first by the
  transforming classloader, so hooks on them (e.g. `CellSystem.genomicTransformations`,
  `MutateManager.mutateCell`, `OrganManager.performOrgansNextStage`) actually apply.
  Callbacks must be public static and cheap — simulation hooks run per cell per tick.
- `ctx.registerMethodExitHook(...)` runs your callback before every `RETURN` of a void
  method (e.g. after `MyGame.render()` drew the frame — how the built-in F8 overlay works).
- Check `ModRuntime.instance().isEnabled("<your-id>")` at the top of hook callbacks so the
  in-game GUI toggle (and `ctx.isModEnabled(id)`) can disable your mod at runtime.
- `ctx.dataDir()` is a per-mod writable folder (`mods\data\<id>\`).
- System properties `genomeia.gameDir` / `genomeia.modsDir` are set before `onLoad`.
- Fallback metadata: `META-INF/services/genomeia.modloader.api.GenomeiaMod` also works
  instead of the JSON file.
- If the loader itself fails before handing over to the game, it logs and launches the
  game unmodded instead of bricking it. A crashing mod is skipped; other mods still load.

## Layout

- `src\loader\genomeia\modloader\` — `BootstrapMain` (entrypoint), `TransformingClassLoader`,
  `ModDiscovery`, `ModContextImpl`, `AsmHooks`, `LoaderLog`, the public `api\` package,
  `ingame\InGameGui` (F8 overlay drawn at the end of `MyGame.render()`), and
  `gui\ModLoaderGui` (optional standalone manager window).
- `src\example-mods\hello-mod\` — minimal mod (load + data folder).
- `src\example-mods\mutation-logger\` — hooks `MutateManager.mutateCell` and
  `CellSystem.genomicTransformations`, throttled logging to `mods\data\mutation-logger\mutations.log`.
- `src\example-mods\random-mutation\` — **Random Mutation** (see below).

## Random Mutation mod

While an organism is growing, cells of organisms that were **born in the simulation** —
from a Producer (which buds a zygote cell that disconnects into a new organism) or from
a disconnected zygote — can randomly mutate/divide. Organisms you place yourself
(left-click in simulation, editor/lab spawns) are **not** mutated.

- **Settings (in-game GUI, F8):** under the *Random Mutation* row there is an
  *Enable random mutations* checkbox, a *Mutation chance* slider (0–100%, default 10% —
  probability per organism per growth stage), a *Mutation amount* slider (1–10,
  default 1 — how many cells one successful roll affects) and a *Mutation weight* slider
  (0–100, default 10 — per-organism total budget in points). Settings persist to
  `mods\data\random-mutation\settings.properties`.
- On a successful roll it picks that many random cells of the organism; each affected
  cell is chosen with weights: **mutate** costs 2 mutation points, **divide** costs 1.
  A cell whose chosen action does not fit the remaining budget is skipped. Once the
  organism's weight reaches the cap, no more mutation can come for it.
- Each chosen cell is then turned into a random type
  (Leaf/Fat/Bone/Producer/Tail/Fin/Stem/Sticky/SuctionCup/Sucker/Pumper/Punisher/Excreta/
  TouchTrigger) with a random colour and directed angle, or **divide** it, adding a new
  cell of a random type in a random direction (linked to the parent; the game's arena
  only has slots for genome-planned cells, so divides reuse a dead cell's slot and fall
  back to a mutation when none is free).
- It injects these as genome stage actions and lets the game's own
  `MutateManager`/`DivideManager` apply them (same energy costs: mutate 2 + 0.7, divide 3;
  same stage counters), respecting any mutation/divide the genome already planned for
  that cell/stage. Fully grown organisms are unaffected (the game only runs
  mutate/divide during growth stages).
- Try it: launch the game, press F8, set the slider (e.g. 50–100%), then Start Simulation
  or open a genome in the editor — during growth you should see cells change type/colour
  and extra cells pop out. The hook also prints its first calls and each successful
  injection (`[random-mutation] mutate cell … -> Fat`) to the console/log.
- `tools\Install-ModLoader.ps1`, `Launch-Modded.ps1`, `build.ps1`.

## Troubleshooting

- "no mods loaded" — check `mods\genomeia-modloader.log`; mods need a valid entrypoint.
- Portable launch fails but exe launch works (or vice versa) — portable needs system
  Java 21+ on PATH; exe path uses the bundled Java 21 runtime.
- Hooks not firing — hook class/method descriptors must match exactly, e.g. `mutateCell` is `(II)V`.
