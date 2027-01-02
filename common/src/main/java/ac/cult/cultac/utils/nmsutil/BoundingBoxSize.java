package ac.cult.cultac.utils.nmsutil;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.entity.EntityTypes;
import ac.cult.cultac.bedrock.prediction.state.BedrockBoatProperties;
import ac.cult.cultac.bedrock.prediction.state.BedrockHorseProperties;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.EntityPose;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityArmorStand;
import ac.cult.cultac.utils.data.packetentity.PacketEntityCamel;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityInteraction;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPolarBear;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPufferfish;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySalmon;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySizeable;
import ac.cult.cultac.utils.data.packetentity.PacketEntityStrider;
import ac.cult.cultac.utils.data.packetentity.PacketEntityTrackXRot;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;

public class BoundingBoxSize {

    public static float getWidth(CultPlayer player, PacketEntity packetEntity) {
        return getWidth(packetEntity, player.getClientVersion(), player.isBedrockMovement());
    }

    public static float getWidth(PacketEntity packetEntity, ClientVersion version, boolean bedrock) {
        // A Bedrock client sizes an actor's box by the width and height Geyser sent it times its scale, which can
        // differ from the Java size (a zombie's 1.8 height, a happy ghast's 1.001 scale, a rabbit's 0.55).
        if (bedrock && packetEntity.hasBedrockSize()) return packetEntity.bedrockWidth * packetEntity.bedrockScale;
        if (bedrock && packetEntity.isBoat()) {
            return (float)
                    (packetEntity.bedrockBoat == null
                            ? BedrockBoatProperties.DIMENSIONS.width()
                            : packetEntity.bedrockBoat.dimensions().width());
        }
        if (bedrock && BedrockHorseProperties.supports(packetEntity.type)) {
            return 1.3965F * ((packetEntity.isBaby ? 0.5F : 1.0F) * packetEntity.dimensionScale);
        }
        return width(packetEntity, version, bedrock);
    }

    public static float getReachWidth(CultPlayer player, PacketEntity packetEntity) {
        return getWidth(player, packetEntity);
    }

    private static float getWidthMinusBaby(PacketEntity packetEntity, ClientVersion version, boolean bedrock) {
        // Interaction#getDimensions: EntityDimensions.scalable(DATA_WIDTH_ID, DATA_HEIGHT_ID).
        if (packetEntity instanceof PacketEntityInteraction interaction) return interaction.actionWidth;
        if (packetEntity instanceof PacketEntitySizeable sizeable) {
            int size = size(sizeable, bedrock);
            if (EntityTypeUtil.isCubeMob(packetEntity.type)) {
                return scalesCubeMobType(version, bedrock)
                        ? baseDimensions(packetEntity).width() * size
                        : 2.04f * (0.255f * (float) size);
            }
            if ((packetEntity.type == EntityTypeIds.PHANTOM)) {
                // Phantom#getDefaultDimensions scales by 1 + 0.15 * size from 1.20.2; Bedrock keeps the older width.
                return !bedrock && version.isNewerThanOrEquals(ClientVersion.V_1_20_2)
                        ? 0.9f * (1.0f + 0.15f * size)
                        : 0.9f + size * 0.2f;
            }
        }

        String path = EntityTypeUtil.getKey(packetEntity.type).getPath();
        if (version.isOlderThan(ClientVersion.V_26_1) && path.equals("rabbit")) {
            return 0.4F;
        }
        // EntityType#BEE is sized(0.7F, 0.6F) through 26.1; 26.2 made it 0.55 by 0.5.
        if (version.isOlderThan(ClientVersion.V_26_2) && packetEntity.type == EntityTypeIds.BEE) {
            return 0.7F;
        }
        float exactWidth = baseDimensions(packetEntity).width();
        if (scalesPuff(packetEntity, version, bedrock))
            return exactWidth * ((PacketEntityPufferfish) packetEntity).scale();
        if (scalesSalmon(packetEntity, version, bedrock))
            return exactWidth * ((PacketEntitySalmon) packetEntity).variantScale();
        return Float.isNaN(exactWidth) ? 0.6f : exactWidth;
    }

