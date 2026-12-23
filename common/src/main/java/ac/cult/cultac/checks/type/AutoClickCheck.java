package ac.cult.cultac.checks.type;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.data.StateFacts;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.StringReturner;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.LastInstance;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vector3dm;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import ac.cult.cultac.utils.nmsutil.Ray;
import ac.cult.cultac.utils.nmsutil.ReachUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.jetbrains.annotations.Nullable;

/*
 * @author Inspired and originally written Sim0n
 * Correct digging logic by DefineOutside
 */
public abstract class AutoClickCheck extends Check implements ClientTickEndListener, RejectedTickListener {
    /**
     * KeyboardHandler#keyPress clicks a key mapping on every key-repeat event and Minecraft#handleKeybinds runs one
     * startUseItem per click, so a use key bound to a held keyboard key uses at the system's key-repeat rate, one
     * repeat every fixed period. A repeat faster than one per client tick fills every tick with one or two uses.
     */
    private static final int MAX_REPEAT_USES_PER_TICK = 2;
    /** Repeats per client tick, from one per tick up to the fastest system key repeat. */
    private static final double MIN_REPEAT_RATE = 1;
    private static final double MAX_REPEAT_RATE = 50.0 / 30.0;
    /**
     * Fixed-period repeats counted into ticks keep each running use count within one of rate times ticks, and the frame
     * that polls a repeat can hand it to the next tick: every count lies on a band two uses wide.
     */
    private static final double REPEAT_BAND = 2;
    /** Client ticks of one repeat rate that tell a held key from a run of single presses. */
    private static final int REPEAT_PROOF_TICKS = 40;
    private static final long TICK_MILLIS = 50;

    /** A click at its arrival, in the client tick that made it, with the client's clock at the end of the tick before. */
    private record Click(long arrival, int tick, long clock) {}

    // The clicks' arrivals.
    private final LinkedList<Long> samples = new LinkedList<>();
    /** The click that made the first of the samples. */
    private @Nullable Click firstSample;
    /** Client ticks ended. */
    private int clientTick;
    /** The client's clock by its answered pings and the ticks it ended since, never past real time. */
    private long clientClock = player.playerClockAtLeast();
    /** The client's clock up to which the judged clicks took its time, at the most clicks a second the check allows. */
    private long clickedUntil = clientClock;

    private final int samplesBeforeCheck;
    private BlockPos diggingLocation = null;
    private PlayerAction lastDiggingAction = PlayerAction.STOP_DESTROY_BLOCK;
    // We don't know if it's digging until the tick after a player's look,
    // or the 300 ms after breaking a block successfully
    private final LastInstance lastDigging = new LastInstance(player);
    // True after dig actions went by unseen: a swing may be a dig's until the next dig action shows otherwise.
    private boolean diggingUnknown;

    /** The packets Minecraft#startUseItem sends of one use, in its order, while each hand passes. */
    private enum UseStep {
        MAIN_ON_BLOCK,
        MAIN_ITEM,
        OFF_ON_BLOCK,
        OFF_ITEM
    }

    // The last packet of a use no swing has ended.
    private @Nullable UseStep useStep;
    // The hand the last use packet's predicted swing is for, until a swing takes it.
    private @Nullable Hand useSwingHand;
    // The hand the use packet being handled is predicted to swing.
    private @Nullable Hand predictedUseSwing;
    // The uses the client started this client tick, whether they swung or passed.
    private int tickUses;
    // This client tick holds a click a held use key does not send: an attack, a bare swing or too many uses.
    private boolean tickBroken;
    // Running use counts of the held-key run, by run tick, for the last REPEAT_PROOF_TICKS ticks.
    private final int[] runUses = new int[REPEAT_PROOF_TICKS + 1];
    private int runTicks;
    private double runRateMin = MIN_REPEAT_RATE;
    private double runRateMax = MAX_REPEAT_RATE;
    private final List<Click> pendingUseClicks = new ArrayList<>();

    /** The value a break sets MultiPlayerGameMode#destroyDelay to. */
    private static final int BREAK_DELAY = 5;
    /** The client ticks around a click whose single swings count with it. */
    private static final int CLICK_RUN_TICKS = 20;
    /** The swings a client's uses and its dig make in those ticks. */
    private static final int MAX_HELD_CLICKS = CLICK_RUN_TICKS * (MAX_REPEAT_USES_PER_TICK + 1);

