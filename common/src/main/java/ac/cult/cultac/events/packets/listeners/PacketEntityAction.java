package ac.cult.cultac.events.packets.listeners;

import ac.cult.blocksim.data.FluidTags;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsQ;
import ac.cult.cultac.checks.impl.elytra.ElytraA;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAiStepSprint;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAiStepSprint.SprintBlock;
import ac.cult.cultac.checks.impl.sprint.SprintI;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.value.MovementEffect;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.RidingJumpCharge;
import ac.cult.cultac.utils.data.SprintingState;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.inventory.ClientGlider;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.nmsutil.ClientFluidQueries;
import ac.cult.cultac.utils.nmsutil.RiptideUtil;
import org.jetbrains.annotations.Nullable;

public class PacketEntityAction {

    // LOW
    @CultPacketHandler
    public void onPlayerCommand(
            PacketReceiveEvent<ServerboundPlayerCommand> event, CultPlayer player, ServerboundPlayerCommand packet) {
        // Bedrock commands have already been consumed at their movement phase.
        if (player.isBedrockMovement()) return;
        switch (packet.action()) {
            case START_SPRINTING:
                // A start no LocalPlayer#aiStep announces stays from the server; the client's flag drives its travel.
                SprintBlock blocked = JavaAiStepSprint.startBlock(player);
                if (blocked != null) {
                    // A forced crouch is reported only where the place the previous tick left the player is certain.
                    if (blocked != SprintBlock.CROUCHING || JavaAiStepSprint.crouchCertain(player)) {
                        player.checkManager.getCheck(SprintI.class).onStartBlocked(blocked);
                        player.sprintState.onStartReported();
                    }
                    if (!player.isObserveOnly()) {
                        event.setCancelled(true);
                        player.onPacketCancel();
                    }
                }
                if (player.usesModernJavaItemUse()) player.clientItemUse.startedSprinting(player.getClientVersion());
                player.isSprinting = true;
                player.sprintClearedAsPassenger = false;
                player.sprintMaybeClearedAsPassenger = false;
                player.sprintState.onAnnouncedStart(
                        player.compensatedEntities.vehicles.hasClientPlayerPassengerState());
                player.vehicleData.camelSprintingState = SprintingState.STARTED;
                break;
            case STOP_SPRINTING:
                player.isSprinting = false;
                player.sprintState.onAnnouncedStop();
                player.vehicleData.camelSprintingState = SprintingState.STOPPED;
                break;
            case START_FLYING_WITH_ELYTRA:
                boolean grounded = player.checkManager.getSimulationProcessor().glideStartOnGround();
                // Only a TridentItem#releaseUsing spin lifts a player on ground before LocalPlayer#aiStep reads
                // onGround, so a glide start after a release on the ground follows a spin.
                boolean released = RiptideUtil.releasedOnTheGround(player);
                if (released) player.packetStateData.riptideReleaseCertain = true;
                if (grounded && !released
                        || lavaPreventsGlideActivation(player)
                        || RiptideUtil.glideStartsInWater(player)
                        || provenStateForbidsGlide(player)) {
                    rejectGlideStart(event, player);
                    break;
                }

                // ElytraA evaluates the pre-command glide state after the
                // grounded rejection, but before equipment validation.
                player.checkManager.getCheck(ElytraA.class).onStartGliding(event);

                if (canGlideUsingEquippedItem(player)) {
                    if (!player.isBedrockMovement() && player.packetStateData.glidingBeforeClientAction == null)
                        player.packetStateData.glidingBeforeClientAction = player.isGliding;
                    if (!released && !player.isGliding && !event.isCancelled())
                        player.checkManager.getSimulationProcessor().commitAirborneGlideStart();
                    // The pose follows in Player#updatePlayerPose, after this tick's aiStep.
                    player.isGliding = true;
                } else if (rejectGlideStart(event, player) && hotbarHoldsMainHandGlider(player)) {
                    // The client can select a glider after sending its slot and glides until handling the resent flags.
                    if (player.packetStateData.glidingBeforeClientAction == null)
                        player.packetStateData.glidingBeforeClientAction = player.isGliding;
                    player.isGliding = true;
                }
                break;
            case START_JUMPING_WITH_HORSE:
                PacketEntityNautilus nautilus = player.compensatedEntities.vehicles.getVelocityMovementVehicle()
                                instanceof PacketEntityNautilus value
                        ? value
                        : null;
                if (nautilus != null) {
                    // LocalPlayer#aiStep releases after the nautilus's whole tick, whose cooldown tail runs at the
                    // client tick end, so the tick end judges AbstractNautilus#onPlayerJump after that tail. Unlike
                    // AbstractHorse#onPlayerJump, it does not clamp a negative amount.
                    nautilus.nextPendingJumpScale = pendingJumpScale(packet.data());
                    break;
                }
                PacketEntityHorse horse = player.compensatedEntities.vehicles.getClientVisibleHorseRoot();
                // Camel#onPlayerJump also needs no dash cooldown and the ground, as Camel#tick's move and cooldown
                // tail leave them before this release. The client tick end judges them after both have run.
                int data = packet.data();
                if (horse != null && !(horse instanceof PacketEntityCamel)) {
                    Integer charged = chargedReleaseData(event, player, packet);
                    if (charged != null && charged == RidingJumpCharge.NO_RELEASE) break;
                    if (charged != null) data = charged;
                }
                if (horse != null && horse.hasSaddle) {
                    // AbstractHorse#onPlayerJump clamps a negative amount to 0, and only a non-negative one allows
                    // stand sliding and calls standIfPossible(). LocalPlayer#aiStep sends a negative amount for a
                    // jump held through a camel's dash cooldown: getJumpCooldown() skips the riding block, so
                    // jumpRidingTicks keeps the last release's -10 and then counts up from it while the jump is held.
                    int jumpAmount = data;
                    // MCP-Reborn ClientLevel#tickNonPassenger ticks the root
                    // horse before tickPassenger runs LocalPlayer#rideTick.
                    // LocalPlayer#aiStep calls onPlayerJump(...) during that
                    // later passenger tick, so START_RIDING_JUMP can only arm
                    // the next client horse tick, not the already-finished
                    // tick whose ServerboundMoveVehiclePacket is about to be
                    // serialized by LocalPlayer#tick. The same callback also
                    // sets AbstractHorse#allowStandSliding and calls
                    // standIfPossible() for that next tick.
                    horse.nextHorseJump = pendingJumpScale(Math.max(jumpAmount, 0));
                    if (jumpAmount >= 0) {
                        horse.nextAllowStandSliding = true;
                        // Before 1.21.5, Entity#isEffectiveAi is !level().isClientSide, so the client horse never
                        // stands.
                        if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_5)) {
                            horse.armClientRidingJumpStand();
                        }
                    }
                }
                break;
            default:
                break;
        }
    }

    /** PlayerRideableJumping#getPlayerJumpPendingScale. */
    private static float pendingJumpScale(int jumpAmount) {
        return jumpAmount >= 90 ? 1.0F : 0.4F + 0.4F * jumpAmount / 90.0F;
    }

    /**
     * The START_RIDING_JUMP data LocalPlayer#aiStep's charge lets this release send, when it differs from the packet's;
     * NO_RELEASE when no release can be sent now, null when the server receives the packet's data: it is that charge,
     * the charge is not known, or the packet is left unmodified.
     */
    @Nullable
    private static Integer chargedReleaseData(
            PacketReceiveEvent<ServerboundPlayerCommand> event, CultPlayer player, ServerboundPlayerCommand packet) {
        if (player.getClientVersion().isOlderThan(ClientVersion.V_1_21_2)) return null;
        Integer charged =
                player.ridingJumpCharge.releaseData(player.compensatedEntities.vehicles.ridingJumpable());
        if (charged == null || charged == packet.data()) return null;
        if (!player.checkManager.getCheck(BadPacketsQ.class).onReleaseBeyondCharge(packet.data(), charged)) {
            return null;
        }
        if (charged == RidingJumpCharge.NO_RELEASE) {
            event.setCancelled(true);
            player.onPacketCancel();
        } else {
            event.replace(new ServerboundPlayerCommand(packet.entityId(), packet.action(), charged));
        }
        return charged;
    }

    static boolean lavaPreventsGlideActivation(CultPlayer player) {
        // 26.3+
        if (!ClientFluidQueries.usesTagBasedFluidRules(player)) return false;
        // Entity#baseTick refreshes fluids before LocalPlayer#aiStep attempts
        // gliding. The previous prediction sampled the preceding tick's start.
        for (SimpleCollisionBox box : RiptideUtil.glideStartBoxes(player)) {
            if (ClientFluidQueries.depth(player, box, FluidTags.LAVA) <= 0.0D) return false;
        }
        return true;
    }

    /**
     * LivingEntity#canGlide: an effect or a vehicle applies at the ping that trails its packet, which the client answers
     * before its next tick, so the applied state is the client's.
     */
    private static boolean provenStateForbidsGlide(CultPlayer player) {
        return player.compensatedEntities.hasPotionEffect(MovementEffect.LEVITATION)
                || player.inVehicle();
    }

    /** Whether this call left a correction pending that the resent flags precede. */
    private boolean rejectGlideStart(PacketReceiveEvent event, CultPlayer player) {
        if (player.isObserveOnly()) return false;
        // A grounded start or ghost glider must be resynchronized.
        final SetbackTeleportUtil setbackUtil = player.getSetbackTeleportUtil();
        boolean pending = setbackUtil.isPendingSetback();
        // The flags precede the correction, so its acceptance proves the client handled them.
        player.resyncPose();
        setbackUtil.executeForceResync("elytra");
        event.setCancelled(true);
        player.onPacketCancel();
        return !pending && setbackUtil.isPendingSetback();
    }

    private boolean canGlideUsingEquippedItem(CultPlayer player) {
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            SimItemStack itemStack = getEquippedItem(player, slot);
            if (canGlideUsing(itemStack, slot)) {
                return true;
            }
        }

        return false;
    }

    /** Whether a hotbar slot holds a main-hand glider, which Minecraft#handleKeybinds can select before aiStep. */
    private static boolean hotbarHoldsMainHandGlider(CultPlayer player) {
        Inventory inventory = player.getInventory().inventory;
        for (int slot = 0; slot < 9; slot++) {
            SimItemStack stack = inventory.getInventoryStorage().getItem(Inventory.HOTBAR_OFFSET + slot);
            if (stack != null && canGlideUsing(stack, EquipmentSlot.MAINHAND)) return true;
        }
        return false;
    }

    private static boolean canGlideUsing(SimItemStack itemStack, EquipmentSlot slot) {
        return ClientGlider.canUse(itemStack, slot);
    }

    private SimItemStack getEquippedItem(CultPlayer player, EquipmentSlot slot) {
        return switch (slot) {
            case MAINHAND -> player.getInventory().getHeldItem();
            case OFFHAND -> player.getInventory().getOffHand();
            case FEET -> player.getInventory().getBoots();
            case LEGS -> player.getInventory().getLeggings();
            case CHEST -> player.getInventory().getChestplate();
            case HEAD -> player.getInventory().getHelmet();
            case BODY, SADDLE -> SimItemStack.EMPTY;
        };
    }
}