    public static float getWidth(PacketEntity entity, ClientVersion version) {
        return width(entity, version, false);
    }

    private static float width(PacketEntity entity, ClientVersion version, boolean bedrock) {
        float width = getWidthMinusBaby(entity, version, bedrock);
        if (entity.isBaby && !EntityTypeUtil.isCubeMob(entity.type)) {
            Float independent = independentBabyWidth(entity, version);
            width = independent == null ? width * getBabyScale(entity, version) : independent;
        }
        // AABB orders the corners, so a negative width spans the same box.
        return Math.abs(width) * entity.dimensionScale;
    }

    public static Vec3 getRidingOffsetFromVehicle(PacketEntity entity, CultPlayer player) {
        return getRidingOffsetFromVehicle(entity, player.compensatedEntities.getSelf(), player);
    }

    public static Vec3 getRidingOffsetFromVehicle(PacketEntity entity, PacketEntity passenger, CultPlayer player) {
        SimpleCollisionBox box = entity.getPossibleMovementCollisionBoxes();
        return getRidingOffsetFromVehicle(entity, passenger, player, box);
    }

    public static Vec3 getRidingOffsetFromVehicle(
            PacketEntity entity, PacketEntity passenger, CultPlayer player, SimpleCollisionBox box) {
        return getRidingOffsetFromVehicle(
                entity, passenger, player, box, entity.passengers.indexOf(passenger), entity.passengers.size());
    }

    public static Vec3 getRidingOffsetFromVehicle(
            PacketEntity entity,
            PacketEntity passenger,
            CultPlayer player,
            SimpleCollisionBox box,
            int passengerIndex,
            int passengerCount) {
        double x = (box.maxX + box.minX) / 2.0;
        double y = box.minY;
        double z = (box.maxZ + box.minZ) / 2.0;
        // Vec3#yRot reads Mth, whose table rounds its index for a Java client from 26.4.
        boolean roundedMth = player.trigHandler.roundsMth();

        Vec3 passengerAttachment;
        if (entity instanceof PacketEntityTrackXRot xRotEntity && EntityTypeUtil.isBoat(entity.type)) {
            passengerAttachment = getBoatPassengerAttachmentPoint(
                    entity, passenger, xRotEntity.interpYaw, passengerIndex, passengerCount, roundedMth);
        } else if (entity instanceof PacketEntityCamel camel) {
            passengerAttachment =
                    getCamelPassengerAttachmentPoint(camel, passenger, player, passengerIndex, passengerCount);
        } else {
            passengerAttachment = getDefaultPassengerAttachmentPoint(entity, player, passengerIndex);
        }

        // Vanilla Entity#positionRider subtracts the rider's current, scaled attachment
        // after the vehicle supplies its passenger point, including for stationary seats.
        Vec3 vehicleAttachment = vehicleAttachment(passenger, player, roundedMth);
        return new Vec3(
                x + passengerAttachment.x - vehicleAttachment.x,
                y + passengerAttachment.y - vehicleAttachment.y,
                z + passengerAttachment.z - vehicleAttachment.z);
    }

    /**
     * Entity#getVehicleAttachmentPoint. A baby's BABY_DIMENSIONS scale the type's attachments; from 26.1 those of a
     * baby zombie or piglin name their own.
     */
    private static Vec3 vehicleAttachment(PacketEntity passenger, CultPlayer player, boolean roundedMth) {
        ClientVersion version = player.getClientVersion();
        float scale = passenger.scale;
        if (passenger.isBaby && !player.isBedrockMovement() && version.isNewerThanOrEquals(ClientVersion.V_1_20_5)) {
            if (version.isNewerThanOrEquals(ClientVersion.V_26_1)) {
                switch (EntityTypeUtil.getKey(passenger.type).getPath()) {
                    case "zombie", "frostbite", "drowned", "husk", "zombified_piglin", "piglin":
                        return new Vec3(0.0D, 0.1875F * scale, 0.0D);
                    case "zombie_villager":
                        return new Vec3(0.0D, 0.125F * scale, 0.0D);
                }
            }
            scale *= getBabyScale(passenger, version);
        }
        return nativeVector(baseDimensions(passenger)
                .vehicleAttachment(scale, getAttachmentYaw(passenger, player), roundedMth));
    }