    /** A click, or a swing Minecraft#continueAttack makes where no click is near. */
    private record HeldClick(Click click, boolean continued) {}

    // MultiPlayerGameMode#destroyBlockPos: the last block dug that did not break at once.
    private @Nullable BlockPos destroyTarget;
    // MultiPlayerGameMode#destroyDelay, with the swing of the STOP that sets it.
    private int breakDelay;
    private int tickStarts;
    // This client tick holds an INTERACT that is no attack: the crosshair is on an entity, and no dig goes on.
    private boolean tickInteracted;
    // This client tick holds a swing no use or interact made.
    private boolean tickBareSwing;
    /** This client tick's one swing that Minecraft#continueAttack may have made, until the tick's end. */
    private @Nullable Click continuedSwing;
    // The continued swing took a tick of destroyDelay or came with its START: it needs no dig target.
    private boolean digSwing;
    /** The clicks since the oldest continued swing that a click may still follow within its run, in their order. */
    private final ArrayDeque<HeldClick> heldClicks = new ArrayDeque<>();
    // The client ticks left in which single swings count with the last click.
    private int clickRunTicks;

    private double buffer = 0;
    private final double rewardBuffer;
    private final double flagBuffer;

    public AutoClickCheck(
            CultPlayer playerData,
            CheckInfo checkInfo,
            int samplesBeforeCheck,
            double rewardBuffer,
            double flagBuffer) {
        super(playerData, checkInfo);
        this.samplesBeforeCheck = samplesBeforeCheck;
        this.rewardBuffer = rewardBuffer;
        this.flagBuffer = flagBuffer;
    }

    @Override
    protected void onResume() {
        samples.clear();
        buffer = 0;
        diggingLocation = null;
        lastDiggingAction = PlayerAction.STOP_DESTROY_BLOCK;
        diggingUnknown = true;
        destroyTarget = null;
        breakDelay = 0;
        tickStarts = 0;
        tickInteracted = false;
        tickBareSwing = false;
        continuedSwing = null;
        heldClicks.clear();
        clickRunTicks = 0;
        useSwingHand = null;
        predictedUseSwing = null;
        useStep = null;
        tickUses = 0;
        tickBroken = false;
        resetRun();
        pendingUseClicks.clear();
    }

    /** ClientPacketListener#handleLogin makes a new MultiPlayerGameMode, which has dug nothing. */
    public void onNewGameMode() {
        destroyTarget = null;
        breakDelay = 0;
    }

    public void increaseBuffer(StringReturner reason) {
        buffer++;
        if (buffer >= flagBuffer) {
            flag(reason.getString());
        }
        buffer = Math.min(buffer, flagBuffer);
    }

    public void decreaseBuffer() {
        buffer -= rewardBuffer;
        buffer = Math.max(buffer, 0);
    }

    private void handleDigAction(ServerboundPlayerAction action) {
        // Cancel digging is pointless in this game
        // You don't actually cancel the digging
        switch (action.action()) {
            case START_DESTROY_BLOCK:
                diggingUnknown = false;
                // Minecraft#continueAttack starts at most one block a tick, and none after an instant break's click.
                if (++tickStarts > 1) countClickRun();
                BlockPos blockPosition = action.position();
                double damage = BlockBreakSpeed.getBlockDamage(
                        player, player.compensatedWorld.clientLevelStateAt(blockPosition));
                boolean wasInstabreak = (damage > 1 || (player.gamemode == GameMode.CREATIVE && damage != 0));

                if (wasInstabreak) { // Client is done mining first tick, no more packets
                    diggingLocation = null;
                    lastDiggingAction = PlayerAction.STOP_DESTROY_BLOCK;
                    if (player.gamemode == GameMode.CREATIVE) breakDelay = BREAK_DELAY;
                } else {
                    diggingLocation = blockPosition;
                    destroyTarget = blockPosition;
                    lastDiggingAction = PlayerAction.START_DESTROY_BLOCK;
                    lastDigging.reset();
                }
                break;
            case ABORT_DESTROY_BLOCK: // The player doesn't actually cancel digging, this is a lie
                lastDiggingAction = PlayerAction.ABORT_DESTROY_BLOCK;
                destroyTarget = action.position();
                diggingUnknown = false;
                break;
            case STOP_DESTROY_BLOCK:
                lastDiggingAction = PlayerAction.STOP_DESTROY_BLOCK;
                destroyTarget = action.position();
                breakDelay = BREAK_DELAY + 1;
                diggingUnknown = false;
                // 300 ms delay after breaking blocks have animations without sending START_DIG
                if (diggingLocation != null) lastDigging.setRaw(-6);
                diggingLocation = null;
                break;
            case STAB: // Minecraft#startAttack's click with a piercing weapon.
                countClickRun();
                lastDiggingAction = action.action();
                break;
            default:
                lastDiggingAction = action.action();
                break;
        }
    }

