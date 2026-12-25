# Genomeia Mod Loader — journal

2026-12-24 — Intake: user asked to scan Genomeia for post-birth mutation code (done, see
genomeia-lab MODLOG), then "make a mod loader for this game".

Recon:
- `um scan C:\Users\abdul\Downloads\genomeia-windows`: Java, no anti-cheat, no loaders.
- Install layout: `Genomeia.exe` (JNI launcher) + `runtime\` (Java 21.0.10, modules list has
  NO java.instrument, no java.exe in runtime\bin) + `app\Genomeia.json`
  {classPath:[Genomeia-0.2.4.jar], mainClass:io.github.some_example_name.lwjgl3.Lwjgl3Launcher,
   runOnFirstThread, useZgcIfSupportedOs, useMainAsContextClassLoader:false, vmArgs:[]}.
  Exe strings confirm it parses classPath/mainClass/vmArgs/args.
- Route chosen: classpath-shim main class named in Genomeia.json + transforming
  (child-first for io.github.some_example_name.*) URLClassLoader + ASM. No agent
  (impossible on bundled runtime), no editing game jar. Portable launcher uses system JDK.
- KB: `um kb search genomeia` — no hits (first note opportunity).

Build: project at C:\Users\abdul\genomeia-modloader (own folder, outside universal-modder repo).
Loader API: GenomeiaMod / ModContext / ClassTransformer / TransformerRegistry.
Example mods: hello-mod, mutation-logger (MutateManager.mutateCell + CellSystem.genomicTransformations).
Compiled --release 21 so jars run on bundled runtime 21 and system JDK 25.

Next: dry-run verification, portable launch test, then ask user before installing into game folder
(AGENTS.md: ask first before installing loaders into game folders).

2026-12-24 — Built OK (loader + hello-mod + mutation-logger). Dry-run: 2 mods loaded, 2 transformers
registered, MutateManager+CellSystem transformed (applied=1 each), exit 0.
First real launch exposed bug: game NPE on CodeSource.getLocation() (null) for classes defined by
TransformingClassLoader#defineClass without a ProtectionDomain. Fixed: defineClass with a per-jar
CodeSource ProtectionDomain. Rebuilt, dry-run still OK.
Real launch test against a COPY of the game in genomeia-lab\game-test (real install untouched;
user's own Genomeia.exe PID 31380 from 09:06 was running at the time and was NOT killed;
only test java PID 30320 was terminated via `um win kill 30320`. The pre-existing exe instance
was no longer present at the final check - not killed by us):
- Log: MutateManager + CellSystem loaded with transformers applied in the live launch.
- MutationLoggerHooks fired: genomicTransformations call count passed 340,000 in ~30 s
  (menu background simulation), throttled log in mods\data\mutation-logger\mutations.log.
- Screenshot via um win shot (java.exe window "Genomeia"): main menu rendered over live simulation.
VERIFIED: loader works end-to-end portable (system JDK 25, jars --release 21).
Pending: user decision on installing into the real game folder via Install-ModLoader.ps1
(edits app\Genomeia.json with backup; exe/JNI route uses bundled Java 21) + exe-launch verification.

2026-12-24 — User approved install. Backed up settings/+session/ + Genomeia.json to
genomeia-lab\backup-pre-modloader-20261224-113142, ran Install-ModLoader.ps1:
genomeia-modloader.jar -> game root, example mods -> mods\, Genomeia.json mainClass=BootstrapMain,
classPath prepended. First exe launch exited instantly with no mod log.
Cause: PowerShell 5.1 Set-Content -Encoding UTF8 wrote a BOM (EF BB BF); the launcher's JSON
parser rejects it. Fixed installer (both install and uninstall paths) to use
[IO.File]::WriteAllText with UTF8Encoding($false). Re-ran install (existing .bak kept pristine).
Exe launch (PID 26504, left running at menu for the user): both mods loaded on bundled Java 21,
MutateManager+CellSystem transformed, hooks counting (330k+ genomicTransformations calls in ~25 s),
screenshot confirmed menu. Logs: <game>\mods\genomeia-modloader.log,
<game>\mods\data\mutation-logger\mutations.log.
Note: the user's pre-existing Genomeia.exe session (09:06) ended at 11:30:34 (session\console.log)
during testing; we only ever killed our own test java PID 30320. Field-note worthy gotcha: BOM.

2026-12-24 — Standalone Swing manager GUI added (modloader:gui.ModLoaderGui + GenomeiaModLoaderGUI.bat):
enable/disable by .jar<->.jar.disabled rename, add/remove mod, install/uninstall (BOM-free json edit),
launch game, live log tail, config persistence. Self-test PASS (scan/parse/toggle/install/uninstall on
a fake game dir). Screenshot verified (mods listed, Installed status). Layout bug fixed: log panel was
evicted by PAGE_END status bar; moved both into a CENTER wrapper panel.

2026-12-24 — User clarified: GUI *in the game*. Built in-game overlay:
- New api.ModRuntime (loaded-mod registry + enabled flags + transformer count), shared by loader/mods/GUI.
- AsmHooks.methodExitHookFor + ModContext.registerMethodExitHook (callback before every RETURN).
- Bootstrap registers exit hook on io.github.some_example_name.old.game.MyGame.render()V ->
  genomeia.modloader.ingame.InGameGui.onRenderEnd, registers loaded mods in ModRuntime, calls InGameGui.init.
- InGameGui: libGDX ShapeRenderer+SpriteBatch/BitmapFont panel drawn post-frame; F8 toggles visibility
  (Gdx.input.isKeyJustPressed); click rows toggle ModRuntime flags; shows FPS/mods/hooked count + log tail;
  lazy GL init; any Throwable disables overlay instead of crashing the game. Start-visible for tests via
  -Dgenomeia.ingameGuiStartVisible=true or GENOMEIA_INGAME_GUI_SHOW=1.
- Example mutation-logger hooks now return early when ModRuntime.isEnabled("mutation-logger") is false.
- build.ps1 compiles loader against Genomeia-0.2.4.jar (libGDX classes for the overlay); -GameJar param.
Verified: dry-run targets=3 incl. MyGame transformed; portable test-copy launch screenshot shows overlay
(FPS 75, mods 2 (2 enabled), hooked classes 3, both mods [x], log tail); then installed updated loader +
mods into the real game (Install-ModLoader.ps1 -Force) and exe-launch screenshot (GENOMEIA_INGAME_GUI_SHOW=1)
shows the same overlay on the bundled Java 21 runtime. Test instances killed by exact PID
(standalone GUI 31152, portable java 30188, exe 21268). Normal launches: overlay hidden until F8.

2026-12-24 — In-game GUI v2 restyle to match the game UI + persistent Mods button.
Palette sampled from the game's VisUI skin atlas (com/kotcrab/vis/ui/skin/x2): window #252526,
button up #333333, button over #3E3E42, accent/button-down vis-blue #1BA1E2, blue-over #008FD4.
Fonts: MyGame's own GenomeiaSans BitmapFonts (large/medium/small/button) grabbed reflectively via a
new pass-this exit hook (AsmHooks.methodExitHookForThis, callback onRenderEnd(Object)); original font
scales captured and restored every frame (shared font objects must not keep overlay scales).
Rendering: generated SDF rounded-rect texture drawn nine-slice via SpriteBatch (no alpha-overlap seams),
drop shadow, 1px border, section labels, alternating/hover mod rows, blue checkbox with drawn tick,
inset log box, X close button, fade+slide open animation. Persistent "Mods" button bottom-right
(always drawn, blue while open) toggles the panel; F8 and X also toggle/close. Click priority:
Mods button > close > rows. Any Throwable still disables the overlay instead of crashing the game.
Verified: dry-run; portable hidden-state screenshot (Mods button only, bottom-right); portable visible
screenshot (panel matches menu buttons, labels unclipped after spacing fix); installed to real game
(-Force) and exe hidden-state screenshot shows only the Mods button. Test PIDs killed by exact PID
(14032, 15680, 8328, exe 18180). Click/F8 input paths are polling code, not driven in tests (start-visible
flag used for screenshots instead, per ask-before-driving-input rule).

2026-12-24 — User report with simulation screenshot: in-game GUI panel scaled up/clipped at top in
simulation, Mods button missing in sim. Root cause: SpriteBatch projection is fixed when the batch is
created (menu window size); entering simulation resizes the window, and every draw used the new
Gdx.graphics width/height with the stale projection, so the panel scaled up/off-screen, the Mods button
landed off the right edge, and click rects misaligned with drawn widgets.
Fix: InGameGui.syncProjection() tracks Gdx.graphics size each frame and batch.setProjectionMatrix(
ortho2D(0,0,w,h)) on change. Verified with a real mid-session resize of the portable test instance
(SetWindowPos 1600x900 after startup at menu size): post-resize screenshot shows the full panel on-screen
and the Mods button in the bottom-right corner. Tick strokes also thinned. Updated loader jar installed
into the real game (SHA256 matches dist); the user's already-running exe session keeps the old code in
memory until relaunched.

2026-12-24 — Random Mutation mod + loader settings framework.
Loader: api.ModRuntime settings registry (BOOLEAN/SLIDER, clamped, persisted per mod to
mods/data/<id>/settings.properties, restored after onLoad), ModContext register/get settings,
AsmHooks.methodEntryHookForThisWithArgs + ModContext.registerMethodEntryHookWithThis,
Bootstrap setSettingsDir/loadSettings. In-game GUI renders settings under each mod row:
checkbox rows + draggable slider rows (click/drag on track, value label with unit), saved on change.
Mod (example-mods/random-mutation): entry-hook-with-this on MutateManager.mutateCell(II)V.
Once per (organ,cell,stage,generation): if enabled (row toggle + boolean setting) and
rand < chance (slider, default 10%), injects a random Action via reflection into the cell's
CellAction (mutate: random safe type + palette colour + random angle, cost 2.0; divide: new cell
id 1_000_000+, random type/colour/angle, physicalLink {parentGenomeId: cloned template LinkData},
cost 3.0), clears the in-this-stage flag, pushes the matching *_ALIVE_CELL_ACTION_COUNTER command.
Skips dormant zygotes and cells with a genome-planned action of the same kind. Any Throwable in the
callback disables the mod once (no game crash from the callback itself).
Verified: build (3 mods), dry-run (settings registered, MutateManager transforms=2), GUI screenshot at
chance=100 (persisted file loaded: slider full, "restored … setting values"; boolean true/false parsing
in loadSettings was fixed after the manual test file used "true"), installed into real game mods\
(random-mutation.jar copied by installer) + dry-run against installed game copies OK (mods=3).
NOT yet exercised live: the random mutate/divide application inside a growing organism - menu
background organisms are already grown up so mutateCell never fires there (diagnostic hook-call counter
printed nothing in menu tests), and the user declined automated menu-driving and will test manually in
a simulation/editor growth session. Test settings file (chance=100) was removed; defaults restored (10%).

2026-12-24 — Random Mutation mod: weight feature + origin exclusion + Producer/disconnect scope.
- Weight slider registered (0..100, default 10) on RandomMutationMod; in-game GUI renders it under the mod row;
  mods/data/random-mutation/settings.properties has enabled=1.0, chance=100.0, amount=10.0, weight=5.0 (test)
  with default weight=10.
- RandomMutationHooks.onMutateCell rewritten:
  * stage dedup (one roll per organ per growth stage) then weight-cap gate:
    cap=getWeightCap() (round(weight setting)); return if getOrganUsedWeight(organ) >= cap;
    then chance roll.
  * Event loop: pre-decide doDivide per candidate = hasReusableGenomeId(organ) &&
    RNG.nextDouble()*3 < 1.0 (divide 1/3 chance); cost = divide?1:2 (mutate=2);
    skip candidate if cost > remaining budget; applyRandomEvent rewritten to take doDivide,
    returns 1 (divide) / 2 (mutate) / -1 (no action); caller consumes weight only if
    actual>0 && used+actual <= cap; divide falls back to mutate when no reusable dead genome id.
  * per-organ used weight tracked in organUsedWeight/organUsedWeightGenome (reset when organ slot
    reused by another genome via genomeIndexArr check).
- pollReusableGenomeId refactored into deadPoolForOrgan(int) (returns pool, refreshes tracking) +
  hasReusableGenomeId(int) (peek) + pollReusableGenomeId (polls).
- Origin-exclusion rule:
  * UserCommandManager.push (player tap, origin "player") and pushInternal (producer/disconnect,
    origin "internal") entries enqueue a FIFO tapOriginQueue marker; applyCommand consumes it.
  * OrganismSpawner.spawn entry/return hooks record caller stack + genomeIndex/genomeName per organ.
  * isPlayerPlaced(organ): tap-player -> exclude (return true); tap-internal -> mutate (false);
    WorldCommandsManager -> exclude only if in SimulationData.getScriptedOrganIndices (scripted);
    Producer caller -> mutate (false); any other direct spawner -> exclude (true).
  * spawn() logs include placed genome name via genomeManager.getGenomes()+getName.
- Dead-id divide reuse kept: divide reuses a dead cell's genome slot (deadPoolForOrgan), falls back
  to mutate when no slot free.
- Settings debug log line prints weight=... via runtime.getSliderSetting(MOD_ID,"weight",10.0d).
- Verified: build OK; dry-run mods=3 targets=5 transformsApplied=9; settings restored count=4
  after adding weight. Installed updated random-mutation.jar (now matches build) + genomeia-modloader.jar
  into real game C:\Users\abdul\Downloads\genomeia-windows\ (both synced, SHA256 match).
- NOT yet live-tested: mutate/divide events + weight accounting inside a growing organism.
- Test attempts (genomeia-lab\sim-loop15, game-test dir):
  * Mod loaded: weight=5.0 restored; debug prints weight=5.0; origin exclusion working — random-mutation
    applied 0 mutations to player-placed Antestor organisms (27 mutateCell hook calls from mutation-logger,
    0 random-mutation success lines).
  * Blocker: default selected genome is Antestor (genomeIndex=0), not PrimitiveAlgae (genomeIndex=13).
    Clicks at (80,80) placed Antestor. Genome list (SimulationScreen.showGenomeList / GenomeListDialog,
    button.selectGenome via rebuildMenu) exists but its screen coords use Vis table layout (not absolute),
    so click target not yet determined. loop13 (previous run) had PrimitiveAlgae pre-selected by default
    in that world save.
  * Fix applied (not yet live-tested): onSpawnEntry forces SimulationData.currentGenomeIndex=13
    (PrimitiveAlgae) on first spawn, so every subsequent tap uses PrimitiveAlgae; first tap may still be
    Antestor (0).
- Next: relaunch loop (game-test dir, windowed LWJGL works), click Start Simulation -> Clear Map ->
  Launch -> spam right-click food -> left-click spawn PrimitiveAlgae organism -> wait for growth; verify
  player-placed organism untouched, Producer/disconnect-born offspring mutate/divide with logs, and weight
  accounting (mutate=2/divide=1, cap stops events once used>=cap).