    /**
     * The entity's yRot as the client last positioned its riders. ClientPacketListener#handleMoveEntity skips rotation
     * for an entity whose Entity#isLocalInstanceAuthoritative holds, so the vehicle the local player controls keeps the
     * yaw its own tickRidden set, which its ServerboundMoveVehicle reported; any other entity interpolates the packets'.
     */
    private static float getAttachmentYaw(PacketEntity entity, CultPlayer player) {
        if (player.compensatedEntities.vehicles.canClientEchoLocalAuthoritativeMoveVehiclePacket(entity)) {
            return entity.clientPhysicalYaw;
        }
        return entity instanceof PacketEntityTrackXRot xRotEntity ? xRotEntity.interpYaw : entity.clientPhysicalYaw;
    }

    private static Vec3 getDefaultPassengerAttachmentPoint(
            PacketEntity vehicle, CultPlayer player, int passengerIndex) {
        if (vehicle instanceof PacketEntityInteraction interaction
                && !player.isBedrockMovement()
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
            // Interaction#getDimensions: EntityDimensions.scalable(width, height), whose passenger point is at height.
            return new Vec3(0.0D, interaction.actionHeight, 0.0D);
        }
        int index = Math.max(passengerIndex, 0);
        float vehicleYaw = getAttachmentYaw(vehicle, player);
        ClientVersion version = player.getClientVersion();
        float legacyHeight = legacyHeight(vehicle, version);
        if (!player.isBedrockMovement()
                && version.isNewerThanOrEquals(ClientVersion.V_1_20_5)
                && !Float.isNaN(legacyHeight)) {
            // EntityAttachment.PASSENGER falls back to the type's height; neither type sets a passenger point.
            return new Vec3(0.0D, legacyHeight * vehicle.scale, 0.0D);
        }
        float dimensions = defaultDimensionsScale(vehicle, player.getClientVersion(), player.isBedrockMovement());
        if (!player.isBedrockMovement() && vehicle instanceof PacketEntityArmorStand stand) {
            // ArmorStand#getDefaultDimensions: a marker's fixed 0 x 0 MARKER_DIMENSIONS, else a small stand's
            // BABY_DIMENSIONS, the type's scaled by 0.5, attachments included.
            if (stand.actionMarker()) return new Vec3(0.0D, 0.0D, 0.0D);
            if (stand.isSmall()) dimensions *= 0.5F;
        }
        boolean roundedMth = player.trigHandler.roundsMth();
        Vec3 passengerAttachment = nativeVector(
                baseDimensions(vehicle).passengerAttachment(index, dimensions, vehicle.scale, vehicleYaw, roundedMth));
        if (vehicle instanceof PacketEntityHorse horse) {
            // MCP-Reborn AbstractHorse#getPassengerAttachmentPoint adds this rearing offset to the default point.
            passengerAttachment = passengerAttachment.add(
                    new Vec3(0.0D, 0.15D * horse.standAnimO * vehicle.scale, -0.7D * horse.standAnimO * vehicle.scale)
                            .yRot(-vehicleYaw * ((float) Math.PI / 180F), roundedMth));
        } else if (vehicle instanceof PacketEntityStrider strider) {
            // MCP-Reborn Strider#getPassengerAttachmentPoint adds a client-only
            // walk-animation Y offset before passenger positioning.
            passengerAttachment = passengerAttachment.add(
                    0.0D, (float) strider.getPassengerAttachmentYOffset(roundedMth) * vehicle.scale, 0.0D);
        }
        return passengerAttachment;
    }