    private void handleSwing(Hand hand) {
        boolean useClick = useSwingHand == hand;
        boolean bareSwing = !useClick && !tickInteracted;
        useSwingHand = null;
        useStep = null;
        boolean counted = !diggingUnknown && !lastDigging.hasOccurredSince(2);

        if (useClick && !tickBroken) {
            if (counted) pendingUseClicks.add(click());
            return;
        }

        breakRepeatRun();
        boolean delay = bareSwing && tickStarts == 0 && breakDelay > 0;
        if (delay) breakDelay--;
        if (!counted) return;
        // Minecraft#handleKeybinds ends with continueAttack: no swing follows its own in a tick.
        if (bareSwing ? tickBareSwing : continuedSwing != null) countClickRun();
        tickBareSwing |= bareSwing;
        if (bareSwing && clickRunTicks == 0 && (delay || tickStarts == 1 || destroyTarget != null) && continuesDigs()) {
            continuedSwing = click();
            digSwing = delay || tickStarts == 1;
        } else {
            countClick(click());
        }
    }

    /**
     * Whether a held dig swings beside the uses. Minecraft#continueAttack swings once a tick while
     * MultiPlayerGameMode#continueDestroyBlock returns true: for the block it starts, while destroyDelay runs, and for
     * destroyBlockPos, which an instant break of another block leaves in place: that block is dug on with no START.
     * From 26.3 on Minecraft#startUseItem sends no swing, and a client with both buttons held makes one a tick.
     */
    private boolean continuesDigs() {
        ClientVersion version = player.getClientVersion();
        return !player.isBedrockMovement() && (version == ClientVersion.V_1_21_11 || version == ClientVersion.V_26_2);
    }

    /** The tick holds a click, or more swings than Minecraft#continueAttack makes: the single swings around it count. */
    private void countClickRun() {
        clickRunTicks = CLICK_RUN_TICKS;
        if (continuedSwing != null) heldClicks.add(new HeldClick(continuedSwing, false));
        continuedSwing = null;
        while (!heldClicks.isEmpty()) addSample(heldClicks.poll().click());
    }

    /** Minecraft#handleKeybinds attacks, uses and then digs on: a swing ahead of a use is a click's. */
    private void endClickedDig() {
        if (continuedSwing != null) countClickRun();
    }

    /** Clicks are judged in their order, so one behind a swing that waits for its run waits with it. */
    private void countClick(Click click) {
        if (heldClicks.isEmpty()) {
            addSample(click);
        } else {
            heldClicks.add(new HeldClick(click, false));
            if (heldClicks.size() > MAX_HELD_CLICKS) countClickRun();
        }
    }

    private void endContinuedSwing() {
        if (continuedSwing != null) {
            heldClicks.add(new HeldClick(continuedSwing, digSwing || aimsAtDestroyTarget()));
            continuedSwing = null;
        }
        while (!heldClicks.isEmpty()) {
            HeldClick oldest = heldClicks.peek();
            if (oldest.continued() && clientTick - oldest.click().tick() < CLICK_RUN_TICKS) break;
            heldClicks.poll();
            if (!oldest.continued()) addSample(oldest.click());
        }
        tickStarts = 0;
        tickInteracted = false;
        tickBareSwing = false;
        if (clickRunTicks > 0) clickRunTicks--;
    }

