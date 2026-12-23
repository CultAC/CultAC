package ac.cult.cultac.manager.config.managed;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jetbrains.annotations.Nullable;

/**
 * A config's values between JSON and the types a YAML file loads as: a boolean, a whole number as an {@link Integer}
 * where it fits, any other number as a {@link Double}, a text, a list or a map. {@code 20.0} is the whole number 20.
 */
public final class ConfigValues {
    static final int MAX_DEPTH = 6;
    /** The longest number a value may be written as; a longer one takes long to read. */
    private static final int MAX_NUMBER = 64;

    private static final BigDecimal MOST = BigDecimal.valueOf(Long.MAX_VALUE);

    private ConfigValues() {}

    /** @throws IllegalArgumentException for null, a number out of range or a value nested past {@link #MAX_DEPTH} */
    public static Object read(JsonElement json) {
        return read(json, 0);
    }

    private static Object read(JsonElement json, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("a value is nested too deep");
        if (json instanceof JsonArray array) {
            List<Object> list = new ArrayList<>(array.size());
            for (JsonElement item : array) list.add(read(item, depth + 1));
            return list;
        }
        if (json instanceof JsonObject object) {
            Map<String, Object> map = new LinkedHashMap<>();
            object.entrySet().forEach(item -> map.put(item.getKey(), read(item.getValue(), depth + 1)));
            return map;
        }
        if (!(json instanceof JsonPrimitive scalar)) throw new IllegalArgumentException("a value is null");
        if (scalar.isBoolean()) return scalar.getAsBoolean();
        if (scalar.isString()) return scalar.getAsString();
        return number(scalar);
    }

    private static Object number(JsonPrimitive scalar) {
        if (scalar.getAsString().length() > MAX_NUMBER) throw new IllegalArgumentException("a number is too long");
        double number = scalar.getAsDouble();
        if (!Double.isFinite(number)) throw new IllegalArgumentException("a number is out of range");
        if (number != Math.rint(number) || Math.abs(number) > MOST.doubleValue()) return number;
        long whole = scalar.getAsBigDecimal().longValue();
        return whole == (int) whole ? (Object) (int) whole : (Object) whole;
    }

    /** {@code value} as JSON, numbers as people write them: 0.0005 and 120, not 5.0E-4 and 120.0. */
    public static JsonElement json(@Nullable Object value) {
        return switch (value) {
            case null -> JsonNull.INSTANCE;
            case Boolean flag -> new JsonPrimitive(flag);
            case Double number when Double.isFinite(number) -> new JsonPrimitive(plain(number));
            case Float number when Float.isFinite(number) -> new JsonPrimitive(plain(number));
            case Integer number -> new JsonPrimitive(number);
            case Long number -> new JsonPrimitive(number);
            case List<?> list -> {
                JsonArray array = new JsonArray();
                for (Object item : list) array.add(json(item));
                yield array;
            }
            case Map<?, ?> map -> {
                JsonObject object = new JsonObject();
                map.forEach((key, item) -> object.add(String.valueOf(key), json(item)));
                yield object;
            }
            default -> new JsonPrimitive(String.valueOf(value));
        };
    }

    private static BigDecimal plain(double number) {
        BigDecimal plain = new BigDecimal(Double.toString(number)).stripTrailingZeros();
        return plain.scale() < 0 ? plain.setScale(0) : plain;
    }

    /** Whether both are the same value, whatever types their numbers have. */
    public static boolean same(@Nullable Object one, @Nullable Object other) {
        if (one instanceof Number a && other instanceof Number b) return a.doubleValue() == b.doubleValue();
        if (one instanceof List<?> a && other instanceof List<?> b) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) if (!same(a.get(i), b.get(i))) return false;
            return true;
        }
        if (one instanceof Map<?, ?> a && other instanceof Map<?, ?> b) {
            if (!a.keySet().equals(b.keySet())) return false;
            for (Map.Entry<?, ?> item : a.entrySet()) if (!same(item.getValue(), b.get(item.getKey()))) return false;
            return true;
        }
        return one == null ? other == null : one.equals(other);
    }

    /** The hex SHA-256 of {@code value}'s one spelling: compact JSON, the keys of every map sorted. */
    static String sha256(Object value) {
        return sha256(json(sorted(value)).toString().getBytes(StandardCharsets.UTF_8));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Object sorted(Object value) {
        if (value instanceof List<?> list)
            return list.stream().map(ConfigValues::sorted).toList();
        if (!(value instanceof Map<?, ?> map)) return value;
        Map<String, Object> sorted = new TreeMap<>();
        map.forEach((key, item) -> sorted.put(String.valueOf(key), sorted(item)));
        return Collections.unmodifiableMap(sorted);
    }
}
