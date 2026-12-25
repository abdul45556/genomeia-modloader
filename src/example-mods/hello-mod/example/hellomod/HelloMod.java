package example.hellomod;

import genomeia.modloader.api.GenomeiaMod;
import genomeia.modloader.api.ModContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

/** Minimal mod: proves discovery + onLoad + per-mod data folder. Does not touch game code. */
public final class HelloMod implements GenomeiaMod {
    @Override
    public void onLoad(ModContext ctx) {
        ctx.log("Hello from HelloMod! gameDir=" + ctx.gameDir() + " modsDir=" + ctx.modsDir());
        try {
            Path file = ctx.dataDir().resolve("hello.txt");
            Files.writeString(file, "HelloMod loaded at " + LocalDateTime.now() + "\n");
            ctx.log("wrote " + file);
        } catch (Exception e) {
            ctx.log("could not write hello.txt: " + e);
        }
    }
}
