package ac.cult.cultac.checks.info;

import static ac.cult.cultac.checks.info.CheckCategory.AIM;
import static ac.cult.cultac.checks.info.CheckCategory.BUILDING;
import static ac.cult.cultac.checks.info.CheckCategory.CLICKING;
import static ac.cult.cultac.checks.info.CheckCategory.CLIENT;
import static ac.cult.cultac.checks.info.CheckCategory.CLOUD;
import static ac.cult.cultac.checks.info.CheckCategory.EXPLOSIVES;
import static ac.cult.cultac.checks.info.CheckCategory.INVENTORY;
import static ac.cult.cultac.checks.info.CheckCategory.KNOCKBACK;
import static ac.cult.cultac.checks.info.CheckCategory.MOVEMENT;
import static ac.cult.cultac.checks.info.CheckCategory.PACKETS;
import static ac.cult.cultac.checks.info.CheckCategory.REACH;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckData;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.CheckNames;
import ac.cult.cultac.checks.CloudVerboseOnly;
import ac.cult.cultac.checks.impl.aim.AimDuplicateLook;
import ac.cult.cultac.checks.impl.aim.AimModulo360;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerThrow;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsA;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsB;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsC;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsD;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsE;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsF;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsG;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsH;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsI;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsK;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsL;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsM;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsN;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsO;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsP;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsQ;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsR;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsT;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsU;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsV;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsW;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsWindow;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsX;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsY;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsZ;
import ac.cult.cultac.checks.impl.badpackets.FreecamA;
import ac.cult.cultac.checks.impl.bedrock.BedrockMovement;
import ac.cult.cultac.checks.impl.breaking.AirLiquidBreak;
import ac.cult.cultac.checks.impl.breaking.FarBreak;
import ac.cult.cultac.checks.impl.breaking.FastBreak;
import ac.cult.cultac.checks.impl.breaking.MultiBreak;
import ac.cult.cultac.checks.impl.breaking.NoSwingBreak;
import ac.cult.cultac.checks.impl.breaking.PositionBreakA;
import ac.cult.cultac.checks.impl.breaking.PositionBreakB;
import ac.cult.cultac.checks.impl.breaking.RotationBreak;
import ac.cult.cultac.checks.impl.breaking.WrongBreak;
import ac.cult.cultac.checks.impl.chat.ChatA;
import ac.cult.cultac.checks.impl.chat.ChatB;
import ac.cult.cultac.checks.impl.chat.ChatC;
import ac.cult.cultac.checks.impl.chat.ChatD;
import ac.cult.cultac.checks.impl.chat.ChatE;
import ac.cult.cultac.checks.impl.cloud.Cloud;
import ac.cult.cultac.checks.impl.cloud.CloudAutomation;
import ac.cult.cultac.checks.impl.cloud.CloudAutomationExperimental;
import ac.cult.cultac.checks.impl.cloud.CloudClient;
import ac.cult.cultac.checks.impl.cloud.CloudClientExperimental;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.checks.impl.cloud.CloudCombatExperimental;
import ac.cult.cultac.checks.impl.cloud.CloudExploit;
import ac.cult.cultac.checks.impl.cloud.CloudExploitExperimental;
import ac.cult.cultac.checks.impl.combat.AutoCart;
import ac.cult.cultac.checks.impl.combat.AutoCartCycle;
import ac.cult.cultac.checks.impl.combat.BedrockEntityHitboxes;
import ac.cult.cultac.checks.impl.combat.BedrockEntityReach;
import ac.cult.cultac.checks.impl.combat.BedrockPlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.BedrockPlayerReach;
import ac.cult.cultac.checks.impl.combat.EntityHitboxes;
import ac.cult.cultac.checks.impl.combat.EntityReach;
import ac.cult.cultac.checks.impl.combat.FairReach;
import ac.cult.cultac.checks.impl.combat.KeepSprint;
import ac.cult.cultac.checks.impl.combat.MultiInteractA;
import ac.cult.cultac.checks.impl.combat.MultiInteractB;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.combat.RidingInteract;
import ac.cult.cultac.checks.impl.combat.SelfInteract;
import ac.cult.cultac.checks.impl.crash.CrashA;
import ac.cult.cultac.checks.impl.crash.CrashB;
import ac.cult.cultac.checks.impl.crash.CrashC;
import ac.cult.cultac.checks.impl.crash.CrashD;
import ac.cult.cultac.checks.impl.crash.CrashE;
import ac.cult.cultac.checks.impl.crash.CrashF;
import ac.cult.cultac.checks.impl.crash.CrashG;
import ac.cult.cultac.checks.impl.crash.CrashH;
import ac.cult.cultac.checks.impl.crash.CrashI;
import ac.cult.cultac.checks.impl.crystal.CrystalA;
import ac.cult.cultac.checks.impl.crystal.CrystalB;
import ac.cult.cultac.checks.impl.crystal.CrystalC;
import ac.cult.cultac.checks.impl.crystal.CrystalD;
import ac.cult.cultac.checks.impl.elytra.ElytraA;
import ac.cult.cultac.checks.impl.elytra.ElytraB;
import ac.cult.cultac.checks.impl.elytra.ElytraC;
import ac.cult.cultac.checks.impl.elytra.ElytraD;
import ac.cult.cultac.checks.impl.elytra.ElytraE;
import ac.cult.cultac.checks.impl.elytra.ElytraF;
import ac.cult.cultac.checks.impl.elytra.ElytraG;
import ac.cult.cultac.checks.impl.elytra.ElytraH;
import ac.cult.cultac.checks.impl.elytra.ElytraI;
import ac.cult.cultac.checks.impl.elytra.ElytraJ;
import ac.cult.cultac.checks.impl.exploit.ExploitA;
import ac.cult.cultac.checks.impl.exploit.ExploitB;
import ac.cult.cultac.checks.impl.exploit.ExploitC;
import ac.cult.cultac.checks.impl.exploit.ExploitF;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.misc.BrandSpoofA;
import ac.cult.cultac.checks.impl.misc.BrandSpoofB;
import ac.cult.cultac.checks.impl.misc.SkinBlinker;
import ac.cult.cultac.checks.impl.movement.GhostFriction;
import ac.cult.cultac.checks.impl.movement.timer.ItemUseBurst;
import ac.cult.cultac.checks.impl.movement.timer.NegativeTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TickTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.VehicleTimer;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsA;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsB;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsC;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsD;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsE;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsF;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsG;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsH;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsI;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsJ;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsK;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsL;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsM;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsN;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsO;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsP;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsQ;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsR;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsS;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsT;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsU;
import ac.cult.cultac.checks.impl.multiactions.MultiActionsV;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderB;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderC;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderD;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderE;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderF;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderG;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderH;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderI;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderJ;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderK;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderL;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderM;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderN;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderO;
import ac.cult.cultac.checks.impl.ping.PingA;
import ac.cult.cultac.checks.impl.ping.TransactionOrder;
import ac.cult.cultac.checks.impl.post.PostCheck;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Angle;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.BoatPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.ElytraPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.HappyGhastPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InputKeys;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.InvalidStep;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoFallPseudo;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.NoSneakSlow;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.OmniSprint;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.RiptideOffset;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Speed;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.Strafe;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VerticalOffset;
import ac.cult.cultac.checks.impl.prediction.runner.ExplosionHandler;
import ac.cult.cultac.checks.impl.prediction.runner.KnockbackHandler;
import ac.cult.cultac.checks.impl.scaffolding.AirLiquidPlace;
import ac.cult.cultac.checks.impl.scaffolding.DuplicateRotPlace;
import ac.cult.cultac.checks.impl.scaffolding.FabricatedPlace;
import ac.cult.cultac.checks.impl.scaffolding.FarPlace;
import ac.cult.cultac.checks.impl.scaffolding.InvalidPlaceA;
import ac.cult.cultac.checks.impl.scaffolding.MultiPlace;
import ac.cult.cultac.checks.impl.scaffolding.RotationPlace;
import ac.cult.cultac.checks.impl.sprint.SprintA;
import ac.cult.cultac.checks.impl.sprint.SprintB;
import ac.cult.cultac.checks.impl.sprint.SprintC;
import ac.cult.cultac.checks.impl.sprint.SprintD;
import ac.cult.cultac.checks.impl.sprint.SprintE;
import ac.cult.cultac.checks.impl.sprint.SprintF;
import ac.cult.cultac.checks.impl.sprint.SprintG;
import ac.cult.cultac.checks.impl.sprint.SprintH;
import ac.cult.cultac.checks.impl.sprint.SprintJ;
import ac.cult.cultac.checks.impl.vehicle.VehicleC;
import ac.cult.cultac.checks.impl.vehicle.VehicleD;
import ac.cult.cultac.checks.impl.vehicle.VehicleE;
import ac.cult.cultac.checks.impl.vehicle.VehicleF;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.AttackPlayerVisibility;
import ac.cult.cultac.checks.impl.visibility.BedrockAttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.BedrockAttackPlayerVisibility;
import ac.cult.cultac.checks.impl.visibility.BedrockBreakVisibility;
import ac.cult.cultac.checks.impl.visibility.BedrockPlaceVisibility;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractPlayerVisibility;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jetbrains.annotations.Nullable;

