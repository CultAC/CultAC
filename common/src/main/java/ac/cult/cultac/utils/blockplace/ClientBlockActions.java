package ac.cult.cultac.utils.blockplace;

import ac.cult.blocksim.SimAction;
import ac.cult.blocksim.SimInput;
import ac.cult.blocksim.SimResult;
import ac.cult.blocksim.data.BlockDefinition;
import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.BlockSimClientVersion;
import ac.cult.blocksim.engine.Direction;
import ac.cult.blocksim.engine.EntityCollisionContext;
import ac.cult.blocksim.engine.SimInventory;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.engine.SimPlayer;
import ac.cult.blocksim.engine.Vec3;
import ac.cult.blocksim.interaction.BlockHit;
import ac.cult.blocksim.interaction.BreakSession;
import ac.cult.blocksim.interaction.InteractionKind;
import ac.cult.blocksim.interaction.SimInteraction;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsE;
import ac.cult.cultac.events.packets.PacketWorldBorder;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.data.ClientBundleDrops;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.ItemUseInventory;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.latency.BlockSimulatorInventory;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.latency.ClientPlacedBlock;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.nmsutil.ClientMiningState;
import ac.cult.cultac.utils.nmsutil.JavaCollisionState;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jetbrains.annotations.Nullable;

/** Compensated action boundary. The bundled simulator owns all client action behavior. */
public final class ClientBlockActions {
    private static final BlockDefinition REDSTONE_ORE =
            DataTables.defaults().registry().block("minecraft:redstone_ore");
    private static final BlockDefinition DEEPSLATE_REDSTONE_ORE =
            DataTables.defaults().registry().block("minecraft:deepslate_redstone_ore");

    private ClientBlockActions() {}

    /** Prepared host changes allow validation before any compensated state is mutated. */
    public record Prediction(
            SimInput input,
            SimResult result,
            List<Map.Entry<BlockPos, Integer>> writes,
            Map<Integer, SimItemStack> inventory) {
        public Prediction {
            writes = List.copyOf(writes);
            inventory = Map.copyOf(inventory);
        }
    }

    public static Prediction useOn(CultPlayer player, BlockPlace place) {
        var look = useOnLook(player, place);
        var prediction = predict(player, look.action(), look.yaw(), look.pitch());
        if (look.yawIsLastSent()) player.lookPlaceRecheck.predicted(place, look.action(), prediction, look.yaw());
        int eatingTicks = eatingTicksInDarkness(player, prediction, place);
        apply(player, prediction, place);
        if (prediction.result().player().activeUse() == null) startPossibleBrush(player, prediction, place);
        if (eatingTicks > 0) {
            Hand hand = place.getHand();
            var held = player.getInventory().getHandItem(hand);
            if (held.isEmpty()) {
                // Only successful planting spent the last crop. Keep the refused meal bound to the exact
                // stack taken from this hand, until the slot is answered or the hand changes.
                var crop = place.getItemStack();
                player.clientItemUse.startLastCrop(
                        hand,
                        crop,
                        eatingTicks,
                        player.packetStateData.acceptedClientTick,
                        () -> player.getInventory().getHandItem(hand).isEmpty()
                                && player.blockActionReconciler.judgedHandItem(hand) == crop);
            } else {
                player.clientItemUse.startUnlessSwung(hand, held, eatingTicks);
            }
        }
        predictUseOnSwing(player, prediction, place);
        placed(player, prediction, place.getItemStack(), place);
        return prediction;
    }

    /**
     * BrushItem#useOn starts a use when its own ray along the look of the last client tick meets a block, and consumes
     * the click without a swing either way. The click names the ray of the frame it was made in, and at a block's edge the
     * two can differ. A click the block takes never reaches the brush.
     */
    private static void startPossibleBrush(CultPlayer player, Prediction prediction, BlockPlace place) {
        var result = prediction.result();
        if (!player.usesModernJavaItemUse()
                || !place.getItemStack().is("minecraft:brush")
                || result.decline() != null
                || result.interaction().kind() != InteractionKind.CONSUME) return;
        Hand hand = place.getHand();
        var held = player.getInventory().getHandItem(hand);
        player.clientItemUse.startUnlessSwung(hand, held, ClientItemUseState.duration(held));
    }