    /**
     * MCP-Reborn 26.3 Camel#getPassengerAttachmentPoint: the seat sits {@code 0.5 * scale} ahead of the camel at its
     * sit-animation height, not at the type's default attachment. The rider was last positioned in the previous
     * client tick's ClientLevel#tickEntities, which runs before ClientLevel#tickTime advances the game time that tick's
     * ClientTickEnd recorded.
     */
    private static Vec3 getCamelPassengerAttachmentPoint(
            PacketEntityCamel camel,
            PacketEntity passenger,
            CultPlayer player,
            int passengerIndex,
            int passengerCount) {
        ClientVersion version = player.getClientVersion();
        boolean driver = Math.max(passengerIndex, 0) == 0;
        // LivingEntity#getPassengerRidingPosition passes getScale() * getAgeScale().
        float scale = camel.scale * (camel.isBaby ? getBabyScale(camel, version) : 1.0F);
        float offset = 0.5F;
        if (passengerCount > 1) {
            if (!driver) {
                offset = -0.7F;
            }
            if (passenger.isAnimal()) {
                offset += 0.2F;
            }
        }
        long poseTime = camel.poseTime(player.compensatedWorld.clientGameTime() - 1);
        float height = (float) getCamelBodyAnchorYOffset(camel, version, driver, scale, poseTime);
        return new Vec3(0.0D, height, offset * scale)
                .yRot(-getAttachmentYaw(camel, player) * ((float) Math.PI / 180F), player.trigHandler.roundsMth());
    }

    // MCP-Reborn 26.3 Camel#getBodyAnchorAnimationYOffset at partialTicks 0.
    private static double getCamelBodyAnchorYOffset(
            PacketEntityCamel camel, ClientVersion version, boolean isFront, float scale, long poseTime) {
        double ageSitYOffset = camel.isBaby ? 0.09375 : 0.375;
        double baseSitOffset =
                getCamelPoseHeight(camel, version) * (camel.scale / camel.dimensionScale) - ageSitYOffset;
        float sittingHeightDifference = scale * 1.43F;
        float verticalDrop = sittingHeightDifference - scale * 0.2F;
        float bottomPoint = sittingHeightDifference - verticalDrop;
        boolean isSitting = camel.isCamelSitting();
        boolean isInTransition = poseTime < (isSitting ? 40 : 52);
        if (isInTransition) {
            int animationDuration = isSitting ? 40 : 52;
            int halfPoint;
            float flexPointOffset;
            if (isSitting) {
                halfPoint = 28;
                flexPointOffset = isFront ? 0.5F : 0.1F;
            } else {
                halfPoint = isFront ? 24 : 32;
                flexPointOffset = isFront ? 0.6F : 0.35F;
            }

            float time = Math.clamp((float) poseTime, 0.0F, (float) animationDuration);
            boolean isFirstPart = time < halfPoint;
            float part = isFirstPart ? time / halfPoint : (time - halfPoint) / (animationDuration - halfPoint);
            float flexPoint = sittingHeightDifference - flexPointOffset * verticalDrop;
            baseSitOffset += isSitting
                    ? CultMath.lerp(
                            part,
                            isFirstPart ? sittingHeightDifference : flexPoint,
                            isFirstPart ? flexPoint : bottomPoint)
                    : CultMath.lerp(
                            part,
                            isFirstPart ? bottomPoint - sittingHeightDifference : bottomPoint - flexPoint,
                            isFirstPart ? bottomPoint - flexPoint : 0.0F);
        }

        if (isSitting && !isInTransition) {
            baseSitOffset += bottomPoint;
        }
        return baseSitOffset;
    }

