package ac.cult.cultac.checks.impl.badpackets;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerCombatKill;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHealth;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundClientCommand;
import ac.cult.cultac.protocol.value.ClientCommandAction;
import ac.cult.cultac.protocol.value.GameEventType;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;

@CheckData(
        name = "BadPacketsM",
        stableKey = "cult.badpackets.respawn_alive",
        description = "Tried to respawn while alive",
        experimental = true)
public class BadPacketsM extends Check implements CheckListener {
    public BadPacketsM(final CultPlayer player) {
        super(player);
    }

    // not a boolean because the server could send packets that cause
    // the client to send a respawn packet before it receives the first
    private int exempt;
    // Whether a DeathScreen, or the confirmation its "Title Screen" button opens, may be the client's screen.
    private boolean menu;
    // Health packets sent that leave LivingEntity#isDeadOrDying true, and how many of them a handled health above 0 came
    // after. Without a death screen Gui#tick (before 26.2 Minecraft#tick) runs setScreen(null), which respawns the
    // player, in every tick it is true.
    private int deathsSent;
    private int deathsRestored;

    @Override
    protected void onResume() {
        menu = true;
    }

    @CultPacketHandler
    public void onClientCommand(
            PacketReceiveEvent<ServerboundClientCommand> event, CultPlayer player, ServerboundClientCommand packet) {
        if (packet.action() != ClientCommandAction.PERFORM_RESPAWN) {
            return;
        }

        if (exempt > 0) {
            exempt--;
            return;
        }

        if (!player.compensatedEntities.getSelf().isDead && !menu && deathsSent == deathsRestored) {
            flag(); // don't cancel in case of a false positive
        }

        // DeathScreen's respawn button only disables itself, and health above 0 leaves the screen up. A resize
        // enables the button again, and "Title Screen" then "Respawn" sends one more as it closes the screen.
        if (player.compensatedEntities.getSelf().isDead && player.packetStateData.showsDeathScreen) menu = true;
    }

    @CultPacketHandler
    public void onGameEvent(
            PacketSendEvent<ClientboundGameEvent> event, CultPlayer player, ClientboundGameEvent packet) {
        if (packet.event() == GameEventType.WIN_GAME) {
            if (packet.param() != 0 && packet.param() != 1) {
                return; // client ignores this
            }

            player.sendTransaction();
            player.latencyUtils.addRealTimeTaskNow(() -> {
                // we COULD get a death combat packet while the credits are rolling, (IF packet.param() == 1)
                // but this can only cause at most one false negative (for each of this packet sent)
                exempt++;
                menu = false;
            });
        }

        if (packet.event() == GameEventType.IMMEDIATE_RESPAWN) {
            player.sendTransaction();
            final boolean enabled = packet.param() == 0f;
            player.latencyUtils.addRealTimeTaskNow(() -> player.packetStateData.showsDeathScreen = enabled);
        }
    }

    @CultPacketHandler
    public void onPlayerCombatKill(
            PacketSendEvent<ClientboundPlayerCombatKill> event, CultPlayer player, ClientboundPlayerCombatKill packet) {
        if (packet.playerId() == player.entityID) {
            player.sendTransaction();
            player.latencyUtils.addRealTimeTaskNow(this::onDeathCombatEvent);
        }
    }

    private void onDeathCombatEvent() {
        if (player.packetStateData.showsDeathScreen) {
            menu = true;
        } else {
            exempt++;
        }
    }

    @CultPacketHandler
    public void onSetEntityData(PacketSendEvent<EntityMetadata> event, CultPlayer player, EntityMetadata packet) {
        if (packet.id() != player.entityID) return;
        EntityMetadata.Entry health =
                WatchableIndexUtil.getIndex(packet.packedItems(), WatchableIndexUtil.LIVING_HEALTH);
        if (health != null && health.value() instanceof Float value) onHealthSent(event, value);
    }

    @CultPacketHandler
    public void onSetHealth(
            PacketSendEvent<ClientboundSetHealth> event, CultPlayer player, ClientboundSetHealth packet) {
        onHealthSent(event, packet.health());
    }

    private void onHealthSent(PacketSendEvent<?> event, float health) {
        if (health <= 0.0F) {
            deathsSent++;
            return;
        }
        int before = deathsSent;
        if (before == deathsRestored) return;
        // Only a ping written after the packet proves the client handled it.
        event.getTasksAfterSend()
                .add(() -> player.latencyUtils.addRealTimeTaskNext(() -> deathsRestored = before));
    }

    public void onRespawn() {
        menu = false; // the client closes any open screens on respawn
    }

    public void onLogin() {
        menu = false; // the new player's level loading screen replaces the death screen
    }

    // the menu is actually kept when the player's health is set to >0
    public void onDeath() {
        if (player.packetStateData.showsDeathScreen) {
            menu = true;
        }
    }
}