    /** Whether Minecraft#pick may select {@link #destroyTarget}, a block the ClientLevel still holds. */
    private boolean aimsAtDestroyTarget() {
        if (destroyTarget == null) return false;
        int state = player.compensatedWorld.clientLevelStateAt(destroyTarget);
        if (DataTables.defaults().registry().facts(state).has(StateFacts.AIR)) return false;
        SimpleCollisionBox block = new SimpleCollisionBox(destroyTarget).expand(0.1);
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        for (double eyeHeight : player.getPossibleEyeHeights()) {
            Vector3dm eye = new Vector3dm(player.lastX, player.lastY + eyeHeight, player.lastZ);
            Ray look = new Ray(player, eye.getX(), eye.getY(), eye.getZ(), player.xRot, player.yRot);
            if (ReachUtils.isVecInside(block, eye)
                    || ReachUtils.calculateIntercept(block, eye, look.getPointAtDistance(range))
                                    .getFirst()
                            != null) return true;
        }
        return false;
    }

    private boolean repeatsUseKey() {
        if (player.isBedrockMovement()) return false;
        // An older client sends no tick ends to count its repeats by.
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
    }

    private void breakRepeatRun() {
        tickBroken = true;
        resetRun();
        flushPendingUseClicks();
    }

    private void resetRun() {
        runTicks = 0;
        runUses[0] = 0;
        runRateMin = MIN_REPEAT_RATE;
        runRateMax = MAX_REPEAT_RATE;
    }

    /** Whether the run, with {@code uses} more in its next tick, still lies on one repeat rate's band. */
    private boolean extendRun(int uses) {
        int tick = runTicks + 1;
        int total = runUses[runTicks % runUses.length] + uses;
        double min = runRateMin, max = runRateMax;
        for (int ticks = 1; ticks <= Math.min(tick, REPEAT_PROOF_TICKS); ticks++) {
            int between = total - runUses[(tick - ticks) % runUses.length];
            min = Math.max(min, (between - REPEAT_BAND) / ticks);
            max = Math.min(max, (between + REPEAT_BAND) / ticks);
        }
        if (min >= max) return false;
        runRateMin = min;
        runRateMax = max;
        runTicks = tick;
        runUses[tick % runUses.length] = total;
        return true;
    }

    private void flushPendingUseClicks() {
        for (Click click : pendingUseClicks) countClick(click);
        pendingUseClicks.clear();
    }

    private Click click() {
        return new Click(System.currentTimeMillis(), clientTick, clientClock);
    }

    /**
     * Minecraft#tick handles clicks and keeps running while the connection stalls, and the ticks it queued arrive
     * together: clicks made over more client ticks than the time between their arrivals took those ticks, as far as the
     * client's clock advanced over them past the time earlier clicks took.
     */
    private void addSample(Click click) {
        if (samples.isEmpty()) {
            firstSample = new Click(click.arrival(), click.tick(), Math.max(click.clock(), clickedUntil));
        }
        samples.add(click.arrival());

        if (samples.size() == samplesBeforeCheck) {
            double arrived = CultMath.getCps(samples);
            double ticked = Math.min(
                    (click.tick() - firstSample.tick()) * TICK_MILLIS,
                    TimeUnit.NANOSECONDS.toMillis(click.clock() - firstSample.clock()));
            double clicksPerSecond = ticked <= 0 ? arrived : Math.min(arrived, samples.size() * 1000 / ticked);
            if (clicksPerSecond <= maxClicksPerSecond()) {
                clickedUntil = firstSample.clock() + (long) (samples.size() / maxClicksPerSecond() * 1E9);
            }
            handle(clicksPerSecond);
            samples.clear();
        }
    }

    private void endRepeatTick() {
        endContinuedSwing();
        if (!tickBroken && tickUses > 0 && extendRun(tickUses)) {
            if (runTicks >= REPEAT_PROOF_TICKS) pendingUseClicks.clear();
        } else {
            resetRun();
            flushPendingUseClicks();
        }
        useSwingHand = null;
        predictedUseSwing = null;
        useStep = null;
        tickUses = 0;
        tickBroken = false;
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        handleDigAction(packet);
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        onUseStep(packet.hand() == Hand.MAIN_HAND ? UseStep.MAIN_ON_BLOCK : UseStep.OFF_ON_BLOCK);
        takePredictedUseSwing();
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        onUseStep(packet.hand() == Hand.MAIN_HAND ? UseStep.MAIN_ITEM : UseStep.OFF_ITEM);
        takePredictedUseSwing();
    }