    /** The camel's getDimensions(getPose()).height(): Camel#getDefaultDimensions swaps in sitting dimensions. */
    public static float getCamelPoseHeight(PacketEntityCamel camel, ClientVersion version) {
        if (camel.actionPose != EntityPose.SITTING) {
            return getHeight(camel, version);
        }
        float adultSitting = baseDimensions(camel).height() - 1.43F;
        if (!camel.isBaby) {
            return adultSitting * camel.dimensionScale;
        }
        float babySitting = version.isNewerThanOrEquals(ClientVersion.V_26_2)
                ? 0.425F
                : adultSitting * getBabyScale(camel, version);
        return babySitting * camel.dimensionScale;
    }

    private static Vec3 getBoatPassengerAttachmentPoint(
            PacketEntity vehicle,
            PacketEntity passenger,
            float vehicleYaw,
            int passengerIndex,
            int passengerCount,
            boolean roundedMth) {
        int index = Math.max(passengerIndex, 0);
        float zOffset = getSingleBoatPassengerOffset(vehicle);

        if (passengerCount > 1) {
            zOffset = index == 0 ? 0.2F : -0.6F;
            if (passenger.isAnimal()) {
                zOffset += 0.2F;
            }
        }

        double rideHeight = isRaft(vehicle) ? getHeight(vehicle) * 0.8888889F : getHeight(vehicle) / 3.0F;
        return new Vec3(0.0D, rideHeight, zOffset).yRot(-vehicleYaw * ((float) Math.PI / 180F), roundedMth);
    }

    private static float getSingleBoatPassengerOffset(PacketEntity vehicle) {
        String path = EntityTypeUtil.getKey(vehicle.type).getPath();
        return path.endsWith("_chest_boat") || path.endsWith("_chest_raft") ? 0.15F : 0.0F;
    }

    private static boolean isRaft(PacketEntity vehicle) {
        String path = EntityTypeUtil.getKey(vehicle.type).getPath();
        return path.endsWith("_raft") || path.endsWith("_chest_raft");
    }

    public static float getHeight(CultPlayer player, PacketEntity packetEntity) {
        return getHeight(packetEntity, player.getClientVersion(), player.isBedrockMovement());
    }

    public static float getHeight(PacketEntity packetEntity, ClientVersion version, boolean bedrock) {
        if (bedrock && packetEntity.hasBedrockSize()) return packetEntity.bedrockHeight * packetEntity.bedrockScale;
        if (bedrock && packetEntity.isBoat()) {
            return (float)
                    (packetEntity.bedrockBoat == null
                            ? BedrockBoatProperties.DIMENSIONS.height()
                            : packetEntity.bedrockBoat.dimensions().height());
        }
        if (bedrock && BedrockHorseProperties.supports(packetEntity.type)) {
            return 1.6F * ((packetEntity.isBaby ? 0.5F : 1.0F) * packetEntity.dimensionScale);
        }
        return height(packetEntity, version, bedrock);
    }

    public static float getReachHeight(CultPlayer player, PacketEntity packetEntity) {
        return getHeight(player, packetEntity);
    }

    public static float getHeight(PacketEntity packetEntity) {
        return getHeight(packetEntity, ClientVersion.V_26_2);
    }

    private static float getHeightMinusBaby(PacketEntity packetEntity, ClientVersion version, boolean bedrock) {
        if (packetEntity instanceof PacketEntityInteraction interaction) return interaction.actionHeight;
        if (packetEntity instanceof PacketEntitySizeable sizeable) {
            int size = size(sizeable, bedrock);
            if (EntityTypeUtil.isCubeMob(packetEntity.type)) {
                return scalesCubeMobType(version, bedrock)
                        ? baseDimensions(packetEntity).height() * size
                        : 2.04f * (0.255f * (float) size);
            }
            if (packetEntity.type == EntityTypeIds.PHANTOM
                    && !bedrock
                    && version.isNewerThanOrEquals(ClientVersion.V_1_20_2)) {
                return 0.5f * (1.0f + 0.15f * size);
            }
        }

        float legacyHeight = legacyHeight(packetEntity, version);
        if (!Float.isNaN(legacyHeight)) {
            return legacyHeight;
        }
        float exactHeight = baseDimensions(packetEntity).height();
        if (scalesPuff(packetEntity, version, bedrock))
            return exactHeight * ((PacketEntityPufferfish) packetEntity).scale();
        if (scalesSalmon(packetEntity, version, bedrock))
            return exactHeight * ((PacketEntitySalmon) packetEntity).variantScale();
        if (!bedrock && packetEntity instanceof PacketEntityPolarBear bear && bear.standAnimation() > 0)
            return exactHeight * (1.0F + bear.standAnimation() / 6.0F);
        return Float.isNaN(exactHeight) ? 1.95f : exactHeight;
    }

