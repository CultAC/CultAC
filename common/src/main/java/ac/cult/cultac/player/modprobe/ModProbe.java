package ac.cult.cultac.player.modprobe;

import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.modprobe.ModProbeCatalog.Entry;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundContainerClose;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.utils.inventory.ItemUtil;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import org.jetbrains.annotations.Nullable;

/**
 * Asks a Java client once per connection which of {@link ModProbeCatalog}'s translation keys it resolves.
 *
 * <p>One bundle opens an anvil, sets its input slot to items whose custom names are translatable components, closes it
 * and ends with a ping. AnvilScreen#slotChanged puts each name's resolved text in its name box, whose responder sends
 * a rename_item; ClientPacketListener#handleBundlePacket handles the bundle in one task, so no frame shows the screen
 * and every answer precedes the pong. A key the client does not know resolves to its empty fallback.
 *
 * <p>All state is the player's packet thread's, except {@link #result()}.
 */
public final class ModProbe {
    /** AnvilScreen's name box keeps this many characters of the item's name. */
    static final int NAME_LENGTH = 50;

    private static final int KEYS_PER_NAME = 4;
    /** Client ticks into the connection before the probe may go out. */
    private static final int FIRST_TICK = 40;
    /** Client ticks into the connection after which nothing more is asked. */
    private static final int LAST_TICK = 1200;
    /** ServerPlayer#nextContainerCounter numbers the server's containers 1 to 100. */
    private static final int WINDOW = 120;

    private static final String MENU = "minecraft:anvil";
    private static final List<BiConsumer<CultPlayer, ModProbeResult>> LISTENERS = new CopyOnWriteArrayList<>();

    private final CultPlayer player;
    private final String nonce = nonce();
    private final TreeSet<String> detected = new TreeSet<>();
    private int ticks;
    private boolean done;
    private boolean retried;
    private @Nullable List<Name> pending;
    private @Nullable List<Name> retry;
    private float lastYaw = Float.NaN;
    private float lastPitch;
    private boolean turned;
    private boolean eligible;
    private volatile ModProbeResult result = ModProbeResult.UNKNOWN;

    public ModProbe(CultPlayer player) {
        this.player = player;
    }

    /** {@code listener} gets each probed player's result once, on that player's packet thread. */
    public static void onResult(BiConsumer<CultPlayer, ModProbeResult> listener) {
        LISTENERS.add(listener);
    }

    public ModProbeResult result() {
        return result;
    }

    /** Why {@link #result()} is still {@link ModProbeResult#UNKNOWN}. */
    public enum Wait {
        /** client-mod-probe is off. */
        OFF,
        /** A Bedrock or pre-1.20.5 client, a pre-1.21.2 client that ended no tick, or an observe-only player. */
        UNSUPPORTED,
        /** The probe may still run this connection, or is waiting for the client's answer. */
        PENDING,
        /** The probe's window closed without an answer; it does not run again this connection. */
        MISSED
    }

    /** Why nothing is known yet, on the player's packet thread. */
    public Wait waiting() {
        if (!CultAPI.INSTANCE.getConfigManager().isClientModProbe()) return Wait.OFF;
        if (!(done && eligible) && !supported()) return Wait.UNSUPPORTED;
        return done ? Wait.MISSED : Wait.PENDING;
    }

    /**
     * A movement's look. MouseHandler#turnPlayer turns the player only while no screen holds the mouse, so a tick whose
     * look changed had no chat, pause menu, inventory or loading screen open, which the server does not track.
     */
    public void looked(float yaw, float pitch, boolean riding) {
        // Entity#positionRider turns a rider's yaw with its vehicle; no vehicle moves the pitch.
        if (!Float.isNaN(lastYaw) && ((!riding && yaw != lastYaw) || pitch != lastPitch)) turned = true;
        lastYaw = yaw;
        lastPitch = pitch;
    }