/**
 * Every check a player builds, listed without a player. Identity comes from each check's {@code @CheckData} or
 * {@code CheckInfo}; only the category is kept here. {@code CheckCatalogTest} fails when the two differ.
 */
public final class CheckCatalog {
    /**
     * One check's identity as the running check reports it.
     *
     * @param names the check's name in each name version; punishments match the name and alerts show it by default
     * @param declaredConfigName the prefix of the check's own config keys where it is not the check's name; else
     *     {@code null} or {@code "DEFAULT"}
     * @param altName the second name punishments match; {@link CheckData#NO_ALTERNATIVE_NAME} for a {@code @CheckData}
     *     check without one, {@code null} for a {@code CheckInfo} check without one
     * @param stableKey the check's identity, the same under every name and in every build
     * @param decay the check's {@code decay} where no file sets it
     * @param setback the check's {@code setbackvl} where no file sets it
     * @param onTrial whether its flags reach no alert and no punishment, as {@link CloudVerboseOnly} says
     */
    public record Entry(
            CheckNames names,
            @Nullable String declaredConfigName,
            @Nullable String altName,
            boolean experimental,
            CheckCategory category,
            String stableKey,
            double decay,
            double setback,
            boolean onTrial) {
        /** The check's name in the newest name version; {@code check-info/en.yml} explains the check under it. */
        public String name() {
            return names.latest();
        }

        public String name(int nameVersion) {
            return names.in(nameVersion);
        }

        /** The prefix of the check's own config keys in the newest name version. */
        public String configName() {
            return configName(CheckNames.LATEST);
        }

        public String configName(int nameVersion) {
            return Check.configName(names.in(nameVersion), declaredConfigName);
        }
    }

