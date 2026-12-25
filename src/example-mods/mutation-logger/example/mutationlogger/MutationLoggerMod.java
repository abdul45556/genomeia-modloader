package example.mutationlogger;

import genomeia.modloader.api.GenomeiaMod;
import genomeia.modloader.api.ModContext;

/**
 * Example mod with real bytecode hooks: logs entries to
 * MutateManager.mutateCell and CellSystem.genomicTransformations.
 * These are the runtime methods that mutate already-grown cells during
 * an organism's growth stages (see genomeia-lab MODLOG from the scan).
 */
public final class MutationLoggerMod implements GenomeiaMod {
    @Override
    public void onLoad(ModContext ctx) {
        ctx.registerMethodEntryHook(
                "io.github.some_example_name.old.systems.genomics.MutateManager",
                "mutateCell", "(II)V",
                "example/mutationlogger/MutationLoggerHooks", "onMutateCell", "()V");
        ctx.registerMethodEntryHook(
                "io.github.some_example_name.old.systems.genomics.CellSystem",
                "genomicTransformations", "(II)V",
                "example/mutationlogger/MutationLoggerHooks", "onGenomicTransformations", "()V");
        ctx.log("MutationLogger hooks registered");
    }
}
