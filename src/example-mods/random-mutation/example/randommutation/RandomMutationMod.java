package example.randommutation;

import genomeia.modloader.api.GenomeiaMod;
import genomeia.modloader.api.ModContext;

/**
 * Random Mutation: randomly mutates/divides cells of organisms that were BORN in the
 * simulation - from a Producer (which buds a zygote cell that disconnects into a new
 * organism) or from a disconnected zygote. Organisms placed directly by the player
 * (left-click in simulation, editor/lab spawns via OrganismSpawner) are excluded.
 *
 * Strength (in-game GUI, F8): once per growth stage, each eligible organism rolls the
 * "Mutation chance" slider; on success that many cells (Mutation amount slider) are
 * randomly chosen and each either mutates into a new random type/colour/angle or
 * divides (reusing a dead cell's genome slot; falls back to mutate when none is free).
 * Each organism also has a "Mutation weight" budget: a mutate costs 2 points, a
 * divide costs 1 point; once the budget is used up, no more mutation can come for it.
 * The injected actions are applied by the game's own MutateManager/DivideManager.
 */
public final class RandomMutationMod implements GenomeiaMod {

    public static final String MOD_ID = "random-mutation";

    @Override
    public void onLoad(ModContext ctx) {
        ctx.registerBooleanSetting("enabled", "Enable random mutations", true);
        ctx.registerSliderSetting("chance", "Mutation chance", 0, 100, 10, "%");
        ctx.registerSliderSetting("amount", "Mutation amount", 1, 10, 1, "");
        ctx.registerSliderSetting("weight", "Mutation weight", 0, 100, 10, "");
        ctx.registerMethodEntryHookWithThis(
                "io.github.some_example_name.old.systems.genomics.MutateManager",
                "mutateCell", "(II)V",
                "example/randommutation/RandomMutationHooks", "onMutateCell", "(Ljava/lang/Object;II)V");
        // Every organism created through the spawner was placed/spawned directly
        // (player click, editor, lab) - those are excluded. Producer-born zygotes
        // disconnect into new organisms without ever calling the spawner.
        ctx.registerMethodEntryHookWithThis(
                "io.github.some_example_name.old.systems.genomics.OrganismSpawner",
                "spawn", "(IFFIFFFFF)I",
                "example/randommutation/RandomMutationHooks", "onSpawnEntry", "(Ljava/lang/Object;IFFIFFFFF)V");
        ctx.registerMethodReturnHookWithThis(
                "io.github.some_example_name.old.systems.genomics.OrganismSpawner",
                "spawn", "(IFFIFFFFF)I",
                "example/randommutation/RandomMutationHooks", "onSpawnReturn", "(Ljava/lang/Object;I)V");
        // Captures the Tap command that is about to spawn: player taps and internal
        // (producer/disconnect) taps reach the spawner through the same applyCommand path,
        // but their Tap fields (explicit genomeIndex / target cell) differ.
        ctx.registerMethodEntryHookWithThis(
                "io.github.some_example_name.old.commands.UserCommandManager",
                "applyCommand", "(Lio/github/some_example_name/old/commands/PlayerCommand;)V",
                "example/randommutation/RandomMutationHooks", "onApplyCommand", "(Ljava/lang/Object;Ljava/lang/Object;)V");
        // Player taps enter via push(); internal (producer/disconnect) taps via pushInternal().
        // A FIFO marker queue carries that origin to applyCommand on the simulation thread.
        ctx.registerMethodEntryHookWithThis(
                "io.github.some_example_name.old.commands.UserCommandManager",
                "push", "(Lio/github/some_example_name/old/commands/PlayerCommand;)V",
                "example/randommutation/RandomMutationHooks", "onPushPlayer", "(Ljava/lang/Object;Ljava/lang/Object;)V");
        ctx.registerMethodEntryHookWithThis(
                "io.github.some_example_name.old.commands.UserCommandManager",
                "pushInternal", "(Lio/github/some_example_name/old/commands/PlayerCommand;)V",
                "example/randommutation/RandomMutationHooks", "onPushInternal", "(Ljava/lang/Object;Ljava/lang/Object;)V");
        ctx.log("Random Mutation loaded (chance=" + ctx.getSliderSetting("chance", 10)
                + "%, amount=" + ctx.getSliderSetting("amount", 1) + ", weight=" + ctx.getSliderSetting("weight", 10) + ")");
    }
}