    /**
     * The use ticks of the food in the clicking hand when its predicted placement is a crop, else 0.
     * CropBlock#canSurvive reads the client's light, which is unknown, and BlockItem#useOn goes on to Item#use when the
     * placement fails: the client may have started to eat instead.
     */
    private static int eatingTicksInDarkness(CultPlayer player, Prediction prediction, BlockPlace place) {
        var item = place.getItemStack();
        if (!player.usesModernJavaItemUse()
                || !item.components().has("minecraft:consumable")
                || placedCell(prediction, item, place) == null
                || !placesCrop(item)) return 0;
        var use = predict(player, new SimAction.Use(hand(place.getHand())), player.xRot, player.yRot)
                .result();
        var active = use.decline() == null ? use.player().activeUse() : null;
        return active == null ? 0 : active.remainingTicks();
    }

    /** Identify client-side writes without installing an action rejected by packet checks. */
    public static Prediction predictUseOn(CultPlayer player, BlockPlace place) {
        var look = useOnLook(player, place);
        var prediction = predict(player, look.action(), look.yaw(), look.pitch());
        predictUseOnSwing(player, prediction, place);
        return prediction;
    }

    /** {@link #predictUseOn} of a click the server does not receive: the client may still brush with it. */
    public static Prediction useOnWithheld(CultPlayer player, BlockPlace place) {
        var prediction = predictUseOn(player, place);
        startPossibleBrush(player, prediction, place);
        return prediction;
    }

    /** {@link #predictUseOn} with the stacks it leaves the client; its blocks are not applied. */
    public static Prediction useOnAnswered(CultPlayer player, BlockPlace place) {
        var prediction = predictUseOn(player, place);
        if (prediction.result().decline() == null) applyInventory(player, prediction);
        return prediction;
    }

    /** Minecraft#startUseItem swings for the client's own result, whether or not the server receives the use. */
    private static void predictUseOnSwing(CultPlayer player, Prediction prediction, BlockPlace place) {
        var result = prediction.result();
        if (result.decline() == null && result.interaction().swing() == SimInteraction.Swing.PREDICTED) {
            player.checkManager.getCheck(AutoclickerLimit.class).onPredictedUseSwing(place.getHand());
        }
    }

    /** {@code yawIsLastSent}: neither the hit nor this client tick's packets gave the yaw the click was made with. */
    private record UseOnLook(SimAction.UseOn action, float yaw, float pitch, boolean yawIsLastSent) {}