    public static final List<Entry> ENTRIES = List.of(
            check(AimDuplicateLook.class, AIM),
            check(AimModulo360.class, AIM),
            check(ExplosionHandler.INFO, KNOCKBACK),
            check(KnockbackHandler.INFO, KNOCKBACK),
            check(AttackEntityVisibility.class, REACH),
            check(AttackPlayerVisibility.class, REACH),
            check(AutoclickerLimit.INFO, CLICKING),
            check(AutoclickerThrow.class, CLICKING),
            check(BedrockAttackEntityVisibility.class, REACH),
            check(BedrockAttackPlayerVisibility.class, REACH),
            check(BedrockEntityHitboxes.class, REACH),
            check(BedrockEntityReach.INFO, REACH),
            check(BedrockPlayerHitboxes.class, REACH),
            check(BedrockPlayerReach.INFO, REACH),
            check(EntityHitboxes.class, REACH),
            check(EntityReach.INFO, REACH),
            check(FairReach.INFO, REACH),
            check(InteractEntityVisibility.class, REACH),
            check(InteractPlayerVisibility.class, REACH),
            check(KeepSprint.INFO, CLICKING),
            check(MultiActionsA.class, CLICKING),
            check(MultiActionsE.class, CLICKING),
            check(MultiActionsF.class, CLICKING),
            check(MultiInteractA.class, CLICKING),
            check(MultiInteractB.class, PACKETS),
            check(CrystalA.class, EXPLOSIVES),
            check(CrystalB.class, EXPLOSIVES),
            check(CrystalC.class, EXPLOSIVES),
            check(CrystalD.class, EXPLOSIVES),
            check(AutoCart.class, EXPLOSIVES),
            check(AutoCartCycle.class, EXPLOSIVES),
            check(PlayerHitboxes.class, REACH),
            check(PlayerReach.INFO, REACH),
            check(RidingInteract.class, PACKETS),
            check(SelfInteract.class, PACKETS),
            check(Angle.INFO, MOVEMENT),
            check(BedrockMovement.INFO, MOVEMENT),
            check(GhostFriction.INFO, MOVEMENT),
            check(NoFallPseudo.INFO, MOVEMENT),
            check(InputKeys.INFO, MOVEMENT),
            check(InvalidStep.INFO, MOVEMENT),
            check(ItemUseBurst.INFO, MOVEMENT),
            check(NoFallExecutor.INFO, MOVEMENT),
            check(NegativeTimerCheck.INFO, MOVEMENT),
            check(NoSlow.INFO, MOVEMENT),
            check(NoSneakSlow.INFO, MOVEMENT),
            check(OmniSprint.INFO, MOVEMENT),
            check(Phase.INFO, MOVEMENT),
            check(RiptideOffset.INFO, MOVEMENT),
            check(OffsetHandler.INFO, MOVEMENT),
            check(Speed.INFO, MOVEMENT),
            check(SprintA.class, MOVEMENT),
            check(SprintB.class, MOVEMENT),
            check(SprintC.class, MOVEMENT),
            check(SprintD.class, MOVEMENT),
            check(SprintE.class, MOVEMENT),
            check(SprintF.class, MOVEMENT),
            check(SprintG.class, MOVEMENT),
            check(SprintH.class, INVENTORY),
            check(SprintJ.class, MOVEMENT),
            check(Strafe.INFO, MOVEMENT),
            check(TickTimer.class, MOVEMENT),
            check(TimerCheck.INFO, MOVEMENT),
            check(VerticalOffset.INFO, MOVEMENT),
            check(ElytraPseudo.INFO, MOVEMENT),
            check(ElytraA.class, MOVEMENT),
            check(ElytraB.class, MOVEMENT),
            check(ElytraC.class, MOVEMENT),
            check(ElytraD.class, MOVEMENT),
            check(ElytraE.class, MOVEMENT),
            check(ElytraF.class, MOVEMENT),
            check(ElytraG.class, MOVEMENT),
            check(ElytraH.class, MOVEMENT),
            check(ElytraI.class, MOVEMENT),
            check(ElytraJ.class, MOVEMENT),
            check(BoatPseudo.INFO, MOVEMENT),
            check(HappyGhastPseudo.INFO, MOVEMENT),
            check(MultiActionsG.class, MOVEMENT),
            check(VehicleTimer.INFO, MOVEMENT),
            check(VehicleC.class, MOVEMENT),
            check(VehicleD.class, MOVEMENT),
            check(VehicleE.class, MOVEMENT),
            check(VehicleF.class, MOVEMENT),
            check(VehicleGround.class, MOVEMENT),
            check(VehicleOffset.INFO, MOVEMENT),
            check(AirLiquidBreak.class, BUILDING),
            check(AirLiquidPlace.class, BUILDING),
            check(BedrockBreakVisibility.class, BUILDING),
            check(BedrockPlaceVisibility.class, BUILDING),
            check(BreakVisibility.class, BUILDING),
            check(DuplicateRotPlace.class, BUILDING),
            check(FabricatedPlace.class, BUILDING),
            check(FarBreak.class, BUILDING),
            check(FarPlace.class, BUILDING),
            check(FastBreak.class, BUILDING),
            check(InvalidPlaceA.class, BUILDING),
            check(MultiActionsB.class, BUILDING),
            check(MultiBreak.class, BUILDING),
            check(MultiPlace.class, BUILDING),
            check(NoSwingBreak.class, BUILDING),
            check(PlaceVisibility.class, BUILDING),
            check(PositionBreakA.class, BUILDING),
            check(PositionBreakB.class, BUILDING),
            check(RotationBreak.class, BUILDING),
            check(RotationPlace.class, BUILDING),
            check(WrongBreak.class, BUILDING),
            check(MultiActionsC.class, INVENTORY),
            check(MultiActionsD.class, INVENTORY),
            check(MultiActionsH.class, INVENTORY),
            check(MultiActionsI.class, INVENTORY),
            check(MultiActionsJ.class, INVENTORY),
            check(MultiActionsK.class, INVENTORY),
            check(MultiActionsL.class, INVENTORY),
            check(MultiActionsM.class, INVENTORY),
            check(MultiActionsN.class, INVENTORY),
            check(MultiActionsO.class, INVENTORY),
            check(MultiActionsP.class, INVENTORY),
            check(MultiActionsQ.class, INVENTORY),
            check(MultiActionsR.class, INVENTORY),
            check(MultiActionsS.class, INVENTORY),
            check(MultiActionsT.class, INVENTORY),
            check(MultiActionsU.class, INVENTORY),
            check(MultiActionsV.class, INVENTORY),
            check(ChatA.class, CLIENT),
            check(ChatB.class, CLIENT),
            check(ChatC.class, INVENTORY),
            check(ChatD.class, CLIENT),
            check(ChatE.class, INVENTORY),
            check(BadPacketsA.class, PACKETS),
            check(BadPacketsB.class, PACKETS),
            check(BadPacketsC.class, PACKETS),
            check(BadPacketsD.class, PACKETS),
            check(BadPacketsE.class, PACKETS),
            check(BadPacketsF.class, PACKETS),
            check(BadPacketsG.class, PACKETS),
            check(BadPacketsH.class, PACKETS),
            check(BadPacketsI.class, PACKETS),
            check(BadPacketsJ.class, PACKETS),
            check(BadPacketsK.class, PACKETS),
            check(BadPacketsL.class, PACKETS),
            check(BadPacketsM.class, PACKETS),
            check(BadPacketsN.class, PACKETS),
            check(BadPacketsO.class, PACKETS),
            check(BadPacketsP.class, INVENTORY),
            check(BadPacketsQ.class, PACKETS),
            check(BadPacketsR.class, PACKETS),
            check(BadPacketsT.class, PACKETS),
            check(BadPacketsU.class, PACKETS),
            check(BadPacketsV.class, PACKETS),
            check(FreecamA.class, MOVEMENT),
            check(BadPacketsVehicle.class, MOVEMENT),
            check(BadPacketsW.class, PACKETS),
            check(BadPacketsWindow.class, INVENTORY),
            check(BadPacketsX.class, PACKETS),
            check(BadPacketsY.class, PACKETS),
            check(BadPacketsZ.class, PACKETS),
            check(ExploitF.class, PACKETS),
            check(PacketOrderB.class, CLICKING),
            check(PacketOrderC.class, PACKETS),
            check(PacketOrderD.class, PACKETS),
            check(PacketOrderE.class, PACKETS),
            check(PacketOrderF.class, PACKETS),
            check(PacketOrderG.class, PACKETS),
            check(PacketOrderH.class, PACKETS),
            check(PacketOrderI.class, PACKETS),
            check(PacketOrderJ.class, CLICKING),
            check(PacketOrderK.class, INVENTORY),
            check(PacketOrderL.class, PACKETS),
            check(PacketOrderM.class, PACKETS),
            check(PacketOrderN.class, PACKETS),
            check(PacketOrderO.class, PACKETS),
            check(PingA.class, PACKETS),
            check(PostCheck.INFO, PACKETS),
            check(SkinBlinker.class, CLIENT),
            check(BrandSpoofA.class, CLIENT),
            check(BrandSpoofB.class, CLIENT),
            check(TransactionOrder.class, PACKETS),
            check(CrashA.class, PACKETS),
            check(CrashB.class, PACKETS),
            check(CrashC.class, PACKETS),
            check(CrashD.class, PACKETS),
            check(CrashE.class, PACKETS),
            check(CrashF.class, PACKETS),
            check(CrashG.class, PACKETS),
            check(CrashH.class, PACKETS),
            check(CrashI.class, PACKETS),
            check(ExploitA.class, PACKETS),
            check(ExploitB.class, PACKETS),
            check(ExploitC.class, PACKETS),
            check(Cloud.class, CLOUD),
            check(CloudCombat.class, CLOUD),
            check(CloudCombatExperimental.class, CLOUD),
            check(CloudAutomation.class, CLOUD),
            check(CloudAutomationExperimental.class, CLOUD),
            check(CloudClient.class, CLOUD),
            check(CloudClientExperimental.class, CLOUD),
            check(CloudExploit.class, CLOUD),
            check(CloudExploitExperimental.class, CLOUD));