    public static float getHeight(PacketEntity entity, ClientVersion version) {
        return height(entity, version, false);
    }

    private static float height(PacketEntity entity, ClientVersion version, boolean bedrock) {
        float height = getHeightMinusBaby(entity, version, bedrock);
        if (entity.isBaby && !EntityTypeUtil.isCubeMob(entity.type)) {
            Float independent = independentBabyHeight(entity, version);
            height = independent == null ? height * getBabyScale(entity, version) : independent;
        }
        return Math.abs(height) * entity.dimensionScale;
    }

    /** Whether the entity's height is negative, which {@code AABB} spans below its position. */
    public static boolean spansBelowPosition(CultPlayer player, PacketEntity entity) {
        return (entity instanceof PacketEntityInteraction || entity instanceof PacketEntitySizeable)
                && getHeightMinusBaby(entity, player.getClientVersion(), player.isBedrockMovement()) < 0;
    }

    /** From 1.20.5 AbstractCubeMob#getDefaultDimensions scales the type's 0.52 by the size. */
    private static boolean scalesCubeMobType(ClientVersion version, boolean bedrock) {
        return !bedrock && version.isNewerThanOrEquals(ClientVersion.V_1_20_5);
    }

    /**
     * The factor Phantom, AbstractCubeMob and Salmon#getDefaultDimensions scale the type's dimensions,
     * attachments included, by; 1 for every other entity and for the sizings that do not scale attachments.
     */
    private static float defaultDimensionsScale(PacketEntity entity, ClientVersion version, boolean bedrock) {
        if (scalesSalmon(entity, version, bedrock)) return ((PacketEntitySalmon) entity).variantScale();
        if (bedrock || !(entity instanceof PacketEntitySizeable sizeable)) return 1.0F;
        if (entity.type == EntityTypeIds.PHANTOM && version.isNewerThanOrEquals(ClientVersion.V_1_20_2)) {
            return 1.0F + 0.15F * sizeable.size;
        }
        if (EntityTypeUtil.isCubeMob(entity.type) && scalesCubeMobType(version, false)) {
            return sizeable.size;
        }
        return 1.0F;
    }

    /** The size {@code getDefaultDimensions} scales by. Bedrock sizing keeps a floor of 1. */
    private static int size(PacketEntitySizeable sizeable, boolean bedrock) {
        return bedrock ? Math.max(sizeable.size, 1) : sizeable.size;
    }

    private static float getBabyScale(PacketEntity entity, ClientVersion version) {
        String path = EntityTypeUtil.getKey(entity.type).getPath();
        if (path.equals("turtle")) return 0.3F;
        if (path.equals("happy_ghast")) return 0.2375F;
        if (path.equals("dolphin")) return 0.65F;
        if (path.equals("armadillo")) return 0.6F;
        if (EntityTypeUtil.isCamelFamily(entity.type))
            return version.isNewerThanOrEquals(ClientVersion.V_26_1) ? 0.6F : 0.45F;
        if (version.isNewerThanOrEquals(ClientVersion.V_26_1)) {
            if (path.equals("goat")) return 0.55F;
            // AbstractChestedHorse#babyDimensions and Llama.BABY_DIMENSIONS stay half the adult's.
            if (EntityTypeUtil.isHorseFamily(entity.type) && !EntityTypeUtil.isChestedHorseFamily(entity.type))
                return 0.7F;
        }
        return 0.5F;
    }

