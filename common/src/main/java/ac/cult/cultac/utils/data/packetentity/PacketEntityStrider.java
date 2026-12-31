package ac.cult.cultac.utils.data.packetentity;

import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.AttributeModifier;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

public class PacketEntityStrider extends PacketEntityRideable {
    private static final String SUFFOCATING_MODIFIER_ID = "minecraft:suffocating";
    private static final AttributeModifier SUFFOCATING_MODIFIER =
            new AttributeModifier(SUFFOCATING_MODIFIER_ID, -0.34F, AttributeModifier.Operation.ADD_MULTIPLIED_BASE);

    private double warmSpeed = movementSpeedAttribute;
    private double suffocatingSpeed = movementSpeedAttribute + movementSpeedAttribute * -0.34F;
    private DesyncStatus inLavaAfterTick = DesyncStatus.UNKNOWN;
    private int lastTick;
    private float walkAnimationSpeed = 0.0F;
    private float walkAnimationPosition = 0.0F;

    public PacketEntityStrider(CultPlayer player, int entityId, int type, double x, double y, double z) {
        super(player, entityId, type, x, y, z);
    }

    /** Entity#isInLava as the strider's tick in client tick {@code tick} leaves it. */
    public void leaveTick(int tick, DesyncStatus inLava) {
        lastTick = tick;
        inLavaAfterTick = inLava;
    }

    /**
     * The lava contact Strider#tick reads for its warmth in client tick {@code tick}, before Entity#baseTick updates
     * it: the one the tick before left. UNKNOWN when that tick was not simulated.
     */
    public DesyncStatus inLavaBeforeTick(int tick) {
        return lastTick + 1 == tick ? inLavaAfterTick : DesyncStatus.UNKNOWN;
    }

    @Override
    public void onRejectedTickEnd(int clientTick) {
        super.onRejectedTickEnd(clientTick);
        lastTick--;
    }

    /** The server's movement_speed, whose suffocating modifier the client's own Strider#tick replaces. */
    public void onMovementSpeed(AttributeSnapshot snapshot, ToDoubleFunction<AttributeSnapshot> value) {
        List<AttributeModifier> modifiers = new ArrayList<>(snapshot.modifiers());
        modifiers.removeIf(modifier -> modifier.id().equals(SUFFOCATING_MODIFIER_ID));
        warmSpeed = value.applyAsDouble(new AttributeSnapshot(snapshot.attribute(), snapshot.base(), modifiers));
        modifiers.add(SUFFOCATING_MODIFIER);
        suffocatingSpeed = value.applyAsDouble(new AttributeSnapshot(snapshot.attribute(), snapshot.base(), modifiers));
    }

    /** The movement_speed after Strider#tick's setSuffocating, which a strider without AI does not run. */
    public double movementSpeed(boolean suffocating) {
        if (noAI) return movementSpeedAttribute;
        return suffocating ? suffocatingSpeed : warmSpeed;
    }

    public void updateWalkAnimation(Vec3 from, Vec3 to) {
        double dx = to.x - from.x;
        double dz = to.z - from.z;
        float targetSpeed = Math.min((float) Math.sqrt(dx * dx + dz * dz) * 4.0F, 1.0F);
        walkAnimationSpeed += (targetSpeed - walkAnimationSpeed) * 0.4F;
        walkAnimationPosition += walkAnimationSpeed;
    }

    public void handleDamageEvent() {
        // MCP-Reborn LivingEntity#handleDamageEvent writes walkAnimation.speed directly.
        walkAnimationSpeed = 1.5F;
    }

    /** {@code roundedMth}: Mth rounds its table index for a Java client from 26.4. */
    public double getPassengerAttachmentYOffset(boolean roundedMth) {
        float speed = Math.min(0.25F, walkAnimationSpeed);
        float position = walkAnimationPosition * (isBaby ? 3.0F : 1.0F);
        float cos = roundedMth ? VanillaMath.roundedCos(position * 1.5F) : VanillaMath.cos(position * 1.5F);
        return 0.12F * cos * 2.0F * speed;
    }
}