    private record Query(String name, String listedName, int nameVersion) {}

    // query runs for every alert; the catalog is searched once per name and name version.
    private static final Map<Query, String> QUERIES = new ConcurrentHashMap<>();

    private CheckCatalog() {}

    private static Entry check(Class<? extends Check> type, CheckCategory category) {
        CheckData data = type.getAnnotation(CheckData.class);
        if (data == null) throw new IllegalArgumentException(type.getName() + " has no @CheckData");
        return new Entry(
                CheckNames.of(data),
                data.configName(),
                data.alternativeName(),
                data.experimental(),
                category,
                data.stableKey(),
                data.decay(),
                data.setback(),
                type.isAnnotationPresent(CloudVerboseOnly.class));
    }

    private static Entry check(CheckInfo info, CheckCategory category) {
        return new Entry(
                info.getNames(),
                info.getConfigName(),
                info.getAltName(),
                info.isExperimental(),
                category,
                info.getStableKey(),
                info.getDecay(),
                info.getSetback(),
                false);
    }

    /**
     * The check {@code query} names, whatever its case: by its name, config name or alternative name in the newest
     * name version, else by a name it had in an older one.
     */
    public static @Nullable Entry find(String query) {
        for (Entry entry : ENTRIES) {
            if (entry.name().equalsIgnoreCase(query)
                    || entry.configName().equalsIgnoreCase(query)
                    || (hasAltName(entry) && entry.altName().equalsIgnoreCase(query))) return entry;
        }
        for (Entry entry : ENTRIES) {
            for (int version = CheckNames.FIRST; version < CheckNames.LATEST; version++) {
                if (entry.name(version).equalsIgnoreCase(query)
                        || entry.configName(version).equalsIgnoreCase(query)) return entry;
            }
        }
        return null;
    }