    private static Float independentBabyWidth(PacketEntity entity, ClientVersion version) {
        if (version.isOlderThan(ClientVersion.V_26_1)) return null;
        String path = EntityTypeUtil.getKey(entity.type).getPath();
        if (version.isNewerThanOrEquals(ClientVersion.V_26_2)) {
            switch (path) {
                case "axolotl":
                    return 0.375F;
                case "hoglin", "zoglin":
                    return 0.75F;
                case "goat":
                    return 0.45F;
                case "camel", "camel_husk":
                    return 0.95F;
            }
        }
        return switch (path) {
            case "axolotl", "squid", "glow_squid" -> 0.5F;
            case "fox" -> 0.36F;
            case "chicken" -> 0.3F;
            case "rabbit" -> 0.24F;
            case "zombie",
                    "frostbite",
                    "drowned",
                    "husk",
                    "zombie_villager",
                    "zombified_piglin",
                    "villager",
                    "piglin",
                    "piglin_brute" -> 0.49F;
            default -> null;
        };
    }

    private static Float independentBabyHeight(PacketEntity entity, ClientVersion version) {
        if (version.isOlderThan(ClientVersion.V_26_1)) return null;
        String path = EntityTypeUtil.getKey(entity.type).getPath();
        if (version.isNewerThanOrEquals(ClientVersion.V_26_2)) {
            switch (path) {
                case "axolotl":
                    return 0.21F;
                case "hoglin", "zoglin":
                    return 0.85F;
                case "squid", "glow_squid":
                    return 0.5F;
                case "goat":
                    return 0.65F;
                case "camel", "camel_husk":
                    return 1.4F;
                case "zombie",
                        "frostbite",
                        "drowned",
                        "husk",
                        "zombie_villager",
                        "zombified_piglin",
                        "villager",
                        "piglin",
                        "piglin_brute":
                    return 0.98F;
            }
        }
        return switch (path) {
            case "axolotl" -> 0.25F;
            case "fox" -> 0.42F;
            case "chicken", "rabbit" -> 0.4F;
            case "squid", "glow_squid" -> 0.63F;
            case "zombie",
                    "frostbite",
                    "drowned",
                    "husk",
                    "zombie_villager",
                    "zombified_piglin",
                    "villager",
                    "piglin",
                    "piglin_brute" -> 0.99F;
            default -> null;
        };
    }

    /** The 1.21.11 EntityType height of a type 26.x EntityTypes resized, or NaN. */
    private static float legacyHeight(PacketEntity entity, ClientVersion version) {
        if (entity.type == EntityTypeIds.BEE) return version.isOlderThan(ClientVersion.V_26_2) ? 0.6F : Float.NaN;
        if (version.isNewerThanOrEquals(ClientVersion.V_26_1)) return Float.NaN;
        return EntityTypeUtil.isType(entity.type, "rabbit") ? 0.5F : Float.NaN;
    }

    private static boolean scalesSalmon(PacketEntity entity, ClientVersion version, boolean bedrock) {
        return !bedrock
                && entity instanceof PacketEntitySalmon
                && version.isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    private static boolean scalesPuff(PacketEntity entity, ClientVersion version, boolean bedrock) {
        return !bedrock
                && entity instanceof PacketEntityPufferfish
                && version.isNewerThanOrEquals(ClientVersion.V_1_21_11);
    }

    private static EntityTypes.Type baseDimensions(PacketEntity packetEntity) {
        return EntityTypeUtil.modelType(packetEntity.type);
    }

    private static Vec3 nativeVector(ac.cult.blocksim.engine.Vec3 point) {
        return new Vec3(point.x(), point.y(), point.z());
    }
}
