package genomeia.modloader.api;

/** Rewrites a game class's bytecode before it is defined. Return the (possibly unchanged) bytes. */
public interface ClassTransformer {
    byte[] transform(String className, byte[] classBytes);
}
