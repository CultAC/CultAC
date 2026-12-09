package ac.cult.loader.geyser;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The runtime's parent: this extension's own classes, then Geyser's class loader. Geyser's extension class loader
 * looks a class it lacks up in every other extension and warns about it; the runtime probes for classes that may not
 * exist (a Paper API, an optional library), so those lookups go to Geyser's loader directly.
 */
final class ExtensionParent extends ClassLoader {
    static {
        registerAsParallelCapable();
    }

    private final URLClassLoader extension;
    private final ClassLoader host;

    ExtensionParent(URLClassLoader extension) {
        super(extension.getParent());
        this.extension = extension;
        this.host = extension.getParent();
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (extension.findResource(name.replace('.', '/') + ".class") != null) return extension.loadClass(name);
        return host.loadClass(name);
    }

    @Override
    public URL getResource(String name) {
        URL own = extension.findResource(name);
        return own != null ? own : host.getResource(name);
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        Set<URL> resources = new LinkedHashSet<>(Collections.list(extension.findResources(name)));
        resources.addAll(Collections.list(host.getResources(name)));
        return Collections.enumeration(resources);
    }
}
