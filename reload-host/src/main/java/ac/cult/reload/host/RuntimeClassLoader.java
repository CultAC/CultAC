package ac.cult.reload.host;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.UnaryOperator;

/** Private implementation classes have no parent fallback, even on the first generation. */
public final class RuntimeClassLoader extends URLClassLoader {
    static {
        registerAsParallelCapable();
    }

    private final UnaryOperator<byte[]> transformer;
    private final ProtectionDomain domain;

    public RuntimeClassLoader(URL artifact, ClassLoader parent) {
        this(artifact, parent, null);
    }

    /** @param transformer rewrites each runtime class before it is defined, or null to define them as shipped */
    public RuntimeClassLoader(URL artifact, ClassLoader parent, UnaryOperator<byte[]> transformer) {
        super(new URL[] {artifact}, parent);
        this.transformer = transformer;
        this.domain = new ProtectionDomain(new CodeSource(artifact, (Certificate[]) null), null, this, null);
    }

    private static boolean privateClass(String name) {
        return name.startsWith("ac.cult.cultac.") || name.startsWith("ac.cult.blocksim.");
    }

    /**
     * The data store outlives a generation, so its package is the loader's, apart from the classes an engine ships in
     * it. {@link RuntimeArtifact#inspect} refuses an engine that ships one the loader has.
     */
    private boolean storeClass(String name) {
        return name.startsWith(RuntimeArtifact.STORE_PACKAGE)
                && findResource(name.replace('.', '/') + ".class") == null;
    }

    private static boolean sharedClass(String name) {
        return name.startsWith("java.")
                || name.startsWith("javax.")
                || name.startsWith("jdk.")
                || name.startsWith("ac.cult.reload.")
                || name.startsWith("ac.grim.grimac.")
                || name.startsWith("org.bukkit.")
                || name.startsWith("io.papermc.paper.")
                || name.startsWith("net.minecraft.")
                || name.startsWith("com.mojang.")
                || name.startsWith("com.velocitypowered.")
                || name.startsWith("net.fabricmc.")
                || name.startsWith("me.lucko.fabric.")
                || name.startsWith("org.spongepowered.")
                || name.startsWith("io.netty.")
                || name.startsWith("com.google.gson.")
                || name.startsWith("com.google.common.")
                || name.startsWith("it.unimi.dsi.fastutil.")
                || name.startsWith("org.joml.")
                || name.startsWith("net.kyori.")
                || name.startsWith("org.slf4j.")
                || name.startsWith("org.geysermc.")
                || name.startsWith("org.cloudburstmc.")
                || name.startsWith("com.nukkitx.")
                || name.startsWith("com.viaversion.")
                || name.startsWith("com.zaxxer.")
                || name.startsWith("org.sqlite.")
                || name.startsWith("com.mongodb.")
                || name.startsWith("org.bson.")
                || name.startsWith("net.luckperms.")
                || name.startsWith("me.clip.placeholderapi.");
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            var type = findLoadedClass(name);
            if (type == null) {
                if (storeClass(name) || sharedClass(name)) type = getParent().loadClass(name);
                else if (privateClass(name)) type = findClass(name);
                else {
                    try {
                        type = findClass(name);
                    } catch (ClassNotFoundException absent) {
                        type = getParent().loadClass(name);
                    }
                }
            }
            if (resolve) resolveClass(type);
            return type;
        }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (transformer == null) return super.findClass(name);
        var resource = findResource(name.replace('.', '/') + ".class");
        if (resource == null) throw new ClassNotFoundException(name);
        byte[] bytes;
        try (var input = resource.openStream()) {
            bytes = transformer.apply(input.readAllBytes());
        } catch (IOException | RuntimeException unreadable) {
            throw new ClassNotFoundException(name, unreadable);
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            String packageName = name.substring(0, dot);
            if (getDefinedPackage(packageName) == null) {
                try {
                    definePackage(packageName, null, null, null, null, null, null, null);
                } catch (IllegalArgumentException definedConcurrently) {
                }
            }
        }
        return defineClass(name, bytes, 0, bytes.length, domain);
    }

    @Override
    public URL getResource(String name) {
        var own = findResource(name);
        return own == null ? getParent().getResource(name) : own;
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        Set<URL> resources = new LinkedHashSet<>(Collections.list(findResources(name)));
        if (!name.startsWith("META-INF/services/") && !name.startsWith("ac/cult/")) {
            resources.addAll(Collections.list(getParent().getResources(name)));
        }
        return Collections.enumeration(resources);
    }
}
