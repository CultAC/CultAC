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
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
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
     * startAttack or startUseItem per click, so an attack or use key bound to a held keyboard key clicks at the
     * system's key-repeat rate, one repeat every fixed period. A repeat faster than one per client tick fills every
     * tick with one or two clicks.
     */
    private static final int MAX_REPEAT_CLICKS_PER_TICK = 2;
    /** Repeats per client tick, from one per tick up to the fastest system key repeat. */
    private static final double MIN_REPEAT_RATE = 1;
    private static final double MAX_REPEAT_RATE = 50.0 / 30.0;
    /**
     * Fixed-period repeats counted into ticks keep each running click count near rate times ticks, and the frame that
     * polls a repeat can hand it to the next tick.
     */
    private static final double REPEAT_BAND = 2;
    /** Client ticks of one repeat rate that tell a held key from a run of single presses. */
    private static final int REPEAT_PROOF_TICKS = 40;
    /** Client ticks over which the rate of an attack run is judged. */
    private static final int STEADY_ATTACK_TICKS = 400;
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
    // CultPlayer#serverTurns and the client's look at the end of its last tick.
    private int serverTurns;
    private float endedYaw;
    private float endedPitch;
    // True after dig actions went by unseen: a swing may be a dig's until the next dig action shows otherwise.
    private boolean diggingUnknown;

    /** The key a click is made with. */
    private enum ClickKey {
        ATTACK,
        USE
    }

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
    // An attack's swing is still to come.
    private boolean attackSwing;
    // The swing of a drop from the hotbar is still to come.
    private boolean dropSwing;
    /** This client tick's bare swings with a screen open that no container click has answered. */
    private final List<Click> screenSwings = new ArrayList<>();
    // The key of this client tick's first click, and the clicks: attacks, and the uses it started, swung or passed.
    private @Nullable ClickKey tickKey;
    private int tickClicks;
    // This client tick holds clicks one held key does not send: a bare swing, both keys' clicks or too many of one's.
    private boolean tickBroken;
    // The key of the held-key run.
    private @Nullable ClickKey runKey;
    // Running click counts of the held-key run, by run tick, for the last STEADY_ATTACK_TICKS ticks.
    private final int[] runClicks = new int[STEADY_ATTACK_TICKS + 1];
    private int runTicks;
    /** The client ticks that prove an attack run. */
    private int attackProofTicks = REPEAT_PROOF_TICKS;
    private double runRateMin = MIN_REPEAT_RATE;
    private double runRateMax = MAX_REPEAT_RATE;
    private final List<Click> pendingClicks = new ArrayList<>();
    /** Client ticks a held attack key's clicks took, and their count at the first of the samples. */
    private int heldAttackTicks;
    private int firstSampleHeldAttackTicks;

    /** The value a break sets MultiPlayerGameMode#destroyDelay to. */
    private static final int BREAK_DELAY = 5;
    /** The client ticks around a click whose single swings count with it. */
    private static final int CLICK_RUN_TICKS = 20;
    /** The swings a client's uses and its dig make in those ticks. */
    private static final int MAX_HELD_CLICKS = CLICK_RUN_TICKS * (MAX_REPEAT_CLICKS_PER_TICK + 1);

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
        attackSwing = false;
        dropSwing = false;
        screenSwings.clear();
        tickKey = null;
        tickClicks = 0;
        tickBroken = false;
        attackProofTicks = REPEAT_PROOF_TICKS;
        resetRun();
        pendingClicks.clear();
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
            case DROP_ITEM, DROP_ALL_ITEMS: // Minecraft#handleKeybinds swings after LocalPlayer#drop.
                dropSwing = dropsSwing();
                break;
            default:
                break;
        }
    }

    private void handleSwing(Hand hand) {
        boolean useClick = useSwingHand == hand;
        boolean bareSwing = !useClick && !tickInteracted;
        boolean attackClick = attackSwing && hand == Hand.MAIN_HAND;
        if (bareSwing && !attackClick && hand == Hand.MAIN_HAND) {
            if (dropSwing) {
                dropSwing = false;
                return;
            }
            // Minecraft#tick runs handleKeybinds only without a screen: this swing is Player#drop's, ahead of the
            // container click that drops.
            if (dropsSwing() && player.openWindow.mustBeOpen()) {
                screenSwings.add(click());
                return;
            }
            if (clicksWithoutPacket()) {
                startClick(ClickKey.ATTACK);
                attackClick = true;
            }
        }
        useSwingHand = null;
        attackSwing = false;
        useStep = null;
        boolean counted = !diggingUnknown && !lastDigging.hasOccurredSince(2);

        if ((useClick || attackClick) && !tickBroken) {
            if (counted) pendingClicks.add(click());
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
     * Whether Minecraft#startAttack's click at a block sends its swing alone: MultiPlayerGameMode#startDestroyBlock
     * returns ahead of its packet where Player#blockActionRestricted.
     */
    private boolean clicksWithoutPacket() {
        return repeatsHeldKey() && player.gamemode == GameMode.ADVENTURE && tickStarts == 0;
    }

    /** Whether Player#drop swings on the client: through 26.2. */
    private boolean dropsSwing() {
        return !player.isBedrockMovement() && player.getClientVersion().isOlderThan(ClientVersion.V_26_3);
    }

    /** The swings of this tick with a screen open that no container click followed. */
    private void countScreenSwings() {
        if (screenSwings.isEmpty()) return;
        breakRepeatRun();
        countClickRun();
        for (Click swing : screenSwings) countClick(swing);
        screenSwings.clear();
    }

    /**
     * Whether a held dig swings beside the uses. Minecraft#continueAttack swings once a tick while
     * MultiPlayerGameMode#continueDestroyBlock returns true: for the block it starts, while destroyDelay runs, and for
     * destroyBlockPos, which an instant break of another block leaves in place: that block is dug on with no START.
     * From 26.3 on Minecraft#startUseItem sends no swing, and a client with both buttons held makes one a tick.
     */
    private boolean continuesDigs() {
        ClientVersion version = player.getClientVersion();
        return !player.isBedrockMovement() && (version == ClientVersion.V_1_21_11
                        || version == ClientVersion.V_26_1
                        || version == ClientVersion.V_26_2);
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

    private boolean repeatsHeldKey() {
        if (player.isBedrockMovement()) return false;
        // An older client sends no tick ends to count its repeats by.
        return player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
    }

    /** A click of {@code key}, by its first packet. */
    private void startClick(ClickKey key) {
        if (tickKey == null) tickKey = key;
        if (++tickClicks > MAX_REPEAT_CLICKS_PER_TICK || tickKey != key) {
            breakRepeatRun();
            countClickRun();
        }
    }

    private void breakRepeatRun() {
        tickBroken = true;
        endRun();
    }

    private void endRun() {
        // The held key's own clicks of the tick that ends its run.
        if (runKey == ClickKey.ATTACK && tickKey == ClickKey.ATTACK && runTicks >= attackProofTicks) {
            pendingClicks.clear();
        }
        resetRun();
        flushPendingClicks();
    }

    private void resetRun() {
        runKey = null;
        runTicks = 0;
        runClicks[0] = 0;
        runRateMin = MIN_REPEAT_RATE;
        runRateMax = MAX_REPEAT_RATE;
    }

    /** Whether the run, with {@code clicks} more in its next tick, still lies on one repeat rate's band. */
    private boolean extendRun(int clicks, int bandTicks) {
        int tick = runTicks + 1;
        int total = runClicks[runTicks % runClicks.length] + clicks;
        double min = runRateMin, max = runRateMax;
        for (int ticks = 1; ticks <= Math.min(tick, bandTicks); ticks++) {
            int between = total - runClicks[(tick - ticks) % runClicks.length];
            min = Math.max(min, (between - REPEAT_BAND) / ticks);
            max = Math.min(max, (between + REPEAT_BAND) / ticks);
        }
        if (min >= max) return false;
        runRateMin = min;
        runRateMax = max;
        runTicks = tick;
        runClicks[tick % runClicks.length] = total;
        return true;
    }

    private void flushPendingClicks() {
        for (Click click : pendingClicks) countClick(click);
        pendingClicks.clear();
    }

    private Click click() {
        return new Click(System.currentTimeMillis(), clientTick, clientClock);
    }

    /**
     * Minecraft#tick handles clicks and keeps running while the connection stalls, and the ticks it queued arrive
     * together: clicks made over more client ticks than the time between their arrivals took those ticks, as far as the
     * client's clock advanced over them past the time earlier clicks took. A held attack key's ticks between them are
     * the held key's time.
     */
    private void addSample(Click click) {
        if (samples.isEmpty()) {
            firstSample = new Click(click.arrival(), click.tick(), Math.max(click.clock(), clickedUntil));
            firstSampleHeldAttackTicks = heldAttackTicks;
        }
        samples.add(click.arrival());

        if (samples.size() == samplesBeforeCheck) {
            double arrived = CultMath.getCps(samples);
            double ticked = Math.min(
                    (click.tick() - firstSample.tick()) * TICK_MILLIS,
                    TimeUnit.NANOSECONDS.toMillis(click.clock() - firstSample.clock()));
            double clicksPerSecond = ticked <= 0 ? arrived : Math.min(arrived, samples.size() * 1000 / ticked);
            long held = (heldAttackTicks - firstSampleHeldAttackTicks) * TICK_MILLIS;
            if (held > 0) {
                clicksPerSecond = samples.size() * 1000 / Math.max(1, samples.size() * 1000 / clicksPerSecond - held);
            }
            if (clicksPerSecond <= maxClicksPerSecond()) {
                clickedUntil = firstSample.clock()
                        + TimeUnit.MILLISECONDS.toNanos(held)
                        + (long) (samples.size() / maxClicksPerSecond() * 1E9);
            }
            handle(clicksPerSecond);
            samples.clear();
        }
    }

    private void endRepeatTick() {
        countScreenSwings();
        endContinuedSwing();
        if (!tickBroken) extendOrEndRun();
        useSwingHand = null;
        predictedUseSwing = null;
        useStep = null;
        attackSwing = false;
        dropSwing = false;
        tickKey = null;
        tickClicks = 0;
        tickBroken = false;
    }

    private void extendOrEndRun() {
        if (tickKey == null || runKey != null && runKey != tickKey) {
            endRun();
            return;
        }
        boolean attacks = tickKey == ClickKey.ATTACK;
        if (!extendRun(tickClicks, attacks ? STEADY_ATTACK_TICKS : REPEAT_PROOF_TICKS)) {
            endRun();
            if (attacks) attackProofTicks = STEADY_ATTACK_TICKS;
            return;
        }
        runKey = tickKey;
        int proofTicks = attacks ? attackProofTicks : REPEAT_PROOF_TICKS;
        if (runTicks < proofTicks) return;
        pendingClicks.clear();
        if (!attacks) return;
        heldAttackTicks += runTicks == proofTicks ? proofTicks : 1;
        if (runTicks >= STEADY_ATTACK_TICKS) attackProofTicks = REPEAT_PROOF_TICKS;
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        handleDigAction(packet);
    }

    @CultPacketHandler
    public void onContainerClick(PacketReceiveEvent<InventoryClick> event, CultPlayer player, InventoryClick packet) {
        if (screenSwings.isEmpty() || !player.getInventory().lastClickDropped()) return;
        // A THROW of a whole stack repeats while the slot refills, as a result's does.
        if (packet.clickType() == WindowClickType.THROW && packet.button() == 1) screenSwings.clear();
        else screenSwings.removeLast();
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
        if (repeatsHeldKey()) predictedUseSwing = hand;
    }

    /** A packet that does not follow the last one in Minecraft#startUseItem's order starts the next use. */
    private void onUseStep(UseStep step) {
        endClickedDig();
        boolean starts = useStep == null || step.compareTo(useStep) <= 0;
        useStep = step;
        if (starts) startClick(ClickKey.USE);
    }

    private void takePredictedUseSwing() {
        useSwingHand = predictedUseSwing;
        predictedUseSwing = null;
    }

    @CultPacketHandler
    public void onInteract(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        useSwingHand = null;
        attackSwing = false;
        endClickedDig();
        tickInteracted |= packet.action() != InteractAction.ATTACK;
        if (packet.action() == InteractAction.ATTACK) {
            // Minecraft#startAttack swings after each attack.
            attackSwing = repeatsHeldKey();
            startClick(ClickKey.ATTACK);
            countClickRun();
        } else if (tickKey == ClickKey.ATTACK) {
            breakRepeatRun();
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
        boolean looksForItself = looksForItself(serverTurns != player.serverTurns);
        float lookYaw = endedYaw, lookPitch = endedPitch;
        serverTurns = player.serverTurns;
        endedYaw = player.xRot;
        endedPitch = player.yRot;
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
            } else if (lastDiggingAction == PlayerAction.ABORT_DESTROY_BLOCK // Buggy cancel digging
                    && reachesFromFeet(diggingLocation)
                    && (!looksForItself || mayAimAt(diggingLocation, lookYaw, lookPitch))) {
                lastDigging.reset();
            }
        }
    }

    /**
     * Whether the client's crosshair follows from its own position and the looks it sent: not on a ride, in a bed or
     * through another entity, and not around a turn or teleport of the server, which it may take before it says so.
     */
    private boolean looksForItself(boolean turnedByServer) {
        return !turnedByServer
                && !player.packetStateData.teleportedThisClientTick
                && !player.getSetbackTeleportUtil().javaTeleports().hasPendingPlayerPositionTeleport()
                && !player.checkManager.getSimulationProcessor().getUnsentLook().holds()
                && !player.compensatedEntities.getSelf().inVehicle()
                && player.cameraEntity.isSelf()
                && !player.isInBed;
    }

    /** Whether the line from the feet to where the look ends meets {@code block}: always for the block underfoot. */
    private boolean reachesFromFeet(BlockPos block) {
        SimpleCollisionBox hitbox = new SimpleCollisionBox(block).expand(0.1);
        Vector3dm feet = new Vector3dm(player.lastX, player.lastY, player.lastZ);
        for (double eyeHeight : player.getPossibleEyeHeights()) {
            Ray look = new Ray(player, player.lastX, player.lastY + eyeHeight, player.lastZ, player.xRot, player.yRot);
            if (ReachUtils.isVecInside(hitbox, feet)
                    || ReachUtils.calculateIntercept(hitbox, feet, look.getPointAtDistance(5))
                                    .getFirst()
                            != null) return true;
        }
        return false;
    }

    /**
     * Whether Minecraft#pick may hit {@code block} from where the client's tick began or ended, by the look it ended
     * with or {@code yaw} and {@code pitch}, those of the tick before.
     */
    private boolean mayAimAt(BlockPos block, float yaw, float pitch) {
        SimpleCollisionBox hitbox = new SimpleCollisionBox(block).expand(0.1);
        double range =
                Math.max(5, player.compensatedEntities.getSelf().getBlockInteractionRange());
        Vec3 end = new Vec3(player.x, player.y, player.z);
        Vec3 start = new Vec3(player.lastX, player.lastY, player.lastZ);
        for (double eyeHeight : player.getPossibleEyeHeights()) {
            if (aimsAt(hitbox, end, eyeHeight, player.xRot, player.yRot, range)
                    || aimsAt(hitbox, start, eyeHeight, player.xRot, player.yRot, range)
                    || aimsAt(hitbox, end, eyeHeight, yaw, pitch, range)
                    || aimsAt(hitbox, start, eyeHeight, yaw, pitch, range)) return true;
        }
        return false;
    }

    private boolean aimsAt(
            SimpleCollisionBox hitbox, Vec3 feet, double eyeHeight, float yaw, float pitch, double range) {
        Ray look = new Ray(player, feet.x, feet.y + eyeHeight, feet.z, yaw, pitch);
        return ReachUtils.isVecInside(hitbox, look.getOrigin())
                || ReachUtils.calculateIntercept(hitbox, look.getOrigin(), look.getPointAtDistance(range))
                                .getFirst()
                        != null;
    }

    protected abstract double maxClicksPerSecond();

    public abstract void handle(double clicksPerSecond);
}
