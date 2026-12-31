package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.sprint.SprintI;
import ac.cult.cultac.events.packets.listeners.PacketEntityAction;
import ac.cult.cultac.events.packets.listeners.PacketPlayerAttack;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundUpdateAttributes;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.AttributeSnapshot;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The eye a swim and a sprint start on. Through 26.3 Entity#updateSwimming and LocalPlayer#canStartSprinting read
 * LocalPlayer#isUnderWater, the eye the previous Entity#baseTick left; from 26.4 they read isEyeInFluid, the eye of the
 * baseTick they run in. LocalPlayer#isInShallowWater keeps isUnderWater in both. Mod loaders patch
 * canStartSwimming, which reads the later eye, into Entity#updateSwimming before 26.4 too.
 */
class JavaSwimStartVersionsTest {
    private static final ServerboundPlayerInput FORWARD =
            new ServerboundPlayerInput(true, false, false, false, false, false, false);
    private static final ServerboundPlayerInput FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, false, true);
    private static final ServerboundPlayerInput SNEAK =
            new ServerboundPlayerInput(false, false, false, false, false, true, false);
    private static final ServerboundPlayerInput SNEAK_FORWARD_SPRINT =
            new ServerboundPlayerInput(true, false, false, false, false, true, true);
    private static final float YAW = 30.0F;
    /** From an eye 0.031 over the surface: one that ends under it, and one that does not. */
    private static final double SINK = 0.08;

    private static final double SHALLOW_SINK = 0.03;
    private static final double SWIM = Pose.SWIMMING.eyeHeight;
    private static final double STAND = Pose.STANDING.eyeHeight;

    /**
     * A sprinter already in water whose eye sinks under the surface: the swim starts a tick after the eye went under
     * through 26.3, and in the tick that starts with it under from 26.4, where Player#travel pulls the swimmer at once.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aSwimStartsOnTheEyeItsVersionReads(ClientVersion version) throws Exception {
        boolean sameTick = version == ClientVersion.V_26_4;
        assertEquals(0.0D, sinkOffset(ProtocolVersion.MODEL, version, null, SINK, sameTick ? 1 : 0), 1.0E-9D);
        assertTrue(sinkOffset(ProtocolVersion.MODEL, version, null, SINK, sameTick ? 0 : 1) > 0.003D);
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11,V_1_21_11,forge", "V1_21_11,V_1_21_11,neoforge", "V26_4,V_26_3,forge", "V26_4,V_26_3,neoforge"
    })
    void aLoadersSwimStartsOnTheEyeOfTheSameTick(ProtocolVersion protocol, ClientVersion version, String brand)
            throws Exception {
        assertEquals(0.0D, sinkOffset(protocol, version, brand, SINK, 1), 1.0E-9D);
        assertTrue(sinkOffset(protocol, version, brand, SINK, 0) > 0.003D);
    }

    /**
     * A sprinting fall through the surface so fast that the feet and the eye go under in one tick. The loader's client
     * swims at once and keeps its sprint, while vanilla's older eye is still dry, so isInShallowWater ends the sprint.
     */
    @ParameterizedTest
    @CsvSource({"forge,true", "neoforge,true", "fabric,false"})
    void aFastFallIntoWaterKeepsOnlyALoadersSprint(String brand, boolean swims) throws Exception {
        assertEquals(0.0D, fallOffset(brand, swims), 1.0E-9D);
        assertTrue(fallOffset(brand, !swims) > 0.1D);
    }

    private static double fallOffset(String brand, boolean swims) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            claim(f, brand);
            pool(f, FLOOR_Y + 9);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 10.9, 0.5);
            f.place(position, new Vec3(0, -3.0, 0.3));
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            Vec3 delta = new Vec3(0, -3.0, 0.3).add(ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.025999999F, 0.0F));
            position = position.add(delta);
            var fell = f.tick(position, false);
            assertEquals(0.0D, fell.getOffset(), 1.0E-9D, describe(fell));

            double y = (delta.y - 0.08) * (double) 0.98F;
            if (swims) y += (0.0 - y) * 0.06;
            else f.command(PlayerCommandAction.STOP_SPRINTING);
            Vec3 input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, 0.0F);
            return f.tick(position.add(delta.x * 0.91F + input.x, y, delta.z * 0.91F + input.z), false)
                    .getOffset();
        }
    }

    @ParameterizedTest
    @CsvSource({"V1_21_11,V_1_21_11,fabric", "V26_4,V_26_3,fabric"})
    void anotherBrandsSwimPullInThatTickIsFlagged(ProtocolVersion protocol, ClientVersion version, String brand)
            throws Exception {
        assertEquals(0.0D, sinkOffset(protocol, version, brand, SINK, 0), 1.0E-9D);
        assertTrue(sinkOffset(protocol, version, brand, SINK, 1) > 0.003D);
    }

    /** The eye stays over the surface, so no client swims yet. */
    @ParameterizedTest
    @CsvSource({"V1_21_11,V_1_21_11,forge", "V1_21_11,V_1_21_11,neoforge", "V26_4,V_26_3,forge", "V26_4,V_26_3,neoforge"
    })
    void aLoadersSwimPullWithTheEyeOverTheWaterIsFlagged(ProtocolVersion protocol, ClientVersion version, String brand)
            throws Exception {
        assertEquals(0.0D, sinkOffset(protocol, version, brand, SHALLOW_SINK, 0), 1.0E-9D);
        assertTrue(sinkOffset(protocol, version, brand, SHALLOW_SINK, 1) > 0.001D);
    }

    /**
     * The water rises over a standing player's eye while the server's sprint flag is set and no key is held. The client
     * announces that sprint only where Entity#updateSwimming started the swim on the new eye, as shouldStopSwimSprinting
     * keeps it on the ground without forward impulse.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11,V_1_21_11,forge,false",
        "V26_4,V_26_3,neoforge,false",
        "V26_4,V_26_3,fabric forge:handshake,false",
        "V1_21_11,V_1_21_11,fabric,true",
        "V26_4,V_26_3,fabric,true"
    })
    void aServerSprintIsAnnouncedOnTheEyeTheSwimStartsOn(
            ProtocolVersion protocol, ClientVersion version, String brand, boolean refused) throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            claim(f, brand);
            pool(f, FLOOR_Y);
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(at, Vec3.ZERO);
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult rest = f.tick(at, true);
                assertTrue(exact(rest), "tick " + tick + ": " + describe(rest));
            }
            layer(f, FLOOR_Y + 1, BlockIds.WATER.defaultState());
            f.player.sprintState.onServerFlag(true);
            assertStart(f, refused);
        }
    }

    /**
     * Where the client leaves its loader open it may start the swim on either eye, and moves no other way.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11,V_1_21_11,forge:handshake",
        "V1_21_11,V_1_21_11,neoforge:register",
        "V26_4,V_26_3,forge:handshake",
        "V26_4,V_26_3,neoforge:register"
    })
    void aClientWhoseLoaderIsOpenMayUseEitherEye(ProtocolVersion protocol, ClientVersion version, String channel)
            throws Exception {
        String claim = "fabric " + channel;
        assertEquals(0.0D, sinkOffset(protocol, version, claim, SINK, 0), 1.0E-9D);
        assertEquals(0.0D, sinkOffset(protocol, version, claim, SINK, 1), 1.0E-9D);
        assertTrue(sinkOffset(protocol, version, claim, SINK, 2) > 0.003D);
        assertTrue(sinkOffset(protocol, version, claim, SHALLOW_SINK, 1) > 0.001D);
    }

    /**
     * A sprinter whose eye is in water over a dry block at its feet: only a loader that leaves out
     * vanilla's test of that block swims there and is pulled toward the straight up look.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11,V_1_21_11,forge,true",
        "V26_4,V_26_3,forge,true",
        "V1_21_11,V_1_21_11,neoforge,false",
        "V26_4,V_26_3,neoforge,false",
        "V1_21_11,V_1_21_11,fabric,false",
        "V26_4,V_26_3,fabric,false"
    })
    void aSwimOverDryFeetFollowsTheLoader(ProtocolVersion protocol, ClientVersion version, String brand, boolean swims)
            throws Exception {
        assertEquals(0.0D, dryFeetOffset(protocol, version, brand, swims), 1.0E-9D);
        assertTrue(dryFeetOffset(protocol, version, brand, !swims) > 0.03D);
    }

    private static double dryFeetOffset(ProtocolVersion protocol, ClientVersion version, String brand, boolean swims)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            claim(f, brand);
            layer(f, FLOOR_Y + 1, BlockIds.WATER.defaultState());
            layer(f, FLOOR_Y + 2, BlockIds.WATER.defaultState());
            f.player.xRot = 0.0F;
            f.player.yRot = -90.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 0.5, 0.5);
            f.place(position, Vec3.ZERO);
            var hung = f.tick(position, false);
            assertEquals(0.0D, hung.getOffset(), 1.0E-9D, describe(hung));

            // LivingEntity#getFluidFallingAdjustedMovement's fall; no key is held, so aiStep ends the server's sprint.
            f.player.sprintState.onServerFlag(true);
            double y = swims ? -0.005 + (1.0 + 0.005) * 0.06 : -0.005;
            return f.tick(position.add(0.0, y, 0.0), false).getOffset();
        }
    }

    /**
     * A sprinter whose eye was under the surface a tick ago and is over it now. The older eye starts the swim, except
     * where the loader reads the new eye alone.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_9,V_1_21_9,neoforge,true,true",
        "V1_21_11,V_1_21_11,neoforge,false,true",
        "V26_4,V_26_3,neoforge,false,true",
        "V1_21_11,V_1_21_11,forge,true,false",
        "V26_4,V_26_3,forge,true,false",
        "V1_21_11,V_1_21_11,fabric,true,false",
        "V26_4,V_26_3,fabric,true,false"
    })
    void anEyeThatLeftTheWaterStartsASwimPerLoader(
            ProtocolVersion protocol, ClientVersion version, String brand, boolean swims, boolean stays)
            throws Exception {
        assertOffset(swims, riseOffset(protocol, version, brand, true));
        assertOffset(stays, riseOffset(protocol, version, brand, false));
    }

    private static void assertOffset(boolean possible, double offset) {
        if (possible) assertEquals(0.0D, offset, 1.0E-9D);
        else assertTrue(offset > 0.001D, "offset " + offset);
    }

    private static double riseOffset(ProtocolVersion protocol, ClientVersion version, String brand, boolean swims)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            claim(f, brand);
            pool(f, FLOOR_Y + 2);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.25, 0.5);
            f.place(position, new Vec3(0, 0.05, 0));
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
            position = position.add(input.x, 0.05, input.z);
            var rose = f.tick(position, false);
            assertEquals(0.0D, rose.getOffset(), 1.0E-9D, describe(rose));

            // The server's flag is set before the tick: a swimmer announces the sprint aiStep keeps, any other ends it.
            f.player.sprintState.onServerFlag(true);
            if (swims) f.command(PlayerCommandAction.START_SPRINTING);
            Vec3 velocity = new Vec3(input.x * 0.8F, (double) 0.05 * 0.8F - 0.005, input.z * 0.8F);
            double y = swims ? velocity.y + (0.0 - velocity.y) * 0.06 : velocity.y;
            return f.tick(position.add(velocity.x + input.x, y, velocity.z + input.z), false)
                    .getOffset();
        }
    }

    /** The client's brand, and a channel it registers after a space. */
    static void claim(JavaTickFixture f, String claim) {
        String[] parts = claim.split(" ");
        f.player.checkManager.getCheck(ClientBrand.class).restore(parts[0]);
        if (parts.length > 1) f.player.pluginChannelManager.handleChannelRegistered(parts[1]);
    }

    /** The offset of the tick after the eye sank by {@code sink}, moved by {@code pulls} of a swimmer's pull. */
    private static double sinkOffset(
            ProtocolVersion protocol, ClientVersion version, String claim, double sink, int pulls) throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            if (claim != null) claim(f, claim);
            pool(f, FLOOR_Y + 2);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;

            // The standing eye starts under the surface block's 8/9 water and rises over it.
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.25, 0.5);
            f.place(position, new Vec3(0, 0.05, 0));
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
            position = position.add(input.x, 0.05, input.z);
            var rose = f.tick(position, false);
            assertEquals(0.0D, rose.getOffset(), 1.0E-9D, describe(rose));

            // LocalPlayer#isUnderWater still holds, so the sprint starts; the server's velocity sinks the eye again.
            f.pongThrough(f.velocity(new Vec3(0, -sink, 0)));
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, 0.0F);
            Vec3 delta = new Vec3(input.x, -sink, input.z);
            position = position.add(delta);
            var sank = f.tick(position, false);
            assertEquals(0.0D, sank.getOffset(), 1.0E-9D, describe(sank));

            // The sprinting 0.9F slowDown without fluid gravity, then Player#travel's level-look pull for a swimmer.
            Vec3 velocity = new Vec3(delta.x * 0.9F, delta.y * 0.8F, delta.z * 0.9F);
            double y = pulls == 0 ? velocity.y : velocity.y + (0.0 - velocity.y) * 0.06 * pulls;
            // Out of the swim LocalPlayer#aiStep ends the sprint of a player in shallow water before the travel.
            if (pulls == 0) f.command(PlayerCommandAction.STOP_SPRINTING);
            position = position.add(velocity.x + input.x, y, velocity.z + input.z);
            double offset = f.tick(position, false).getOffset();
            // LocalPlayer#aiStep's flight toggle reads the swim this tick's Entity#updateSwimming may have left.
            boolean either = claim != null && claim.contains(" ") && sink == SINK;
            if (offset < 1.0E-9D) assertEquals(pulls > 0 || either, f.player.packetStateData.swimmingPossible);
            return offset;
        }
    }

    /**
     * A crouching player in water whose eye was under the surface a tick ago and is over it now holds forward and
     * sprint. canStartSprinting lets a player moving slowly start only with its eye in water: the previous eye starts
     * the sprint through 26.3, and from 26.4 this tick's eye refuses it.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aCrouchedSprintStartsOnTheEyeItsVersionReads(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            pool(f, FLOOR_Y + 1);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            Vec3 at = new Vec3(0.5, FLOOR_Y, 0.5);
            f.place(at, Vec3.ZERO);
            f.input(SNEAK);
            for (int tick = 0; tick < 3; tick++) {
                PredictionResult rest = f.tick(at, true);
                assertTrue(exact(rest), "tick " + tick + ": " + describe(rest));
            }
            assertEquals(Pose.CROUCHING, f.player.pose);

            // The water now ends under the crouching eye; the last Entity#baseTick sampled it in the deeper water.
            layer(f, FLOOR_Y + 1, BlockIds.AIR.defaultState());
            f.input(SNEAK_FORWARD_SPRINT);
            assertStart(f, version == ClientVersion.V_26_4);
        }
    }

    private static void assertStart(JavaTickFixture f, boolean refused) throws Exception {
        SprintI check = f.player.checkManager.getCheck(SprintI.class);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        var start = new ServerboundPlayerCommand(f.player.entityID, PlayerCommandAction.START_SPRINTING, 0);
        var event = f.event(ServerboundPackets.PLAYER_COMMAND, start);
        new PacketEntityAction().onPlayerCommand(event, f.player, start);
        assertEquals(refused, event.isCancelled());
        assertEquals(refused ? 1 : 0, check.violations);
    }

    /**
     * A sprint-swimmer just under the surface whose attack's damping proves that it left the swim: it stands with its eye
     * over the water. The next Entity#updateSwimming swims it again on the older eye, except where the
     * loader reads the standing one.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11,V_1_21_11,fabric,true,false",
        "V26_4,V_26_3,fabric,true,false",
        "V1_21_11,V_1_21_11,forge,true,false",
        "V26_4,V_26_3,forge,true,false",
        "V1_21_11,V_1_21_11,neoforge,false,true",
        "V26_4,V_26_3,neoforge,false,true",
        "V1_21_11,V_1_21_11,fabric neoforge:register,true,true",
        "V26_4,V_26_3,fabric neoforge:register,true,true"
    })
    void aSwimAnAttackEndedResumesOnTheLoadersEye(
            ProtocolVersion protocol, ClientVersion version, String claim, boolean swims, boolean stays)
            throws Exception {
        assertOffset(swims, resumedOffset(protocol, version, claim, true, false, 0.9F));
        assertOffset(stays, resumedOffset(protocol, version, claim, false, false, 0.9F));
    }

    /**
     * Where Entity#isInShallowWater also asks canStartSwimming, which reads the standing eye, the
     * client out of the swim ends its sprint in the tick after the attack and goes on as a walker in water.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11,V_1_21_11,neoforge",
        "V26_4,V_26_2,neoforge",
        "V26_4,V_26_3,neoforge",
        "V1_21_11,V_1_21_11,fabric neoforge:register",
        "V26_4,V_26_3,fabric neoforge:register"
    })
    void aLoadersShallowWaterEndsTheSprintAfterTheAttack(
            ProtocolVersion protocol, ClientVersion version, String claim) throws Exception {
        assertOffset(true, resumedOffset(protocol, version, claim, false, true, 0.8F));
        assertOffset(false, resumedOffset(protocol, version, claim, false, true, 0.9F));
    }

    /**
     * The offset of the tick after the attack, or with {@code stops} the largest of it and the three after it, whose
     * client announces STOP_SPRINTING in the first of them and keeps {@code friction} of its speed.
     */
    private static double resumedOffset(
            ProtocolVersion protocol,
            ClientVersion version,
            String claim,
            boolean swims,
            boolean stops,
            double friction)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            claim(f, claim);
            pool(f, FLOOR_Y + 3);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.6, 0.5);
            f.place(position, Vec3.ZERO);
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            Vec3 input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, 0.0F);
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < 8; tick++) {
                // The water now ends between the swimming and the standing eye.
                if (tick == 6) layer(f, FLOOR_Y + 3, BlockIds.AIR.defaultState());
                Vec3 delta = velocity.add(input);
                position = position.add(delta.x, 0.0, delta.z);
                PredictionResult result = f.tick(position, false);
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
                velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            }
            assertTrue(f.player.swimState.swimming());

            attack(f, position);
            Vec3 delta = new Vec3(velocity.x * 0.6, 0.0, velocity.z * 0.6).add(input);
            position = position.add(delta.x, 0.0, delta.z);
            PredictionResult attacked = f.tick(position, false);
            assertTrue(exact(attacked), describe(attacked));
            assertEquals(List.of(STAND), f.player.getPossibleEyeHeights());

            // Player#travel pulls a swimmer toward its look, by 0.06 while that is no steeper than 0.2 down.
            f.player.yRot = 10.0F;
            double y = swims ? -Math.sin(Math.toRadians(10.0)) * 0.06 : 0.0;
            position = position.add(delta.x * 0.9F + input.x, y, delta.z * 0.9F + input.z);
            if (stops) f.command(PlayerCommandAction.STOP_SPRINTING);
            double offset = f.tick(position, false).getOffset();
            delta = new Vec3(delta.x * 0.9F + input.x, y, delta.z * 0.9F + input.z);
            for (int tick = 0; stops && tick < 3; tick++) {
                // LivingEntity#getFluidFallingAdjustedMovement takes a sixteenth of the gravity without the sprint.
                y = y * 0.8F - 0.08 / 16.0;
                delta = new Vec3(delta.x * friction + input.x, y, delta.z * friction + input.z);
                position = position.add(delta.x, delta.y, delta.z);
                offset = Math.max(offset, f.tick(position, false).getOffset());
            }
            return offset < 1.0E-5D ? 0.0D : offset;
        }
    }

    /**
     * The attack lands in the tick whose sampled eye would start a loader's swim. A reset client swims by no rule: it is
     * damped, takes no pull and ends its sprint in shallow water. One without the reset swims or not as its loader does.
     */
    @ParameterizedTest
    @CsvSource({
        "V1_21_11,V_1_21_11,fabric,false",
        "V26_4,V_26_3,fabric,false",
        "V1_21_11,V_1_21_11,forge,true",
        "V26_4,V_26_3,forge,true",
        "V1_21_11,V_1_21_11,neoforge,true",
        "V26_4,V_26_3,neoforge,true"
    })
    void anAttackInTheTickThatStartsALoadersSwimEndsIt(
            ProtocolVersion protocol, ClientVersion version, String claim, boolean swims) throws Exception {
        assertEquals(0.0D, attackedSinkOffset(protocol, version, claim, true, false), 1.0E-9D);
        assertEquals(0.0D, attackedSinkOffset(protocol, version, claim, false, swims), 1.0E-9D);
        assertTrue(attackedSinkOffset(protocol, version, claim, false, !swims) > 0.003D);
    }

    private static double attackedSinkOffset(
            ProtocolVersion protocol, ClientVersion version, String claim, boolean reset, boolean swims)
            throws Exception {
        try (var f = new JavaTickFixture(protocol, version)) {
            claim(f, claim);
            pool(f, FLOOR_Y + 2);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.25, 0.5);
            f.place(position, new Vec3(0, 0.05, 0));
            f.input(FORWARD);
            Vec3 input = ClientMoveInput.of(f, FORWARD, 1.0F, 0.02F, 0.0F);
            position = position.add(input.x, 0.05, input.z);
            var rose = f.tick(position, false);
            assertEquals(0.0D, rose.getOffset(), 1.0E-9D, describe(rose));

            f.pongThrough(f.velocity(new Vec3(0, -SINK, 0.2)));
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, 0.0F);
            Vec3 delta = new Vec3(input.x, -SINK, 0.2 + input.z);
            position = position.add(delta);
            var sank = f.tick(position, false);
            assertEquals(0.0D, sank.getOffset(), 1.0E-9D, describe(sank));

            // Any hit then resets the sprint, whatever the attack strength.
            var attributes = new ClientboundUpdateAttributes(
                    f.player.entityID, List.of(new AttributeSnapshot("minecraft:attack_knockback", 1.0, List.of())));
            var event = new PacketSendEvent<>(
                    f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.UPDATE_ATTRIBUTES, attributes, false);
            f.player.packetEntityReplication.onUpdateAttributes(event, f.player, attributes);
            event.tasksAfter().forEach(Runnable::run);
            f.pongThrough(f.player.lastTransactionSent.get());
            attack(f, position);
            double damping = reset ? 0.6 : 1.0;
            double y = delta.y * 0.8F;
            if (swims) y += (0.0 - y) * 0.06;
            else f.command(PlayerCommandAction.STOP_SPRINTING);
            position = position.add(
                    delta.x * 0.9F * damping + input.x, y, delta.z * 0.9F * damping + input.z);
            double offset = f.tick(position, false).getOffset();
            if (offset < 1.0E-9D)
                assertEquals(List.of(swims ? SWIM : STAND), f.player.getPossibleEyeHeights(), claim);
            return offset;
        }
    }

    /**
     * A sprint-swimmer just under the surface attacks a player it may not hold, so a client may have left the swim and
     * stood up with its eye over the water while LocalPlayer#isUnderWater still holds the swimming eye. Through 26.3 the
     * next Entity#updateSwimming swims that client again; from 26.4 it reads the standing eye and stays out for the
     * tick, its sprint kept by isInShallowWater's older eye, then ends the sprint it does not announce a stop for.
     */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aClientOutOfTheSwimResumesOnTheEyeItsVersionReads(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.water(new BlockPos(-8, FLOOR_Y, -4), new BlockPos(8, FLOOR_Y + 3, 8));
            f.player.xRot = YAW;
            f.player.yRot = 0.0F;
            Vec3 position = new Vec3(0.5, FLOOR_Y + 1.6, 0.5);
            f.place(position, Vec3.ZERO);
            f.command(PlayerCommandAction.START_SPRINTING);
            f.input(FORWARD_SPRINT);
            Vec3 input = ClientMoveInput.of(f, FORWARD_SPRINT, 1.0F, 0.02F, YAW);
            Vec3 velocity = Vec3.ZERO;
            for (int tick = 0; tick < 6; tick++) {
                Vec3 delta = velocity.add(input);
                position = position.add(delta.x, 0.0, delta.z);
                PredictionResult result = f.tick(position, false);
                assertTrue(exact(result), "tick " + tick + ": " + describe(result));
                velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            }
            assertTrue(f.player.swimState.swimming());

            // The water now ends between the swimming and the standing eye.
            for (int x = -8; x <= 8; x++)
                for (int z = -4; z <= 8; z++)
                    f.player.compensatedWorld.updateBlock(new BlockPos(x, FLOOR_Y + 3, z), BlockIds.AIR.defaultState());
            FluidPools.settle(f);
            for (int tick = 0; tick < 2; tick++) {
                Vec3 delta = velocity.add(input);
                position = position.add(delta.x, 0.0, delta.z);
                PredictionResult result = f.tick(position, false);
                assertTrue(exact(result), "surface tick " + tick + ": " + describe(result));
                velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            }

            // At rest a damping leaves no trace in the movement, so the swim may have ended or not.
            f.place(position, Vec3.ZERO);
            attack(f, position);
            Vec3 delta = input;
            position = position.add(delta.x, 0.0, delta.z);
            PredictionResult attacked = f.tick(position, false);
            assertTrue(exact(attacked), describe(attacked));
            assertEquals(List.of(SWIM, STAND), f.player.getPossibleEyeHeights());

            velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            delta = velocity.add(input);
            position = position.add(delta.x, 0.0, delta.z);
            PredictionResult next = f.tick(position, false);
            assertTrue(exact(next), describe(next));
            assertEquals(
                    version == ClientVersion.V_26_4 ? List.of(SWIM, STAND) : List.of(SWIM),
                    f.player.getPossibleEyeHeights());

            velocity = new Vec3(delta.x * 0.9F, 0.0, delta.z * 0.9F);
            delta = velocity.add(input);
            position = position.add(delta.x, 0.0, delta.z);
            PredictionResult last = f.tick(position, false);
            assertTrue(exact(last), describe(last));
            assertEquals(List.of(SWIM), f.player.getPossibleEyeHeights());
        }
    }

    /** Water filling x and z in -8..8 from the floor to {@code topY} inclusive. */
    private static void pool(JavaTickFixture f, int topY) {
        for (int y = FLOOR_Y; y <= topY; y++) layer(f, y, BlockIds.WATER.defaultState());
    }

    private static void layer(JavaTickFixture f, int y, int state) {
        for (int x = -8; x <= 8; x++)
            for (int z = -8; z <= 8; z++) f.player.compensatedWorld.updateBlock(new BlockPos(x, y, z), state);
        FluidPools.settle(f);
    }

    private static void attack(JavaTickFixture f, Vec3 position) {
        Vec3 at = position.add(0.0, 0.0, 2.5);
        var add = new ClientboundAddEntity(99, "minecraft:player", new Vec3d(at.x, at.y, at.z), 0, 0, 0);
        var spawn =
                new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, add, false);
        f.player.packetEntityReplication.onAddEntity(spawn, f.player, add);
        spawn.tasksAfter().forEach(Runnable::run);
        var attack = new ServerboundInteract(99, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
        new PacketPlayerAttack().onInteract(f.event(ServerboundPackets.INTERACT, attack), f.player, attack);
    }
}