    /**
     * Minecraft#startUseItem swings the used hand when the use succeeds with a client-side swing. Called while the use
     * packet is predicted, before its receive handlers.
     */
    public void onPredictedUseSwing(Hand hand) {
        if (repeatsUseKey()) predictedUseSwing = hand;
    }

    /** A packet that does not follow the last one in Minecraft#startUseItem's order starts the next use. */
    private void onUseStep(UseStep step) {
        endClickedDig();
        boolean starts = useStep == null || step.compareTo(useStep) <= 0;
        useStep = step;
        if (starts && ++tickUses > MAX_REPEAT_USES_PER_TICK) {
            breakRepeatRun();
            countClickRun();
        }
    }

    private void takePredictedUseSwing() {
        useSwingHand = predictedUseSwing;
        predictedUseSwing = null;
    }

    @CultPacketHandler
    public void onInteract(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        useSwingHand = null;
        endClickedDig();
        tickInteracted |= packet.action() != InteractAction.ATTACK;
        // Minecraft#handleKeybinds handles every attack click before the tick's use clicks.
        if (packet.action() == InteractAction.ATTACK) {
            breakRepeatRun();
            countClickRun();
        }
    }

    @CultPacketHandler
    public void onSwing(PacketReceiveEvent<ServerboundSwing> event, CultPlayer player, ServerboundSwing packet) {
        // ClientPacketListener#handleAnimate's swing is not a click.
        if (player.serverSwingEcho.isEcho()) return;
        handleSwing(packet.hand());
    }

    private void endClientTick() {
        endRepeatTick();
        clientTick++;
        clientClock = Math.min(
                System.nanoTime(),
                Math.max(clientClock + TimeUnit.MILLISECONDS.toNanos(TICK_MILLIS), player.playerClockAtLeast()));
    }

    @Override
    public void onRejectedTickMovement() {}

    /**
     * A client that stalled sends its queued ticks at once and DumbTimer rejects one past its backlog limit. The client
     * ran it if real time has room for it by the Timer's clock, which bounds the ticks a client can claim.
     */
    @Override
    public void onRejectedTickEnd(boolean movementArrived) {
        if (player.checkManager.getCheck(TimerCheck.class).lastTickWithinRealTime()) endClientTick();
    }

    @Override
    public void onPlayerTickEnd(PacketReceiveEvent event) {
        endClientTick();
        if (diggingLocation == null) return;
        double x = player.lastX, y = player.lastY, z = player.lastZ;

        // If the player isn't within 10 blocks of the block they are digging, don't bother.
        if (CultMath.square(x - diggingLocation.getX())
                        + CultMath.square(y - diggingLocation.getY())
                        + CultMath.square(z - diggingLocation.getZ())
                < 100) {
            if (lastDiggingAction
                    == PlayerAction.START_DESTROY_BLOCK) { // START_BREAK without FINISH_BREAK or CANCEL_BREAK
                lastDigging.reset();
            } else if (lastDiggingAction == PlayerAction.ABORT_DESTROY_BLOCK) { // Buggy cancel digging
                // Brute force eye height because desync
                Vector3dm playerPos = new Vector3dm(x, y, z);
                for (double eyeHeight : player.getPossibleEyeHeights()) {
                    Ray trace = new Ray(
                            player,
                            playerPos.getX(),
                            playerPos.getY() + eyeHeight,
                            playerPos.getZ(),
                            player.xRot,
                            player.yRot);
                    Vector3dm endVec = trace.getPointAtDistance(5);

                    SimpleCollisionBox hitbox = new SimpleCollisionBox(diggingLocation).expand(0.1);
                    Vector3dm intercept = ReachUtils.calculateIntercept(hitbox, playerPos, endVec)
                            .getFirst();

                    if (ReachUtils.isVecInside(hitbox, playerPos) || intercept != null) {
                        lastDigging.reset();
                        return;
                    }
                }
            }
        }
    }

    protected abstract double maxClicksPerSecond();

    public abstract void handle(double clicksPerSecond);
}
