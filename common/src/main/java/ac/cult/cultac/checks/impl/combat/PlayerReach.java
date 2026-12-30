package ac.cult.cultac.checks.impl.combat;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;

public final class PlayerReach extends ReachCheck {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("PlayerReach")
            .stableKey("cult.combat.player.reach")
            .description("Attacked a player from too far away")
            .build();

    public PlayerReach(CultPlayer player, ClientVisibilityProcessor visibility) {
        super(player, visibility, INFO);
    }

    @Override
    protected boolean targets(int type) {
        return type == EntityTypeIds.PLAYER;
    }

    @Override
    protected boolean judgesBedrock() {
        return false;
    }

    @Override
    protected boolean picksAlongHead() {
        // Through 26.2 LocalPlayer#getViewYRot delegates to LivingEntity while mounted. At pick(1)
        // that is the head yaw copied by the preceding Player#aiStep, with the current mouse pitch.
        // AbstractBoat#onPassengerTurned also turns the head when the mouse turns the player.
        ClientVersion version = player.getClientVersion();
        if (version.isNewerThanOrEquals(ClientVersion.V_1_21_11) && version.isOlderThan(ClientVersion.V_26_3)) {
            var vehicle = player.compensatedEntities.getSelf().getRiding();
            return vehicle != null && !vehicle.isBoat();
        }
        return false;
    }

    @Override
    protected Class<? extends Check> hitboxes() {
        return PlayerHitboxes.class;
    }
}