    /** The check {@code typed} names, whatever its case: as {@link #find} finds it, else by its stable key. */
    public static @Nullable Entry named(String typed) {
        Entry found = find(typed);
        if (found != null) return found;
        for (Entry entry : ENTRIES) {
            if (entry.stableKey().equalsIgnoreCase(typed)) return entry;
        }
        return null;
    }

    /**
     * Every check {@code typed} names, whatever its case, as name version {@code nameVersion} names checks: the checks
     * {@link #find(String, int)} chooses among, else the checks the next later version with that name gives it, else
     * those the first version with it does, else the check whose stable key it is. Empty when it names none. What a
     * name means in a file therefore stays the same when a version is added.
     */
    public static List<Entry> named(String typed, int nameVersion) {
        for (int version = nameVersion; version <= CheckNames.LATEST; version++) {
            List<Entry> named = withName(typed, version);
            if (!named.isEmpty()) return named;
        }
        for (int version = CheckNames.FIRST; version < nameVersion; version++) {
            List<Entry> named = withName(typed, version);
            if (!named.isEmpty()) return named;
        }
        for (Entry entry : ENTRIES) {
            if (entry.stableKey().equalsIgnoreCase(typed)) return List.of(entry);
        }
        return List.of();
    }

    /** The check whose stable key is {@code stableKey}; null when this build has none. */
    public static @Nullable Entry byStableKey(String stableKey) {
        for (Entry entry : ENTRIES) {
            if (entry.stableKey().equals(stableKey)) return entry;
        }
        return null;
    }

