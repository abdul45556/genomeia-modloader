package genomeia.modloader.api;

/** Entrypoint every Genomeia mod implements. One instance per mod jar. */
public interface GenomeiaMod {
    void onLoad(ModContext ctx);
}
