package genomeia.modloader;

import genomeia.modloader.api.ClassTransformer;
import genomeia.modloader.api.TransformerRegistry;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads the game jar and mod jars. Game classes (io.github.some_example_name.*) are
 * loaded child-first so that (a) registered transformers are actually applied and
 * (b) every game class sees the same transformed copies of its dependencies.
 * Everything else (JDK, Kotlin, libGDX, the loader API) delegates to the parent.
 */
final class TransformingClassLoader extends URLClassLoader {
    private static final String GAME_PACKAGE_PREFIX = "io.github.some_example_name.";

    private final TransformerRegistry registry;
    private final Map<String, Integer> transformCounts = new ConcurrentHashMap<>();
    private final Map<String, ProtectionDomain> domainsByLocation = new ConcurrentHashMap<>();

    TransformingClassLoader(URL[] urls, ClassLoader parent, TransformerRegistry registry) {
        super(urls, parent);
        this.registry = registry;
    }

    int transformCount(String className) {
        return transformCounts.getOrDefault(className, 0);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (name.startsWith(GAME_PACKAGE_PREFIX)) {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException notInGameOrMods) {
                        loaded = getParent().loadClass(name);
                    }
                }
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }
        return super.loadClass(name, resolve);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String resource = name.replace('.', '/') + ".class";
        URL resourceUrl = findResource(resource);
        if (resourceUrl == null) throw new ClassNotFoundException(name);
        byte[] bytes;
        try (InputStream in = resourceUrl.openStream()) {
            bytes = in.readAllBytes();
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }

        List<ClassTransformer> transformers = registry.forClass(name);
        for (ClassTransformer transformer : transformers) {
            byte[] transformed = transformer.transform(name, bytes);
            if (transformed != null && transformed != bytes) {
                bytes = transformed;
                transformCounts.merge(name, 1, Integer::sum);
            }
        }
        if (!transformers.isEmpty()) {
            LoaderLog.info("classloader", "loaded " + name + " with " + transformers.size()
                    + " transformer(s), applied=" + transformCounts.getOrDefault(name, 0));
        }
        // Game code calls Class.getProtectionDomain().getCodeSource().getLocation(),
        // so classes defined here need a real CodeSource (jar/folder URL), like URLClassLoader provides.
        return defineClass(name, bytes, 0, bytes.length, protectionDomainFor(resourceUrl, name));
    }

    private ProtectionDomain protectionDomainFor(URL resourceUrl, String className) {
        String external = resourceUrl.toExternalForm();
        String location;
        int jarEnd = external.indexOf(".jar!");
        if (jarEnd >= 0) {
            location = external.substring(0, jarEnd + 4);
        } else {
            // Folder on disk: strip the package path + class file name segments.
            String stripped = external;
            int segments = className.split("\\.").length + 1;
            for (int i = 0; i < segments; i++) {
                int slash = stripped.lastIndexOf('/');
                if (slash < 0) break;
                stripped = stripped.substring(0, slash + 1);
            }
            location = stripped;
        }
        return domainsByLocation.computeIfAbsent(location, loc -> {
            try {
                return new ProtectionDomain(new CodeSource(new URL(loc), (java.security.cert.Certificate[]) null), null);
            } catch (Exception e) {
                return TransformingClassLoader.class.getProtectionDomain();
            }
        });
    }
}
