package ac.cult.cultac.dialog;

import ac.cult.blocksim.data.nbt.BinaryNbt;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundShowDialog;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomClickAction;
import ac.cult.cultac.utils.anticheat.LogUtil;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.jetbrains.annotations.Nullable;

/**
 * Shows {@link Dialog}s and runs their buttons, on any platform: CultAC writes the dialog to the client itself and takes
 * the clicks back out of the stream before the server sees them. Each viewer has at most one dialog that answers
 * clicks, the last one shown to them; a click on an older one, or on one that was closed, does nothing. Click ids carry
 * a token of this CultAC instance, so a proxy passes on the clicks of a dialog its backend's CultAC drew.
 */
public final class Dialogs {
    /**
     * Starts every click id this instance writes: {@code CLICK_PREFIX + <dialog id> + "/" + <button index>}, the exit
     * button's index one past the last button's.
     */
    static final String CLICK_PREFIX = "cultac:dialog/" + Long.toHexString(new SecureRandom().nextLong() >>> 1) + "/";

    private static final long MAX_PAYLOAD_HEAP = 65_536L;
    private static final Map<UUID, Shown> SHOWN = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT_ID = new AtomicInteger();

    /**
     * A dialog shown on {@code viewer}'s connection, whether CultAC checks it or not; a rejoin brings a new connection
     * under the same UUID, which it never answers.
     */
    record Shown(User viewer, int id, Dialog dialog) {}

    private Dialogs() {}

    /** Whether {@code viewer}'s client draws dialogs: a Java client on 1.21.6 or later, as CultAC talks to it. */
    public static boolean canShow(User viewer) {
        if (CultAPI.INSTANCE.getPlayerDataManager().isKnownBedrockPlayer(viewer.getUUID())) return false;
        return viewer.getCultConnection().runtime().supports(ClientboundPackets.SHOW_DIALOG);
    }

    /** The connection of the player {@code uuid} on this instance; null when CultAC holds none for them. */
    public static @Nullable User connection(UUID uuid) {
        return CultAPI.INSTANCE.getNetworkManager().getUser(uuid);
    }

    /** {@code user}'s connection as a {@link DialogViewer}. */
    public static DialogViewer viewer(User user) {
        return new ConnectionViewer(user);
    }

    private record ConnectionViewer(User user) implements DialogViewer {
        @Override
        public UUID id() {
            return user.getUUID();
        }

        @Override
        public void show(Dialog dialog) {
            Dialogs.show(user, dialog);
        }

        @Override
        public void close() {
            Dialogs.close(user);
        }

        @Override
        public void execute(Runnable task) {
            user.execute(task);
        }

        @Override
        public boolean online() {
            return !user.getCultConnection().disconnected();
        }
    }

    /** Shows {@code dialog} to {@code viewer} in place of any dialog of theirs, on their thread. */
    public static void show(User viewer, Dialog dialog) {
        viewer.execute(() -> {
            if (viewer.getEncoderState() != ConnectionPhase.PLAY
                    || viewer.getCultConnection().disconnected()) {
                LogUtil.debug("Dialog for " + viewer.getName() + " dropped: not in play");
                return;
            }
            int id = NEXT_ID.incrementAndGet();
            byte[] nbt = BinaryNbt.write(DialogNbt.encode(dialog, clickPrefix(id)));
            SHOWN.put(viewer.getUUID(), new Shown(viewer, id, dialog));
            viewer.write(new CultWrite(ClientboundShowDialog.inline(nbt), true));
        });
    }

    /** Closes {@code viewer}'s dialog, whatever it is, on their thread. */
    public static void close(User viewer) {
        viewer.execute(() -> {
            SHOWN.computeIfPresent(viewer.getUUID(), (uuid, shown) -> shown.viewer() == viewer ? null : shown);
            if (viewer.getEncoderState() == ConnectionPhase.PLAY) {
                viewer.write(new CultWrite(ClientboundPackets.CLEAR_DIALOG.opaqueValue(), true));
            }
        });
    }

    /** Forgets the dialog {@code viewer} was shown, once they left. */
    public static void forget(UUID uuid, @Nullable User viewer) {
        SHOWN.computeIfPresent(uuid, (key, shown) -> shown.viewer() == viewer ? null : shown);
    }

    /**
     * Runs the button {@code click} names when it is on the dialog {@code viewer} was last shown. Called on their
     * thread; true for any click on a dialog this instance drew, which the server must not see.
     */
    static boolean clicked(User viewer, ServerboundCustomClickAction click) {
        if (!click.id().startsWith(CLICK_PREFIX)) return false;
        Dialog.Button button = pick(SHOWN.get(viewer.getUUID()), viewer, click.id());
        Response response = response(click.payload().bytes());
        if (button == null || response == null) return true;
        try {
            button.onClick().accept(response);
        } catch (RuntimeException failed) {
            LogUtil.error("Dialog button for " + viewer.getName() + " failed", failed);
        }
        return true;
    }

    /** The button a click from {@code viewer} runs: one on the dialog last {@code shown} on that very connection. */
    static Dialog.@Nullable Button pick(@Nullable Shown shown, User viewer, String clickId) {
        if (shown == null || shown.viewer() != viewer) return null;
        return button(shown.dialog(), shown.id(), clickId);
    }

    /** The button of {@code dialog}, shown as {@code id}, that {@code clickId} names; null for another dialog's. */
    static Dialog.@Nullable Button button(Dialog dialog, int id, String clickId) {
        String prefix = clickPrefix(id);
        if (!clickId.startsWith(prefix)) return null;
        int index;
        try {
            index = Integer.parseInt(clickId.substring(prefix.length()));
        } catch (NumberFormatException notAButton) {
            return null;
        }
        if (index >= 0 && index < dialog.buttons().size())
            return dialog.buttons().get(index);
        return index == dialog.buttons().size() ? dialog.exit() : null;
    }

    private static String clickPrefix(int id) {
        return CLICK_PREFIX + id + "/";
    }

    /** The inputs a click carried; null when its payload is not a vanilla one. */
    static @Nullable Response response(byte[] payload) {
        if (payload.length == 1 && payload[0] == 0) return Response.EMPTY;
        try {
            if (!(BinaryNbt.read(payload, MAX_PAYLOAD_HEAP) instanceof NbtValue.Compound inputs)) return null;
            Map<String, Object> values = new HashMap<>();
            inputs.values().forEach((key, value) -> {
                if (value instanceof NbtValue.Text text) values.put(key, text.value());
                if (value instanceof NbtValue.Numeric number) values.put(key, number.value());
            });
            return new Response(values);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }
}