    /** A look the server set: a teleport's acknowledged look, or the start of the next movement's look. */
    public void lookSet(float yaw, float pitch) {
        lastYaw = yaw;
        lastPitch = pitch;
        turned = false;
    }

    /** The client turned to a look the server does not know yet; the next movement's look is not the mouse's. */
    public void lookUnknown() {
        lastYaw = Float.NaN;
        turned = false;
    }

    /** Whether a movement this client tick turned the look with the mouse. */
    public boolean turned() {
        return turned;
    }

    public void clientTickEnded() {
        boolean screenless = turned;
        turned = false;
        if (done || pending != null) return;
        if (++ticks < FIRST_TICK) return;
        if (!eligible) eligible = supported();
        if (ticks > LAST_TICK) {
            if (retry != null) finishAnswered();
            done = true;
            return;
        }
        if (!screenless || !mayProbe()) return;
        if (retry != null) {
            List<Name> singles = retry;
            if (send(singles)) retry = null;
            return;
        }
        List<Name> names = new ArrayList<>();
        names.add(new Name(
                List.of(new Entry("", "", "cultac." + nonce), new Entry("", "", ModProbeCatalog.VANILLA_KEY))));
        List<Entry> entries = ModProbeCatalog.ENTRIES;
        for (int from = 0; from < entries.size(); from += KEYS_PER_NAME) {
            names.add(new Name(entries.subList(from, Math.min(from + KEYS_PER_NAME, entries.size()))));
        }
        send(names);
    }

    /** Whether {@code name} is an answer to the probe, which the server must not see. */
    public boolean onRename(String name) {
        List<Name> names = pending;
        if (names == null || !name.startsWith(nonce)) return false;
        int bar = name.indexOf('|', nonce.length());
        if (bar < 0) return false;
        int index;
        try {
            index = Integer.parseInt(name.substring(nonce.length(), bar), Character.MAX_RADIX);
        } catch (NumberFormatException malformed) {
            return false;
        }
        if (index < 0 || index >= names.size()) return false;
        Name asked = names.get(index);
        if (asked.answer == null) {
            asked.answer = name.substring(bar + 1);
            asked.cut = name.length() >= NAME_LENGTH;
        }
        return true;
    }

    /** Whether a probe bundle may go out now: nothing the server knows of is on the client's screen. */
    private boolean mayProbe() {
        return CultAPI.INSTANCE.getConfigManager().isClientModProbe()
                && supported()
                && player.canSendPlayPackets()
                && player.openWindow.screenFree();
    }