    /**
     * The check {@code query} names, whatever its case, as name version {@code nameVersion} names checks; of checks
     * that version names alike, the one whose newest name it is. Else the check {@link #find(String)} gives.
     */
    public static @Nullable Entry find(String query, int nameVersion) {
        Entry named = null;
        for (Entry entry : ENTRIES) {
            if (!entry.name(nameVersion).equalsIgnoreCase(query)
                    && !entry.configName(nameVersion).equalsIgnoreCase(query)
                    && !(hasAltName(entry) && entry.altName().equalsIgnoreCase(query))) continue;
            if (entry.name().equalsIgnoreCase(query)) return entry;
            if (named == null) named = entry;
        }
        return named != null ? named : find(query);
    }

    /**
     * What {@link #find(String, int)} finds the check by that lists of a file of {@code nameVersion} name {@code
     * listedName}, its name in {@link CheckNames#listed}: {@code name}, its name in {@code nameVersion}, unless that finds
     * a check they name otherwise, else {@code listedName}.
     */
    public static String query(String name, String listedName, int nameVersion) {
        return QUERIES.computeIfAbsent(new Query(name, listedName, nameVersion), CheckCatalog::query);
    }

    private static String query(Query query) {
        Entry found = find(query.name(), query.nameVersion());
        boolean same = found != null
                && found.name(CheckNames.listed(query.nameVersion())).equals(query.listedName());
        return same ? query.name() : query.listedName();
    }

