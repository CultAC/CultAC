package ac.cult.cultac.network.routing;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.network.routing.NetworkSettings.Nats;
import ac.cult.cultac.network.routing.NetworkSettings.Redis;
import ac.grim.grimac.api.config.ConfigManager;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class NetworkSettingsTest {
    private static final byte[] FORWARDING = "forwarding".getBytes(StandardCharsets.UTF_8);

    private static ConfigManager config(Map<String, Object> values) {
        ConfigManager config = Mockito.mock(ConfigManager.class);
        Mockito.when(config.getStringElse(Mockito.anyString(), Mockito.any())).thenAnswer(invocation -> {
            Object value = values.get(invocation.<String>getArgument(0));
            return value == null ? invocation.getArgument(1) : value.toString();
        });
        Mockito.when(config.getBooleanElse(Mockito.anyString(), Mockito.anyBoolean()))
                .thenAnswer(invocation -> values.get(invocation.<String>getArgument(0)) instanceof Boolean set
                        ? set
                        : invocation.getArgument(1));
        return config;
    }

    private static NetworkSettings read(Map<String, Object> values, Map<String, String> env) {
        return NetworkSettings.read(config(values), env::get);
    }

    private static NetworkSettings redis(String username, String password) {
        return new NetworkSettings(
                NetworkSettings.REDIS, new Redis("cache:6379", username, password, false), null, "", "", "");
    }

    private static NetworkSettings nats(String username, String password, String token) {
        return new NetworkSettings(
                NetworkSettings.NATS, null, new Nats("host:4222", username, password, token, "", false), "", "", "");
    }

    private static NetworkSettings type(String type) {
        return new NetworkSettings(type, null, null, "", "", "");
    }

    private static Map<String, Object> block(String type) {
        Map<String, Object> values = new HashMap<>();
        values.put("network.type", type);
        values.put("network.redis.address", " cache:6380 ");
        values.put("network.redis.username", "default");
        values.put("network.redis.password", "redis-pw");
        values.put("network.redis.ssl", true);
        values.put("network.nats.address", "a:4222, b");
        values.put("network.nats.username", "user");
        values.put("network.nats.password", "nats-pw");
        values.put("network.nats.token", "");
        values.put("network.nats.credentials-file", "/etc/nats.creds");
        values.put("network.nats.ssl", false);
        values.put("network.secret", "config-secret");
        values.put("network.instance-id", "p3");
        values.put("cloud.proxy-id", "edge-1");
        return values;
    }

    @Test
    void readsTheChosenBlockOnly() {
        NetworkSettings settings = read(block("Redis"), Map.of());
        assertEquals(
                new NetworkSettings(
                        NetworkSettings.REDIS,
                        new Redis("cache:6380", "default", "redis-pw", true),
                        Nats.DEFAULT,
                        "config-secret",
                        "p3",
                        "edge-1"),
                settings);
        assertEquals(NetworkSettings.REDIS, settings.transport());

        NetworkSettings nats = read(block("NATS"), Map.of());
        assertEquals(new Nats("a:4222, b", "user", "nats-pw", "", "/etc/nats.creds", false), nats.nats());
        assertEquals(Redis.DEFAULT, nats.redis());
        assertEquals(List.of("nats://a:4222", "nats://b:4222"), nats.nats().servers());
    }

    @Test
    void anAddressIsHostAndAnOptionalPort() {
        assertEquals("cache:6379", new Redis("cache", "", "", false).server().toString());
        assertEquals(
                "cache:6380", new Redis(" cache:6380 ", "", "", false).server().toString());
        assertEquals("[::1]:6379", new Redis("[::1]", "", "", false).server().toString());
        assertEquals("::1", new Redis("[::1]:6380", "", "", false).server().host());
        assertEquals(
                List.of("tls://a:4222", "tls://[fe80::1]:4443", "tls://c:1"),
                new Nats("a, [fe80::1]:4443,, c:1 ,", "", "", "", "", true).servers());
        for (String bad : List.of(
                "",
                ":6379",
                "cache:",
                "cache:0",
                "cache:65536",
                "cache:x",
                "::1",
                "[::1",
                "[::1]x",
                "user@cache",
                "cache/0",
                "two words"))
            assertThrows(IllegalArgumentException.class, () -> new Redis(bad, "", "", false).server(), bad);
        assertThrows(IllegalArgumentException.class, () -> new Nats(" , ", "", "", "", "", false).servers());
        assertThrows(IllegalArgumentException.class, () -> new Nats("nats://a:4222", "", "", "", "", false).servers());
    }

    @Test
    void aCredentialOfSpacesIsKeptAsWritten() {
        NetworkSettings settings = read(Map.of("network.type", "redis", "network.redis.password", "  "), Map.of());
        assertEquals("  ", settings.redis().password());
        assertEquals("  ", settings.credential());
    }

    @Test
    void theCredentialIsThePasswordTheTokenOrUserAndPassword() {
        assertEquals("pw", redis("", "pw").credential());
        assertEquals("default:pw", redis("default", "pw").credential());
        assertEquals("default:", redis("default", "").credential());
        assertNull(redis("", "").credential());
        assertEquals("token", nats("user", "pw", "token").credential());
        assertEquals("user:pw", nats("user", "pw", "").credential());
        assertNull(nats("", "", "").credential());
        assertNull(type("redisbungee").credential());
        assertNull(NetworkSettings.OFF.credential());
    }

    @Test
    void theSigningKeyIsTheSecretThenThePlatformsThenOneDerivedFromTheCredential() throws Exception {
        NetworkSettings all = new NetworkSettings(
                NetworkSettings.REDIS, new Redis("cache", "", "pw", false), null, "config-secret", "", "");
        assertArrayEquals("config-secret".getBytes(StandardCharsets.UTF_8), all.resolveSecret(FORWARDING));

        NetworkSettings noSecret = redis("", "pw");
        assertArrayEquals(hmac("forwarding", "cultac-network-signing"), noSecret.resolveSecret(FORWARDING));

        byte[] derived = hmac("pw", "cultac-network-signing");
        assertArrayEquals(derived, noSecret.resolveSecret(null));
        assertArrayEquals(derived, noSecret.resolveSecret(new byte[0]));
        assertArrayEquals(derived, nats("", "", "pw").resolveSecret(null));
        assertFalse(Arrays.equals(derived, redis("", "other").resolveSecret(null)));
    }

    @Test
    void toStringLeavesTheCredentialsOut() {
        String text = new NetworkSettings(
                        NetworkSettings.NATS,
                        null,
                        new Nats("a:4222, b:4443", "natsuser", "natspw", "tok3n", "/etc/nats.creds", true),
                        "config-secret",
                        "p3",
                        "")
                .toString();
        for (String secret : List.of("config-secret", "natsuser", "natspw", "tok3n"))
            assertFalse(text.contains(secret), text);
        assertTrue(text.contains("address=a:4222, b:4443"), text);
        assertTrue(text.contains("secret=<set>"), text);

        String redis = read(block("redis"), Map.of()).toString();
        assertFalse(redis.contains("redis-pw"), redis);
        assertFalse(redis.contains("nats"), redis);
        assertTrue(redis.contains("address=cache:6380"), redis);
    }

    private static byte[] hmac(String key, String message) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
    }
}