    private static UseOnLook useOnLook(CultPlayer player, BlockPlace place) {
        var pos = place.getPlacedAgainstBlockLocation();
        var cursor = place.getCursor();
        var hit = new Vec3(pos.getX() + cursor.x, pos.getY() + cursor.y, pos.getZ() + cursor.z);
        // UseItemOn supplies a hit position. Match the existing queued-action camera reconstruction.
        double dx = hit.x() - player.x, dy = hit.y() - (player.y + player.getEyeHeight()), dz = hit.z() - player.z;
        double horizontal = Math.hypot(dx, dz);
        float yaw = player.xRot, pitch = player.yRot;
        boolean yawIsLastSent = false;
        // A hit straight above or below the eye has no yaw: only the cursor's float rounding is left of it.
        if (horizontal >= 1e-7) yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90);
        else if (player.lookPlaceRecheck.knowsYaw()) yaw = player.lookPlaceRecheck.yaw();
        else yawIsLastSent = true;
        if (horizontal >= 1e-7 || Math.abs(dy) >= 1e-7) {
            pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
        }
        var action = new SimAction.UseOn(
                hand(place.getHand()),
                new BlockHit(
                        position(pos), Direction.valueOf(place.getDirection().name()), hit, place.isInside()));
        return new UseOnLook(action, yaw, pitch, yawIsLastSent);
    }

    /**
     * The same use-on from its own snapshot with another yaw. The caller has restored the world and inventory the
     * first prediction changed.
     */
    static Prediction useOnAgain(
            CultPlayer player, BlockPlace place, SimAction.UseOn action, Prediction first, float yaw) {
        var binding = binding(player);
        var before = first.input();
        var world = new BlockSimulatorWorldView(
                player.compensatedWorld, player.checkManager.getListener(PacketWorldBorder.class), binding.states());
        SmoketestPredictionSafety.detachedAdapter(world);
        var input = new SimInput(
                world,
                before.player().withYaw(yaw),
                before.cooldowns(),
                before.mining(),
                before.breaking(),
                before.tags(),
                before.clientVersion());
        var prediction = simulate(binding, action, input);
        apply(player, prediction, place);
        placed(player, prediction, place.getItemStack(), place);
        return prediction;
    }

    /** The applied prediction, or {@code null} for a trident, whose use only starts charging. */
    public static @Nullable Prediction use(CultPlayer player, Hand hand) {
        if (player.getInventory().getHandItem(hand).is("minecraft:trident")) {
            // TridentItem.use only starts charging. Its fixed 72000-tick duration
            // also excludes ItemStack's instant-use inventory/cooldown effects.
            // The existing ActionManager packet handler owns use-state inference.
            return null;
        }
        var item = player.getInventory().getHandItem(hand);
        boolean wasUsingItem = player.isClientUsingItem();
        var prediction = predictUse(player, hand);
        apply(player, prediction, null);
        var result = prediction.result();
        if (!wasUsingItem
                && result.decline() == null
                && result.interaction().swing() == SimInteraction.Swing.PREDICTED) {
            player.checkManager.getCheck(MultiActionsE.class).onPredictedUseSwing(hand);
            player.checkManager.getCheck(AutoclickerLimit.class).onPredictedUseSwing(hand);
            if (ClientBundleDrops.isBundle(item) && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2))
                player.bundleDrops.started(hand, item);
        }
        placed(player, prediction, item, null);
        return prediction;
    }

    private static Prediction predictUse(CultPlayer player, Hand hand) {
        var prediction = player.clientFluidShapes.predict(
                hand, () -> predict(player, new SimAction.Use(hand(hand)), player.xRot, player.yRot));
        // completeUse retains the highest food level. Where only some completions filled the player,
        // Consumable#startConsuming starts a timed use on the still-hungry client before travel.
        var result = prediction.result();
        if (player.usesModernJavaItemUse()
                && player.clientItemUse.possiblyFull()
                && result.decline() == null
                && result.player().activeUse() == null) {
            int ticks = result.player().refusedFoodTicks();
            if (ticks > 0) player.clientItemUse.startPossibleMeal(hand, player.getInventory().getHandItem(hand), ticks);
        }
        var held = player.getInventory().getHandItem(hand);
        if (player.usesModernJavaItemUse()
                && held.is("minecraft:crossbow")
                && result.decline() == null
                && result.interaction().kind() == InteractionKind.CONSUME
                && result.player().activeUse() == null) player.clientItemUse.shotCrossbow(hand, held);
        return prediction;
    }

    /**
     * A use the server does not receive: the client keeps the cooldown and use it started, and is sent the server's
     * blocks and stacks in place of its own. {@code null} for a trident, as in {@link #use}.
     */
    public static @Nullable Prediction useWithheld(CultPlayer player, Hand hand) {
        if (player.getInventory().getHandItem(hand).is("minecraft:trident")) return null;
        boolean wasUsingItem = player.isClientUsingItem();
        var prediction = predictUse(player, hand);
        var result = prediction.result();
        if (result.decline() != null) return prediction;
        // MultiPlayerGameMode#useItem sets the held item the use transformed to until the correction restores it.
        applyInventory(player, prediction);
        applyPlayerState(player, prediction);
        if (!wasUsingItem && result.interaction().swing() == SimInteraction.Swing.PREDICTED) {
            player.checkManager.getCheck(MultiActionsE.class).onPredictedUseSwing(hand);
            player.checkManager.getCheck(AutoclickerLimit.class).onPredictedUseSwing(hand);
        }
        return prediction;
    }

    /**
     * Mirror the client completion callback on its proven packet boundary, before metadata clears use.
     * Effects every client reality shares are applied; the rest stay possible until the server's state.
     */
    public static void completeUse(CultPlayer player) {
        var hotbar = ItemUseInventory.hotbar(player);
        var off = player.getInventory().getHandItem(Hand.OFF_HAND);
        var realities = player.clientItemUse.completions(hotbar, off);
        var outcomes = new ArrayList<Prediction>();
        for (var completion : realities.completions()) {
            var outcome = predict(player, new SimAction.CompleteUse(), player.xRot, player.yRot, completion);
            if (outcome.result().decline() == null) outcomes.add(outcome);
        }
        if (outcomes.isEmpty()) return;
        boolean unchanged =
                realities.skipped() || outcomes.size() < realities.completions().size();
        var state = player.clientItemUse;
        state.retainPossiblyChanged(hotbar, off);

        var slots = new TreeMap<Integer, List<SimItemStack>>();
        for (var outcome : outcomes)
            outcome.inventory()
                    .forEach((slot, stack) -> slots.computeIfAbsent(slot, ignored -> new ArrayList<>())
                            .add(stack));
        var storage = player.getInventory().inventory.getInventoryStorage();
        slots.forEach((slot, stacks) -> {
            int storageSlot = BlockSimulatorInventory.storageSlot(slot);
            var first = stacks.getFirst();
            var current = storage.getItem(storageSlot);
            if (!unchanged
                    && stacks.size() == outcomes.size()
                    && stacks.stream().allMatch(stack -> sameStack(stack, first))) {
                storage.setItem(storageSlot, first);
                state.carryPossibleChange(current, first);
                return;
            }
            if (current == null || current.isEmpty()) return;
            for (var stack : stacks) state.markPossiblyChanged(current, state.lowestCountAfter(current, stack));
        });

        var groups = new HashMap<String, List<Integer>>();
        for (var outcome : outcomes)
            cooldownChanges(outcome)
                    .forEach((group, ticks) -> groups.computeIfAbsent(group, ignored -> new ArrayList<>())
                            .add(ticks));
        var cooldowns = player.checkManager.getCompensatedCooldown();
        groups.forEach((group, ticks) -> {
            if (!unchanged && ticks.size() == outcomes.size() && ticks.stream().allMatch(ticks.getFirst()::equals))
                cooldowns.addCooldown(group, ticks.getFirst(), player.lastTransactionReceived.get());
            else
                cooldowns.addPossibleCooldown(
                        group, ticks.stream().max(Integer::compare).orElseThrow());
        });

        var food = new ArrayList<Integer>();
        for (var outcome : outcomes) food.add(outcome.result().player().foodLevel());
        if (unchanged) food.add(player.food);
        // Higher food permits sprinting and can refuse a meal. Keep the hungry start possible in predictUse.
        player.food = food.stream().max(Integer::compare).orElseThrow();
        if (player.food == 20 && !food.stream().allMatch(food.getFirst()::equals)) state.markPossiblyFull();
    }

    private static boolean sameStack(SimItemStack first, SimItemStack second) {
        return first.count() == second.count() && first.sameItemSameComponents(second);
    }

    static Map<String, Integer> cooldownChanges(Prediction prediction) {
        var before = prediction.input().cooldowns().snapshot();
        var after = prediction.result().cooldowns();
        var changes = new HashMap<String, Integer>();
        after.snapshot().forEach((group, value) -> {
            if (!value.equals(before.get(group))) changes.put(group, value.endTime() - after.tickCount());
        });
        return changes;
    }

    private static void placed(CultPlayer player, Prediction prediction, SimItemStack item, BlockPlace place) {
        BlockPos cell = placedCell(prediction, item, place);
        if (cell == null) return;
        player.visibilityDebug.onBlockPlaced(cell);
        player.compensatedWorld.declaredPlacements().placed(cell, item);
        player.useSwing.placed(cell, player.compensatedWorld.clientWireSequence());
        if (survivesByLight(player, item)) player.compensatedWorld.plantedCrop(cell);
    }

    /** Whether {@code item} places a block whose canSurvive reads LevelReader#getRawBrightness: a mushroom before 26.4. */
    private static boolean survivesByLight(CultPlayer player, SimItemStack item) {
        return placesCrop(item)
                || player.getClientVersion().isOlderThan(ClientVersion.V_26_4)
                        && places(item, "net.minecraft.world.level.block.MushroomBlock");
    }

    /** Whether {@code item} places a block whose CropBlock#canSurvive reads LevelReader#getRawBrightness. */
    private static boolean placesCrop(SimItemStack item) {
        return places(item, "net.minecraft.world.level.block.CropBlock");
    }

    private static boolean places(SimItemStack item, String family) {
        return DataTables.defaults()
                .registry()
                .block(item.definition().block())
                .bindings()
                .get("classHierarchy")
                .contains(family);
    }

    /** The cell BlockItem#place filled with the block of {@code item}, or {@code null} for any other outcome. */
    private static @Nullable BlockPos placedCell(Prediction prediction, SimItemStack item, BlockPlace place) {
        var result = prediction.result();
        if (result.decline() != null
                || !result.accepted()
                || !result.interaction().itemInteraction()
                || item.definition().block().isEmpty()
                || prediction.writes().isEmpty()) return null;
        // BlockItem.placeBlock writes the placed cell before its neighbor/secondary writes.
        var first = prediction.writes().getFirst();
        // A non-replaceable clicked block is interacted with; placement targets the adjacent cell.
        if (place != null && !place.isReplaceClicked() && first.getKey().equals(place.getPlacedAgainstBlockLocation()))
            return null;
        var placed = DataTables.defaults().registry().block(first.getValue());
        // Successful block interactions can also write state while a block item is held.
        if (!item.definition().block().equals(placed.key())
                && !item.definition().key().equals(placed.bindings().get("asItem"))) return null;
        return first.getKey();
    }

    /** The existing dig caller has already resolved instant/completed destruction. */
    public static boolean breakBlock(CultPlayer player, BlockPos pos) {
        var prediction = predict(player, new SimAction.DestroyBlock(position(pos)), player.xRot, player.yRot);
        apply(player, prediction, null);
        player.compensatedWorld.brokeCrop(pos);
        return prediction.result().decline() == null && prediction.result().accepted();
    }

    /**
     * BlockState#attack, which MultiPlayerGameMode#startDestroyBlock runs inside the prediction of a START that leaves
     * the block standing, for the only block whose attack writes to the client's level: RedStoneOreBlock lights up, so
     * the client keeps the ore until the START is acknowledged. NoteBlock and DragonEggBlock act on the server alone.
     * The attack needs a destroyProgress of 0, which a START that replaces a running dig may not have.
     */
    public static void attackBlock(CultPlayer player, ServerboundPlayerAction start) {
        if (player.isBedrockMovement()
                || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_11)
                || player.packetStateData.digAbortedThisClientTick) return;
        var world = player.compensatedWorld;
        BlockPos pos = start.position();
        int state = world.clientLevelStateAt(pos);
        if (!BlockIds.is(state, REDSTONE_ORE) && !BlockIds.is(state, DEEPSLATE_REDSTONE_ORE)) return;
        int lit = DataTables.defaults().registry().with(state, "lit", "true");
        if (lit == state || stepsOn(player, pos)) return;
        if (world.declaredPlacements().listedAt(pos) != ClientPlacedBlock.NONE) return;
        world.setClientOnlyView(true);
        world.startPredicting();
        try {
            world.updateBlock(pos, lit);
        } finally {
            world.stopPredicting(start.sequence());
            world.setClientOnlyView(false);
        }
    }

    /**
     * Whether RedStoneOreBlock#stepOn has lit the ore, outside any prediction. It lights the one block Entity#getOnPos
     * gives: the main supporting block, or the block under the player's center without one.
     */
    private static boolean stepsOn(CultPlayer player, BlockPos pos) {
        if (!player.packetStateData.packetPlayerOnGround
                || player.packetStateData.knownInput.shift()
                || pos.getY() != CultMath.floor(player.y - 0.2F)) return false;
        var simulation = player.checkManager.getSimulationProcessor();
        var support = simulation.lastTickSupport(simulation.getLastPrediction());
        BlockPos on = support == null ? null : support.getBlockPos();
        return on == null
                ? pos.getX() == CultMath.floor(player.x) && pos.getZ() == CultMath.floor(player.z)
                : pos.getX() == on.getX() && pos.getZ() == on.getZ();
    }

    /** The block writes of {@link #breakBlock}, none when it declines; nothing is applied. */
    public static List<Map.Entry<BlockPos, Integer>> breakWrites(CultPlayer player, BlockPos pos) {
        var prediction = predict(player, new SimAction.DestroyBlock(position(pos)), player.xRot, player.yRot);
        if (prediction.result().decline() != null || !prediction.result().accepted()) return List.of();
        return List.copyOf(prediction.writes());
    }

    /** This connection's simulator for its current received registry, tag and feature generation. */
    public static ClientComponentRegistries.SimulationActions binding(CultPlayer player) {
        player.registryState();
        var source =
                player.user.getCultConnection().dispatcher().runtime().data().version();
        var client = player.isBedrockMovement()
                ? source
                : ProtocolVersion.of(player.getClientVersion().getProtocolVersion());
        return player.registryState.blockSimulatorActions(
                source, client, player.compensatedWorld.clientFeatures(), DataTables.defaults());
    }

    /**
     * The client whose block and item rules the simulator applies. A Bedrock session keeps the rules of the 26.3
     * model: its client is no Java client, and a Java release does not change what it does. A Java client older
     * than the rules reach takes the oldest of them.
     */
    public static BlockSimClientVersion rules(CultPlayer player) {
        if (player.isBedrockMovement()) return BlockSimClientVersion.V26_3;
        int protocol = player.getClientVersion().getProtocolVersion();
        return protocol < BlockSimClientVersion.V1_21_2.protocol()
                ? BlockSimClientVersion.V1_21_2
                : BlockSimClientVersion.of(protocol);
    }

    /** Read-only action preparation, also usable by the off-git shadow comparison. */
    public static Prediction predict(CultPlayer player, SimAction action, float yaw, float pitch) {
        return predict(player, action, yaw, pitch, null);
    }

    /** {@code completion} selects the completing hand and slot for one client reality. */
    private static Prediction predict(
            CultPlayer player, SimAction action, float yaw, float pitch, ClientItemUseState.Completion completion) {
        return predict(player, action, yaw, pitch, completion, player.getEyeHeight());
    }

    static Prediction useFromEye(CultPlayer player, Hand hand, double eyeHeight) {
        return predict(player, new SimAction.Use(hand(hand)), player.xRot, player.yRot, null, eyeHeight);
    }

    private static Prediction predict(
            CultPlayer player,
            SimAction action,
            float yaw,
            float pitch,
            ClientItemUseState.Completion completion,
            double eyeHeight) {
        var binding = binding(player);
        var items = binding.registries().items();
        boolean destroying = action instanceof SimAction.DestroyBlock;
        var captured = destroying
                ? BlockSimulatorInventory.captureHands(player.getInventory(), player.canInstabuild, items)
                : BlockSimulatorInventory.capture(player.getInventory(), player.canInstabuild, items);
        var inventory = completion == null || completion.hand() == Hand.OFF_HAND
                ? captured
                : new SimInventory(captured.slots(), completion.slot(), captured.infiniteMaterials(), items.empty());
        var mode = SimPlayer.GameMode.valueOf(player.gamemode.name());
        var state = new SimPlayer.State(
                new Vec3(player.x, player.y, player.z),
                yaw,
                pitch,
                player.isServerShiftKeyDown(),
                player.canInstabuild,
                mode != SimPlayer.GameMode.ADVENTURE && mode != SimPlayer.GameMode.SPECTATOR,
                player.canUseGameMasterBlocks(),
                mode,
                player.isInvulnerable,
                player.food,
                5.0F);
        SimPlayer.ActiveUse active = null;
        if (completion != null) {
            active = new SimPlayer.ActiveUse(hand(completion.hand()), inventory.get(completion.slot()), 0);
        } else if (player.isClientUsingItem()) {
            var hand = hand(player.getClientItemUseHand());
            // These action entry points only read use presence and its hand; no use timer is inferred.
            active = new SimPlayer.ActiveUse(
                    hand,
                    inventory.get(hand == ac.cult.blocksim.interaction.Hand.MAIN_HAND ? inventory.selected() : 40),
                    0);
        }
        var collision = JavaCollisionState.current(player);
        var owner = new SimPlayer(
                state,
                inventory,
                active,
                new SimPlayer.Sight(
                        new Vec3(player.x, player.y + eyeHeight, player.z),
                        player.compensatedEntities.getSelf().getBlockInteractionRange(),
                        player.clientFluidShapes::lookUp),
                new EntityCollisionContext(
                        player.boundingBox.minY,
                        player.isServerShiftKeyDown(),
                        collision == null ? 0.0 : collision.fallDistance(),
                        player.getInventory().getBoots().getItem() == ItemTypes.LEATHER_BOOTS,
                        false),
                new SimPlayer.Movement(player.isGliding));
        var world = new BlockSimulatorWorldView(
                player.compensatedWorld, player.checkManager.getListener(PacketWorldBorder.class), binding.states());
        SmoketestPredictionSafety.detachedAdapter(world);
        var input = new SimInput(
                world,
                owner,
                player.checkManager.getCompensatedCooldown().blockSimulatorSnapshot(),
                ClientMiningState.of(player),
                BreakSession.State.initial(items.empty()),
                binding.tags(),
                rules(player));
        return simulate(binding, action, input);
    }

    private static Prediction simulate(
            ClientComponentRegistries.SimulationActions binding, SimAction action, SimInput input) {
        var result = binding.simulator().simulate(action, input);
        var writes = result.writes().stream()
                .map(write -> Map.entry(
                        new BlockPos(
                                write.pos().x(), write.pos().y(), write.pos().z()),
                        binding.states().toHost(write.newState())))
                .toList();
        return new Prediction(
                input,
                result,
                writes,
                action instanceof SimAction.DestroyBlock
                        ? Map.of()
                        : BlockSimulatorInventory.resolveChanges(
                                input.player().inventory(), result.player().inventory()));
    }

    public static void apply(CultPlayer player, Prediction prediction, BlockPlace place) {
        var result = prediction.result();
        if (result.decline() != null) return;
        for (var write : prediction.writes()) {
            if (place == null) player.compensatedWorld.updateBlock(write.getKey(), write.getValue());
            else place.applyResolvedPrediction(write.getKey(), write.getValue());
        }
        result.blockEntities()
                .forEach((pos, data) -> player.compensatedWorld.applyPredictedBlockEntityData(
                        new BlockPos(pos.x(), pos.y(), pos.z()), data));
        applyInventory(player, prediction);
        applyPlayerState(player, prediction);
    }

    /** The stacks the client's own use left it with, until a slot packet replaces them. */
    public static void applyInventory(CultPlayer player, Prediction prediction) {
        if (prediction.result().decline() != null) return;
        var storage = player.getInventory().inventory.getInventoryStorage();
        prediction.inventory().forEach((slot, stack) -> {
            int storageSlot = BlockSimulatorInventory.storageSlot(slot);
            player.blockActionReconciler.stackUsed(storageSlot, storage.getItem(storageSlot));
            storage.setItem(storageSlot, stack);
        });
    }

    private static void applyPlayerState(CultPlayer player, Prediction prediction) {
        var result = prediction.result();
        player.checkManager
                .getCompensatedCooldown()
                .applyBlockSimulatorChanges(prediction.input().cooldowns(), result.cooldowns());
        player.food = result.player().foodLevel();
        var active = result.player().activeUse();
        if (player.usesModernJavaItemUse()) {
            if (active != null) {
                Hand usedHand = Hand.valueOf(active.hand().name());
                player.clientItemUse.start(
                        usedHand,
                        player.getInventory().getHandItem(usedHand),
                        active.remainingTicks(),
                        !ItemUseInventory.possiblyRefused(player, usedHand));
            }
        } else {
            if (active != null)
                player.packetStateData.itemInUseHand =
                        Hand.valueOf(active.hand().name());
            player.packetStateData.setSlowedByUsingItem(active != null);
        }
    }

    private static ac.cult.blocksim.interaction.Hand hand(Hand hand) {
        return ac.cult.blocksim.interaction.Hand.valueOf(hand.name());
    }

    private static ac.cult.blocksim.engine.BlockPos position(BlockPos pos) {
        return new ac.cult.blocksim.engine.BlockPos(pos.getX(), pos.getY(), pos.getZ());
    }
}
