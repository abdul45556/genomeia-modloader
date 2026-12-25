package example.randommutation;

import com.badlogic.gdx.graphics.Color;
import genomeia.modloader.api.ModRuntime;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Hooks MutateManager.mutateCell (once per alive cell per tick while its organism is
 * growing) and OrganismSpawner.spawn (player/editor placement = excluded organism).
 *
 * Per growth stage and organism, ONE chance roll is made (not per cell - that made
 * mutations far too strong). On success, up to "amount" randomly chosen cells of the
 * organism each either mutate into a random type/colour/angle, or divide (reusing a
 * dead cell's genome slot, falling back to mutate when no slot is free). Each
 * organism has a "Mutation weight" budget: a mutate costs 2 points, a divide costs
 * 1 point; once the budget is used up, no more mutation can come for that organism.
 * Injected actions are applied by the game's own MutateManager/DivideManager with
 * the usual energy costs and stage counters.
 */
public final class RandomMutationHooks {

    private static final String[] SAFE_TYPES = {
            "Leaf", "Fat", "Bone", "Producer", "Tail", "Fin", "Stem", "Sticky",
            "SuctionCup", "Sucker", "Pumper", "Punisher", "Excreta", "TouchTrigger"
    };
    private static final Color[] PALETTE = {
            new Color(0.85f, 0.30f, 0.25f, 1f), new Color(0.90f, 0.55f, 0.20f, 1f),
            new Color(0.90f, 0.80f, 0.25f, 1f), new Color(0.35f, 0.75f, 0.35f, 1f),
            new Color(0.25f, 0.70f, 0.75f, 1f), new Color(0.30f, 0.45f, 0.90f, 1f),
            new Color(0.65f, 0.40f, 0.85f, 1f), new Color(0.95f, 0.95f, 0.95f, 1f),
            new Color(0.55f, 0.40f, 0.25f, 1f)
    };

    private static final Random RNG = new Random();
    private static final java.util.concurrent.atomic.AtomicInteger CALLS = new java.util.concurrent.atomic.AtomicInteger();
    private static boolean failed;
    private static int successCount;
    private static int spawnLogCount;

    /** Organ index -> genomeIndex at spawn time, for organisms created via OrganismSpawner (player-placed). */
    private static final Map<Integer, Integer> playerPlacedOrgans = new HashMap<>();
    /** Organ index -> caller summary captured at spawn entry (diagnostic for origin classification). */
    private static final Map<Integer, String> spawnCallerByOrgan = new HashMap<>();
    private static final ThreadLocal<String> pendingSpawnCaller = new ThreadLocal<>();
    /** FIFO of tap origins ("player" via push(), "internal" via pushInternal()), consumed in applyCommand order. */
    private static final java.util.concurrent.ConcurrentLinkedQueue<String> tapOriginQueue = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static Object scriptedOrganList;
    private static Method scriptedListContainsMethod;
    /** Forced genome index for testing: PrimitiveAlgae = 13. Set once on first spawn. */
    private static boolean genomeForced;
    /** Organ index -> last growth stage already rolled for. */
    private static final Map<Integer, Integer> lastRolledStageByOrgan = new HashMap<>();
    /** Organ index -> mutation weight already used by that organism (mutate = 2, divide = 1 points). */
    private static final Map<Integer, Integer> organUsedWeight = new HashMap<>();
    /** Organ index -> genome index the recorded weight belongs to (reset when the organ is reused). */
    private static final Map<Integer, Integer> organUsedWeightGenome = new HashMap<>();

    // Cached game objects/arrays (grabbed once from the first MutateManager instance;
    // array references are refreshed periodically because the game replaces them as they grow)
    private static boolean cacheInit;
    private static Object cachedCellEntity;
    private static Object cachedOrganEntity;
    private static int[] organIndexArr, stageArr, cellGenomeIdArr, genomeIndexArr;
    private static boolean[] grownUpArr, mutateFlagArr, divideFlagArr, aliveArr;
    private static float[] energyMutArr, energyDivArr;
    private static Object[] cellActionsArr, commandBuffers;
    private static Method dormantMethod, generationMethod, pushMethod;
    private static Object cellList, templateLink;
    private static Constructor<?> actionCtor, cellActionCtor, linkDataCtor;
    private static Method getDivideMethod, getMutateMethod, getPhysicalLinkMethod, linkCopyMethod;
    private static Object mutateCounterCommand, divideCounterCommand;
    private static List<String> validTypes = List.of();
    private static final Map<Integer, Set<Integer>> lastAliveByOrgan = new HashMap<>();
    private static final Map<Integer, ArrayDeque<Integer>> deadPoolByOrgan = new HashMap<>();

    private RandomMutationHooks() {}

    private static int applyLogCount;

    public static void onPushPlayer(Object manager, Object command) {
        enqueueTapOrigin(command, "player");
    }

    public static void onPushInternal(Object manager, Object command) {
        enqueueTapOrigin(command, "internal");
    }

    private static void enqueueTapOrigin(Object command, String origin) {
        try {
            if (command.getClass().getName().endsWith("PlayerCommand$Tap")
                    && invokeBoolean(command, "isLeftButton")) {
                synchronized (tapOriginQueue) {
                    if (tapOriginQueue.size() > 1000) tapOriginQueue.clear();
                    tapOriginQueue.offer(origin);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** UserCommandManager.applyCommand entry hook: record Tap fields for the spawn-origin classification. */
    public static void onApplyCommand(Object manager, Object command) {
        try {
            String cn = command.getClass().getName();
            if (cn.endsWith("PlayerCommand$Tap")) {
                Object genomeIndex = invoke(command, "getGenomeIndex");
                Object target = invoke(command, "getTarget");
                boolean left = invokeBoolean(command, "isLeftButton");
                String targetStr = "null";
                if (target != null) {
                    targetStr = "idx=" + invoke(target, "getIndex") + ",epoch=" + invoke(target, "getEpoch");
                }
                String tapOrigin = left ? tapOriginQueue.poll() : null;
                String summary = "tap-" + (tapOrigin == null ? "unknown" : tapOrigin)
                        + " left=" + left + " genomeIndex=" + genomeIndex + " target=" + targetStr;
                pendingSpawnCaller.set(summary);
                if (left && applyLogCount++ < 40) {
                    System.out.println("[random-mutation] applyCommand " + summary
                            + " x=" + invoke(command, "getX") + " y=" + invoke(command, "getY"));
                }
            } else {
                pendingSpawnCaller.set("other:" + cn.substring(cn.lastIndexOf('.') + 1));
            }
        } catch (Throwable ignored) {
        }
    }

    /** OrganismSpawner.spawn entry hook: capture who is calling spawn (player tap vs producer/disconnect paths). */
    public static void onSpawnEntry(Object spawner, int genomeIndex, float x, float y, int color,
                                    float f1, float f2, float f3, float f4, float f5) {
        try {
            // Force PrimitiveAlgae (genomeIndex=13) for subsequent taps by setting
            // SimulationData.currentGenomeIndex. The current Tap command already has
            // its genomeIndex baked in, so the first spawn may still be Antestor (0);
            // every tap after this will use PrimitiveAlgae.
            if (!genomeForced) {
                genomeForced = true;
                try {
                    Object genomeManager = fieldValue(spawner, "genomeManager");
                    Object simulationData = call(genomeManager, "getSimulationData");
                    simulationData.getClass().getMethod("setCurrentGenomeIndex", int.class)
                            .invoke(simulationData, 13);
                    System.out.println("[random-mutation] forced currentGenomeIndex=13 (PrimitiveAlgae)");
                } catch (Throwable ignored) {
                }
            }
            // Fresh pending value from applyCommand (same call stack) wins; otherwise use the stack summary.
            for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                if (frame.getMethodName().equals("applyCommand") && pendingSpawnCaller.get() != null) return;
            }
            StringBuilder summary = new StringBuilder();
            for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                String cn = frame.getClassName();
                if (!cn.startsWith("io.github.some_example_name")) continue;
                if (cn.contains("RandomMutationHooks") || cn.contains("OrganismSpawner")) continue;
                if (summary.length() > 0) summary.append(" <- ");
                int dot = cn.lastIndexOf('.');
                summary.append(dot >= 0 ? cn.substring(dot + 1) : cn).append('.').append(frame.getMethodName());
                if (summary.length() > 220) break;
            }
            pendingSpawnCaller.set(summary + " | genome=" + genomeIndex + " x=" + x + " y=" + y + " color=" + color
                    + " f=" + f1 + "," + f2 + "," + f3 + "," + f4 + "," + f5);
        } catch (Throwable ignored) {
        }
    }

    /**
     * OrganismSpawner.spawn return hook. spawn() returns the new CELL index (not the organ index),
     * so the organ is derived via cellEntity.organIndex[cell]. Caller origin is recorded for
     * classification; exclusion itself is applied in isPlayerPlaced().
     */
    public static void onSpawnReturn(Object spawner, int cellIndex) {
        if (cellIndex < 0) return;
        try {
            Object cellEntity = fieldValue(spawner, "cellEntity");
            Object organEntity = fieldValue(spawner, "organEntity");
            int[] organArr = (int[]) call(cellEntity, "getOrganIndex");
            if (cellIndex >= organArr.length) return;
            int organ = organArr[cellIndex];
            if (organ < 0) return;
            int genomeIndex = -1;
            try {
                int[] arr = (int[]) call(organEntity, "getGenomeIndex");
                if (organ < arr.length) genomeIndex = arr[organ];
            } catch (Exception ignored) {
            }
            String caller = pendingSpawnCaller.get();
            pendingSpawnCaller.remove();
            cacheScriptedList(spawner);
            String genomeName = "?";
            try {
                Object genomeManager = fieldValue(spawner, "genomeManager");
                java.util.List<?> genomes = (java.util.List<?>) call(genomeManager, "getGenomes");
                if (genomeIndex >= 0 && genomeIndex < genomes.size()) {
                    Object name = invoke(genomes.get(genomeIndex), "getName");
                    genomeName = String.valueOf(name);
                }
            } catch (Exception ignored) {
            }
            synchronized (playerPlacedOrgans) {
                playerPlacedOrgans.put(organ, genomeIndex);
                spawnCallerByOrgan.put(organ, caller == null ? "?" : caller);
            }
            if (spawnLogCount++ < 30) {
                System.out.println("[random-mutation] spawn() cell=" + cellIndex + " organ=" + organ
                        + " genomeIndex=" + genomeIndex + " genomeName=" + genomeName + " caller: " + caller);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void onMutateCell(Object manager, int cell, int buffer) {
        if (failed) return;
        try {
            int callNumber = CALLS.incrementAndGet();
            ModRuntime runtime = ModRuntime.instance();
            if (callNumber <= 3) {
                System.out.println("[random-mutation] hook call #" + callNumber + " cell=" + cell + " buffer=" + buffer
                        + " enabled=" + runtime.isEnabled(RandomMutationMod.MOD_ID)
                        + " setting=" + runtime.getBooleanSetting(RandomMutationMod.MOD_ID, "enabled", true)
                        + " chance=" + runtime.getSliderSetting(RandomMutationMod.MOD_ID, "chance", 10.0d)
                        + " amount=" + runtime.getSliderSetting(RandomMutationMod.MOD_ID, "amount", 1.0d)
                        + " weight=" + runtime.getSliderSetting(RandomMutationMod.MOD_ID, "weight", 10.0d));
            }
            if (!runtime.isEnabled(RandomMutationMod.MOD_ID)) return;
            if (!runtime.getBooleanSetting(RandomMutationMod.MOD_ID, "enabled", true)) return;
            double chance = runtime.getSliderSetting(RandomMutationMod.MOD_ID, "chance", 10.0d);
            if (chance <= 0d) return;

            if (!cacheInit) initCache(manager);
            else if (callNumber % 1000 == 0) refreshArraysIfStale();
            if (validTypes.isEmpty() || mutatedTimesOutOfRange(cell)) return;

            int organ = organIndexArr[cell];
            if (organ < 0 || organ >= stageArr.length) return;
            if (grownUpArr != null && organ < grownUpArr.length && grownUpArr[organ]) return;
            if (dormantMethod != null && (Boolean) dormantMethod.invoke(cachedCellEntity, cell)) return;
            if (isPlayerPlaced(organ)) return;

            int stage = stageArr[organ];
            synchronized (lastRolledStageByOrgan) {
                Integer lastRolled = lastRolledStageByOrgan.get(organ);
                if (lastRolled != null && lastRolled == stage) return;
                if (lastRolledStageByOrgan.size() > 10_000) lastRolledStageByOrgan.clear();
                lastRolledStageByOrgan.put(organ, stage);
            }
            // Mutation weight cap: once the organism's weight budget is used up,
            // no more mutation can come for it (mutate = 2 points, divide = 1 point).
            int cap = getWeightCap();
            if (cap <= 0) return;
            if (getOrganUsedWeight(organ) >= cap) return;
            if (RNG.nextDouble() * 100.0d >= chance) return;

            int amount = (int) Math.round(runtime.getSliderSetting(RandomMutationMod.MOD_ID, "amount", 1.0d));
            amount = Math.max(1, Math.min(10, amount));
            refreshArraysIfStale();
            List<Integer> candidates = aliveCellsOfOrgan(organ);
            Collections.shuffle(candidates, RNG);
            int applied = 0;
            int used = getOrganUsedWeight(organ);
            for (int candidate : candidates) {
                if (applied >= amount) break;
                int remaining = cap - used;
                if (remaining <= 0) break;
                // Weighted action choice: a mutate costs 2 points, a divide costs
                // 1 point (so when a divide slot is available, divide is picked 1/3
                // of the time). Skip a candidate whose chosen action does not fit
                // the remaining budget.
                boolean doDivide = hasReusableGenomeId(organ) && RNG.nextDouble() * 3.0d < 1.0d;
                int cost = doDivide ? 1 : 2;
                if (cost > remaining) continue;
                int actual = applyRandomEvent(candidate, buffer, organ, stage, doDivide);
                if (actual > 0 && used + actual <= cap) {
                    used += actual;
                    applied++;
                }
            }
            setOrganUsedWeight(organ, used);
        } catch (Throwable t) {
            failed = true;
            System.err.println("[random-mutation] disabled after error: " + t);
            t.printStackTrace();
        }
    }

    private static void cacheScriptedList(Object spawner) {
        if (scriptedOrganList != null) return;
        try {
            Object genomeManager = fieldValue(spawner, "genomeManager");
            Object simulationData = fieldValue(genomeManager, "simulationData");
            scriptedOrganList = call(simulationData, "getScriptedOrganIndices");
            scriptedListContainsMethod = scriptedOrganList.getClass().getMethod("contains", int.class);
        } catch (Exception ignored) {
            scriptedOrganList = null;
        }
    }

    private static boolean isScriptedOrgan(int organ) {
        try {
            return scriptedOrganList != null && scriptedListContainsMethod != null
                    && (Boolean) scriptedListContainsMethod.invoke(scriptedOrganList, organ);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Origin rule (from live spawn diagnostics):
     * - organs never created via OrganismSpawner (producer zygote disconnects, organ splits,
     *   pre-existing world organisms) are natural-born -> mutate.
     * - tap-player (push()): placed by the player -> do not mutate.
     * - tap-internal (pushInternal()): producer/disconnect conversion -> mutate.
     * - world-command spawns by WorldCommandsManager: scripted level organisms are
     *   excluded (scriptedOrganIndices), producer/disconnect conversions mutate.
     * - any other direct spawner call (editor/lab/MCP placement): do not mutate.
     */
    private static boolean isPlayerPlaced(int organ) {
        String caller;
        synchronized (playerPlacedOrgans) {
            Integer spawnedGenome = playerPlacedOrgans.get(organ);
            if (spawnedGenome == null) return false;
            int currentGenome = genomeIndexArr != null && organ < genomeIndexArr.length ? genomeIndexArr[organ] : -1;
            if (currentGenome != spawnedGenome) {
                playerPlacedOrgans.remove(organ); // slot reused by a later (natural) organism
                spawnCallerByOrgan.remove(organ);
                return false;
            }
            caller = spawnCallerByOrgan.getOrDefault(organ, "");
        }
        if (caller.startsWith("tap-player")) return true;
        if (caller.startsWith("tap-internal")) return false;
        if (caller.contains("WorldCommandsManager")) return isScriptedOrgan(organ);
        if (caller.contains("Producer")) return false;
        return true;
    }

    /** Mutation weight cap from the "weight" setting (0..100, default 10). */
    private static int getWeightCap() {
        try {
            ModRuntime runtime = ModRuntime.instance();
            double w = runtime.getSliderSetting(RandomMutationMod.MOD_ID, "weight", 10.0d);
            return (int) Math.round(w);
        } catch (Throwable t) {
            return 10;
        }
    }

    /** Mutation weight already used by an organ (reset when the organ slot is reused by another genome). */
    private static int getOrganUsedWeight(int organ) {
        Integer used = organUsedWeight.get(organ);
        Integer genomeAt = organUsedWeightGenome.get(organ);
        if (used == null || genomeAt == null) return used == null ? 0 : used;
        int currentGenome = genomeIndexArr != null && organ < genomeIndexArr.length ? genomeIndexArr[organ] : -1;
        if (currentGenome != genomeAt) {
            organUsedWeight.remove(organ);
            organUsedWeightGenome.remove(organ);
            return 0;
        }
        return used;
    }

    private static void setOrganUsedWeight(int organ, int used) {
        organUsedWeight.put(organ, used);
        organUsedWeightGenome.put(organ, genomeIndexArr != null && organ < genomeIndexArr.length ? genomeIndexArr[organ] : -1);
        if (organUsedWeight.size() > 100_000) {
            organUsedWeight.clear();
            organUsedWeightGenome.clear();
        }
    }

    /**
     * Applies one random mutate/divide event to a chosen cell. The action (divide or
     * mutate) is pre-decided by the caller, which already checked the mutation weight
     * budget (mutate = 2 points, divide = 1 point). Returns the weight consumed
     * (1 for a divide, 2 for a mutate), or -1 when no action was injected.
     */
    private static int applyRandomEvent(int cell, int buffer, int organ, int stage, boolean doDivide) throws Exception {
        if (dormantMethod != null && (Boolean) dormantMethod.invoke(cachedCellEntity, cell)) return -1;
        Object existingAction = cellActionsArr[cell];
        Object existingDivide = existingAction == null ? null : getDivideMethod.invoke(existingAction);
        Object existingMutate = existingAction == null ? null : getMutateMethod.invoke(existingAction);
        String type = validTypes.get(RNG.nextInt(validTypes.size()));
        Color color = PALETTE[RNG.nextInt(PALETTE.length)];
        float angle = (float) (RNG.nextDouble() * Math.PI * 2.0d);

        if (doDivide) {
            Integer reusedId = existingDivide == null ? pollReusableGenomeId(organ) : null;
            if (reusedId != null) {
                int parentGenomeId = cellGenomeIdArr[cell];
                Object divideAction = makeAction(reusedId, type, color, angle, parentGenomeId, true);
                cellActionsArr[cell] = cellActionCtor.newInstance(divideAction, existingMutate);
                divideFlagArr[cell] = false;
                energyDivArr[cell] = 3.0f;
                pushCommand(buffer, divideCounterCommand, organ);
                logSuccess("divide cell " + cell + " -> new " + type + " reusing dead id " + reusedId
                        + " (organ " + organ + ", stage " + stage + ")");
                return 1;
            }
            // No free cell slot for a divide: fall through to a mutate.
        }
        if (injectMutate(cell, buffer, organ, existingDivide, existingMutate, type, color, angle)) {
            if (doDivide) {
                logSuccess("divide skipped (no free cell slot) -> mutate cell " + cell + " -> " + type
                        + " (organ " + organ + ", stage " + stage + ")");
            } else {
                logSuccess("mutate cell " + cell + " -> " + type + " (organ " + organ + ", stage " + stage + ")");
            }
            return 2;
        }
        return -1;
    }

    private static boolean injectMutate(int cell, int buffer, int organ,
                                        Object existingDivide, Object existingMutate,
                                        String type, Color color, float angle) throws Exception {
        if (existingMutate != null) return false; // respect the genome's planned mutation
        Object mutateAction = makeAction(cellGenomeIdArr[cell], type, color, angle, 0, false);
        cellActionsArr[cell] = cellActionCtor.newInstance(existingDivide, mutateAction);
        mutateFlagArr[cell] = false;
        energyMutArr[cell] = 2.0f;
        pushCommand(buffer, mutateCounterCommand, organ);
        return true;
    }

    private static List<Integer> aliveCellsOfOrgan(int organ) throws Exception {
        List<Integer> cells = new ArrayList<>();
        int n = Math.min(organIndexArr.length, cellActionsArr.length);
        if (aliveArr != null) n = Math.min(n, aliveArr.length);
        for (int i = 0; i < n; i++) {
            if (organIndexArr[i] == organ && (aliveArr == null || aliveArr[i])) cells.add(i);
        }
        return cells;
    }

    /**
     * Finds a genome id that belonged to a now-dead cell of this organism and can be
     * reused by a random divide (arena slots are keyed by genome id; dead ids are the
     * only safe ones - future planned ids would collide when their divide fires).
     */
    /** Computes (and refreshes the tracking for) the dead genome id pool of an organ. */
    private static ArrayDeque<Integer> deadPoolForOrgan(int organ) throws Exception {
        refreshArraysIfStale();
        Set<Integer> currentAlive = new HashSet<>();
        int n = Math.min(organIndexArr.length, cellGenomeIdArr.length);
        if (aliveArr != null) n = Math.min(n, aliveArr.length);
        for (int i = 0; i < n; i++) {
            if (organIndexArr[i] == organ && (aliveArr == null || aliveArr[i])) {
                currentAlive.add(cellGenomeIdArr[i]);
            }
        }
        synchronized (lastAliveByOrgan) {
            ArrayDeque<Integer> pool = deadPoolByOrgan.computeIfAbsent(organ, k -> new ArrayDeque<>());
            Set<Integer> previous = lastAliveByOrgan.put(organ, currentAlive);
            if (previous != null) {
                for (Integer id : previous) {
                    if (!currentAlive.contains(id) && !pool.contains(id)) pool.addLast(id);
                }
            }
            pool.removeIf(currentAlive::contains);
            return pool;
        }
    }

    /** True when the organ has a dead genome id that can be reused by a divide. */
    private static boolean hasReusableGenomeId(int organ) {
        try {
            return !deadPoolForOrgan(organ).isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    private static Integer pollReusableGenomeId(int organ) {
        try {
            ArrayDeque<Integer> pool = deadPoolForOrgan(organ);
            return pool.isEmpty() ? null : pool.pollFirst();
        } catch (Exception e) {
            return null;
        }
    }

    private static void refreshArraysIfStale() throws Exception {
        if (cachedCellEntity == null) return;
        organIndexArr = (int[]) call(cachedCellEntity, "getOrganIndex");
        cellActionsArr = (Object[]) call(cachedCellEntity, "getCellActions");
        cellGenomeIdArr = (int[]) call(cachedCellEntity, "getCellGenomeId");
        mutateFlagArr = (boolean[]) call(cachedCellEntity, "isMutateInThisStage");
        divideFlagArr = (boolean[]) call(cachedCellEntity, "isDividedInThisStage");
        energyMutArr = (float[]) call(cachedCellEntity, "getEnergyNecessaryToMutate");
        energyDivArr = (float[]) call(cachedCellEntity, "getEnergyNecessaryToDivide");
        if (cachedOrganEntity != null) {
            stageArr = (int[]) call(cachedOrganEntity, "getStage");
            try {
                genomeIndexArr = (int[]) call(cachedOrganEntity, "getGenomeIndex");
            } catch (Exception ignored) {
            }
        }
        try {
            aliveArr = (boolean[]) call(cachedCellEntity, "isAlive");
        } catch (Exception ignored) {
            aliveArr = null;
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String normalizeKey(String key) {
        return key.toLowerCase(java.util.Locale.ROOT).replace("_", "").replace(" ", "").replace("-", "");
    }

    private static boolean mutatedTimesOutOfRange(int cell) {
        return cell < 0 || cell >= cellActionsArr.length || cell >= organIndexArr.length;
    }

    private static void logSuccess(String message) {
        successCount++;
        if (successCount <= 20 || successCount % 1000 == 0) {
            System.out.println("[random-mutation] " + message + " (#" + successCount + ")");
        }
    }

    private static void pushCommand(int buffer, Object commandType, int organ) throws Exception {
        if (commandBuffers == null || buffer < 0 || buffer >= commandBuffers.length) return;
        pushMethod.invoke(commandBuffers[buffer], commandType, organ);
    }

    private static Object makeAction(int id, String type, Color color, float angleDirected,
                                     int parentGenomeId, boolean divide) throws Exception {
        Map<Object, Object> physicalLink = new HashMap<>();
        if (divide) {
            physicalLink.put(parentGenomeId, cloneLink());
        }
        // DivideManager throws "Forgot angle" when a divide Action.angle is null - the
        // placement angle IS the divide direction, so pass angleDirected for both fields.
        return actionCtor.newInstance(id, divide ? angleDirected : null, type, physicalLink, color, null,
                angleDirected, null, null, null, null, null, null, null, null, null);
    }

    private static Object cloneLink() throws Exception {
        Object template = findTemplateLink();
        if (template == null) {
            return linkDataCtor.newInstance(1.2f, false, null, null, null, false);
        }
        return linkCopyMethod.invoke(template,
                invoke(template, "getLength"), invokeBoolean(template, "isNeuronal"),
                invoke(template, "getColor"), invoke(template, "getWeight"),
                invoke(template, "getDirectedNeuronLink"), invokeBoolean(template, "isExtra"));
    }

    private static Object findTemplateLink() {
        if (templateLink != null) return templateLink;
        try {
            for (Object action : cellActionsArr) {
                if (action == null) continue;
                for (Object candidate : new Object[]{getDivideMethod.invoke(action), getMutateMethod.invoke(action)}) {
                    if (candidate == null) continue;
                    Object map = getPhysicalLinkMethod.invoke(candidate);
                    if (map instanceof Map<?, ?> entries && !entries.isEmpty()) {
                        templateLink = entries.values().iterator().next();
                        return templateLink;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static Object invoke(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static boolean invokeBoolean(Object target, String method) throws Exception {
        return (Boolean) target.getClass().getMethod(method).invoke(target);
    }

    private static Object fieldValue(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Object call(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static void initCache(Object manager) throws Exception {
        ClassLoader gameLoader = manager.getClass().getClassLoader();
        Object cellEntity = fieldValue(manager, "cellEntity");
        Object organEntity = fieldValue(manager, "organEntity");
        Object commandsManager = fieldValue(manager, "worldCommandsManager");
        cachedCellEntity = cellEntity;
        cachedOrganEntity = organEntity;
        try {
            aliveArr = (boolean[]) call(cellEntity, "isAlive");
        } catch (Exception ignored) {
            aliveArr = null;
        }

        organIndexArr = (int[]) call(cellEntity, "getOrganIndex");
        cellActionsArr = (Object[]) call(cellEntity, "getCellActions");
        cellGenomeIdArr = (int[]) call(cellEntity, "getCellGenomeId");
        mutateFlagArr = (boolean[]) call(cellEntity, "isMutateInThisStage");
        divideFlagArr = (boolean[]) call(cellEntity, "isDividedInThisStage");
        energyMutArr = (float[]) call(cellEntity, "getEnergyNecessaryToMutate");
        energyDivArr = (float[]) call(cellEntity, "getEnergyNecessaryToDivide");
        stageArr = (int[]) call(organEntity, "getStage");
        try {
            genomeIndexArr = (int[]) call(organEntity, "getGenomeIndex");
        } catch (Exception ignored) {
            genomeIndexArr = null;
        }
        try {
            grownUpArr = (boolean[]) call(organEntity, "getAlreadyGrownUp");
        } catch (Exception ignored) {
            grownUpArr = null;
        }
        try {
            dormantMethod = cellEntity.getClass().getMethod("isDormantZygote", int.class);
        } catch (Exception ignored) {
            dormantMethod = null;
        }
        try {
            generationMethod = cellEntity.getClass().getMethod("getGeneration", int.class);
        } catch (Exception ignored) {
            generationMethod = null;
        }

        cellList = call(cellEntity, "getCellList");
        // Cell type keys in the game are lowercase ids ("leaf", "fat", "suction_cup"...),
        // not class names - match our safe list (normalised) against the actual keys.
        Set<String> safeNormalized = new HashSet<>();
        for (String type : SAFE_TYPES) safeNormalized.add(normalizeKey(type));
        List<String> valid = new ArrayList<>();
        for (Object keyObj : (List<?>) call(cellList, "keys")) {
            String key = String.valueOf(keyObj);
            if (safeNormalized.contains(normalizeKey(key))) valid.add(key);
        }
        validTypes = List.copyOf(valid);

        Class<?> actionClass = Class.forName("io.github.some_example_name.old.systems.genomics.genome.Action", false, gameLoader);
        Class<?> cellActionClass = Class.forName("io.github.some_example_name.old.systems.genomics.genome.CellAction", false, gameLoader);
        Class<?> linkDataClass = Class.forName("io.github.some_example_name.old.systems.genomics.genome.LinkData", false, gameLoader);
        Class<?> specialClass = Class.forName("io.github.some_example_name.old.cells.base.SpecialModData", false, gameLoader);
        actionCtor = actionClass.getConstructor(int.class, Float.class, String.class, Map.class, Color.class,
                Float.class, Float.class, String.class, Float.class, Float.class, Float.class,
                Boolean.class, Integer.class, Float.class, Integer.class, specialClass);
        cellActionCtor = cellActionClass.getConstructor(actionClass, actionClass);
        linkDataCtor = linkDataClass.getConstructor(Float.class, boolean.class, Color.class, Float.class, Integer.class, boolean.class);
        getDivideMethod = cellActionClass.getMethod("getDivide");
        getMutateMethod = cellActionClass.getMethod("getMutate");
        getPhysicalLinkMethod = actionClass.getMethod("getPhysicalLink");
        linkCopyMethod = linkDataClass.getMethod("copy", Float.class, boolean.class, Color.class, Float.class, Integer.class, boolean.class);

        commandBuffers = (Object[]) call(commandsManager, "getWorldCommandBuffer");
        Class<?> commandTypeClass = Class.forName("io.github.some_example_name.old.commands.WorldCommandType", false, gameLoader);
        mutateCounterCommand = enumValue(commandTypeClass, "MUTATE_ALIVE_CELL_ACTION_COUNTER");
        divideCounterCommand = enumValue(commandTypeClass, "DIVIDE_ALIVE_CELL_ACTION_COUNTER");
        pushMethod = commandBuffers[0].getClass().getMethod("push", commandTypeClass, int.class);

        cacheInit = true;
        System.out.println("[random-mutation] game internals cached, valid random types=" + validTypes);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object enumValue(Class<?> enumClass, String name) {
        return Enum.valueOf((Class<Enum>) enumClass, name);
    }
}