    /** The checks whose name, config name or alternative name in {@code nameVersion} is {@code query}, in order. */
    public static List<Entry> withName(String query, int nameVersion) {
        List<Entry> named = new ArrayList<>();
        for (Entry entry : ENTRIES) {
            if (hasName(entry, query, nameVersion)) named.add(entry);
        }
        return named;
    }

    private static boolean hasName(Entry entry, String query, int nameVersion) {
        return entry.name(nameVersion).equalsIgnoreCase(query)
                || entry.configName(nameVersion).equalsIgnoreCase(query)
                || (hasAltName(entry) && entry.altName().equalsIgnoreCase(query));
    }

    private static boolean hasAltName(Entry entry) {
        return entry.altName() != null && !entry.altName().equals(CheckData.NO_ALTERNATIVE_NAME);
    }

    public static List<Entry> byCategory(CheckCategory category) {
        List<Entry> entries = new ArrayList<>();
        for (Entry entry : ENTRIES) {
            if (entry.category() == category) entries.add(entry);
        }
        return entries;
    }

    /** The checks whose name in the newest name version contains {@code query}. */
    public static List<Entry> containing(String query) {
        return containing(query, CheckNames.LATEST);
    }

    /** The checks whose name in {@code nameVersion} contains {@code query}. */
    public static List<Entry> containing(String query, int nameVersion) {
        String lower = query.toLowerCase(Locale.ROOT);
        List<Entry> entries = new ArrayList<>();
        for (Entry entry : ENTRIES) {
            if (entry.name(nameVersion).toLowerCase(Locale.ROOT).contains(lower)) entries.add(entry);
        }
        return entries;
    }
}