    /** The probe counts its window in client tick ends, which a client before 1.21.2 may never send. */
    private boolean supported() {
        return !player.isBedrockMovement()
                && !player.isObserveOnly()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_20_5)
                && (ticks > 0 || player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2));
    }

    private boolean send(List<Name> names) {
        CultPlayer.TrackedTransaction proof = player.createTrackedTransactionPacketForBundle();
        if (proof == null) return false;
        List<CultWrite> writes = new ArrayList<>(names.size() + 3);
        writes.add(new CultWrite(new ClientboundOpenScreen(WINDOW, MENU), true));
        for (int index = 0; index < names.size(); index++) {
            writes.add(new CultWrite(
                    new InventoryPackets.Slot(WINDOW, 0, 0, item(prefix(index), names.get(index).keys)), true));
        }
        writes.add(new CultWrite(new ClientboundContainerClose(WINDOW), true));
        writes.add(proof.packet());
        pending = names;
        player.latencyUtils.addRealTimeTask(proof.transaction(), this::answered);
        player.user.write(writes, true);
        return true;
    }

    private String prefix(int index) {
        return nonce + Integer.toString(index, Character.MAX_RADIX) + "|";
    }

    private static SimItemStack item(String prefix, List<Entry> keys) {
        List<NbtValue> parts = new ArrayList<>(keys.size() * 2);
        for (Entry entry : keys) {
            if (!parts.isEmpty()) parts.add(text("text", "|"));
            var translated = new LinkedHashMap<String, NbtValue>();
            translated.put("translate", new NbtValue.Text(entry.key()));
            translated.put("fallback", new NbtValue.Text(""));
            parts.add(new NbtValue.Compound(translated));
        }
        var name = new LinkedHashMap<String, NbtValue>();
        name.put("text", new NbtValue.Text(prefix));
        name.put("extra", new NbtValue.Sequence(parts));
        SimItemStack stack = ItemUtil.modelItems().stack("minecraft:paper", 1);
        stack.setComponent("minecraft:custom_name", new NbtValue.Compound(name));
        return stack;
    }

    private static NbtValue text(String field, String value) {
        var fields = new LinkedHashMap<String, NbtValue>();
        fields.put(field, new NbtValue.Text(value));
        return new NbtValue.Compound(fields);
    }

    /** The client handled the bundle: every answer it gives has arrived. */
    private void answered() {
        List<Name> names = pending;
        pending = null;
        if (names == null || done) return;
        List<Entry> unsaid = new ArrayList<>();
        int first = 0;
        if (!retried) {
            Name control = names.get(0);
            if (control.answer == null) {
                finish(
                        names.stream().anyMatch(name -> name.answer != null)
                                ? ModProbeResult.UNRELIABLE
                                : ModProbeResult.UNKNOWN);
                return;
            }
            Boolean[] resolved = resolved(2, control.answer, control.cut);
            if (!Boolean.FALSE.equals(resolved[0]) || !Boolean.TRUE.equals(resolved[1])) {
                finish(ModProbeResult.UNRELIABLE);
                return;
            }
            first = 1;
        }
        for (Name name : names.subList(first, names.size())) {
            Boolean[] resolved = resolved(name.keys.size(), name.answer, name.cut);
            for (int key = 0; key < resolved.length; key++) {
                Entry entry = name.keys.get(key);
                if (resolved[key] == null) unsaid.add(entry);
                else if (resolved[key]) detected.add(entry.id() + " " + entry.name());
            }
        }
        if (!retried && !unsaid.isEmpty()) {
            retried = true;
            List<Name> singles = new ArrayList<>(unsaid.size());
            for (Entry entry : unsaid) singles.add(new Name(List.of(entry)));
            retry = singles;
            return;
        }
        finishAnswered();
    }

    private void finishAnswered() {
        retry = null;
        finish(new ModProbeResult(ModProbeResult.State.ANSWERED, List.copyOf(detected)));
    }

    /**
     * Whether the client resolved each of the {@code count} keys of a name it answered with {@code answer}: null where
     * the answer does not say, as for all of them without an answer. {@code cut} is whether the name box filled up.
     */
    static Boolean[] resolved(int count, @Nullable String answer, boolean cut) {
        Boolean[] resolved = new Boolean[count];
        if (answer == null) return resolved;
        if (count == 1) {
            resolved[0] = !answer.isEmpty();
            return resolved;
        }
        String[] parts = answer.split("\\|", -1);
        if (parts.length > count || parts.length < count && !cut) return resolved;
        for (int part = 0; part < parts.length; part++) {
            boolean last = part == parts.length - 1;
            if (!parts[part].isEmpty()) resolved[part] = true;
            else if (!last || !cut) resolved[part] = false;
        }
        return resolved;
    }

    private void finish(ModProbeResult outcome) {
        done = true;
        result = outcome;
        for (var listener : LISTENERS) listener.accept(player, outcome);
    }

    private static String nonce() {
        var random = ThreadLocalRandom.current();
        char[] letters = new char[3];
        for (int index = 0; index < letters.length; index++) letters[index] = (char) ('a' + random.nextInt(26));
        return new String(letters);
    }

    private static final class Name {
        final List<Entry> keys;

        @Nullable
        String answer;

        boolean cut;

        Name(List<Entry> keys) {
            this.keys = keys;
        }
    }
}
