package ac.cult.cultac.manager.datastore;

import ac.grim.grimac.api.storage.verbose.Verbose;
import ac.grim.grimac.api.storage.verbose.VerboseSchema;
import ac.grim.grimac.api.storage.verbose.VerboseTags;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Shared renderers capture strings and numbers, never engine enum classes or model tables. */
public final class SharedVerboseTags {
    /**
     * The names each tag's stored values index. The first renderer registered under a tag serves every engine
     * generation of the JVM, so it reads its names here, where a generation that knows more of them adds them.
     */
    private static final Map<String, List<String>> catalogs = new ConcurrentHashMap<>();

    private SharedVerboseTags() {}

    /** GrimAPI 1.6 caches declaration owners strongly; release only this stopped runtime. */
    public static void releaseDeclarations(ClassLoader owner) throws ReflectiveOperationException {
        var field = Verbose.class.getDeclaredField("DECLARED_BY_CLASS");
        field.setAccessible(true);
        var declarations = (Map<?, ?>) field.get(null);
        declarations.keySet().removeIf(key -> key instanceof Class<?> type && type.getClassLoader() == owner);
    }

    /**
     * Keeps the longer of the tag's names and {@code values}. A stored value indexes these names for as long as its
     * row exists, and generations of two builds write rows side by side, so a build may only add names after the ones
     * every earlier build stored.
     */
    private static synchronized void extend(String name, List<String> values) {
        List<String> known = catalogs.get(name);
        if (known == null || startsWith(values, known)) catalogs.put(name, List.copyOf(values));
        else if (!startsWith(known, values))
            throw new IllegalStateException(
                    "Verbose catalog " + name + " moves a stored name: " + difference(known, values));
    }

    private static boolean startsWith(List<String> names, List<String> start) {
        return names.size() >= start.size() && names.subList(0, start.size()).equals(start);
    }

    private static String difference(List<String> known, List<String> values) {
        int index = 0;
        while (known.get(index).equals(values.get(index))) index++;
        return "index " + index + " is " + known.get(index) + ", not " + values.get(index);
    }

    public static void registerEnum(String name, Enum<?>[] values, boolean lower) {
        extend(name, Arrays.stream(values).map(Enum::name).toList());
        VerboseTags.register(name, List.of(VerboseSchema.TypeTag.VI), (in, ctx, out, fmt) -> {
            List<String> labels = catalogs.get(name);
            int id = in.rvi();
            String text = id == 0 ? "null" : id > 0 && id <= labels.size() ? labels.get(id - 1) : "unknown(" + id + ")";
            out.append(lower ? text.toLowerCase(Locale.ROOT) : text);
        });
    }

    public static void register(String name, List<String> labels, boolean unsigned, String negative, String missing) {
        extend(name, labels);
        VerboseTags.register(
                name, List.of(unsigned ? VerboseSchema.TypeTag.VI : VerboseSchema.TypeTag.ZZ), (in, ctx, out, fmt) -> {
                    List<String> names = catalogs.get(name);
                    int id = unsigned ? in.rvi() : in.rzz();
                    out.append(
                            id < 0
                                    ? negative
                                    : id < names.size()
                                            ? names.get(id)
                                            : missing == null ? "unknown(" + id + ")" : missing);
                });
    }

    public enum Primitive {
        PACKET,
        OFFSET,
        NUMBER
    }

    public static void register(String name, Primitive primitive) {
        if (primitive == Primitive.PACKET) {
            VerboseTags.register(
                    name, List.of(VerboseSchema.TypeTag.STR), (in, ctx, out, fmt) -> out.append(in.rstr()));
        } else {
            VerboseTags.register(
                    name,
                    List.of(VerboseSchema.TypeTag.F64),
                    (in, ctx, out, fmt) -> out.append(number(in.rf64(), primitive == Primitive.NUMBER)));
        }
    }

    private static String number(double value, boolean standard) {
        if (standard && Math.abs(value) < 1e-7) return "0";
        if ((standard ? Math.abs(value) : value) < 0.001)
            return String.format("%.4E", value).replace("E-0", "E-");
        return String.format("%6f", value).replace("0.", ".");
    }
}
