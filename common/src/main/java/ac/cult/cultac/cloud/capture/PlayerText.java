package ac.cult.cultac.cloud.capture;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.PlayerTextCodec;
import ac.cult.cultac.protocol.PlayerTextWire;
import ac.cult.cultac.protocol.PlayerTextWire.Edits;
import ac.cult.cultac.protocol.ProtocolCodecs;
import ac.cult.cultac.protocol.ProtocolContext;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.IdTable;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.anticheat.LogUtil;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import java.util.function.ToIntFunction;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Takes what players write out of a packet before it leaves the server:
 *
 * <ul>
 *   <li>from item stacks, wherever they sit (inventories, equipment, entity data, particles, items inside items, the
 *       stacks a client sends with a click or from the creative inventory), an item's custom or display name, its lore,
 *       a book's pages and title and its opaque, entity or block entity data, and text within the components kept;
 *   <li>from entity data, text components and command strings, sent empty or absent when optional, a painting's title
 *       and author sent empty, NBT (a shoulder parrot) as an empty compound, and a profile cut to its skin;
 *   <li>from resource pack pushes, the prompt sent empty and the URL as an empty string;
 *   <li>from tab list entries, a display name sent empty, a chat session sent absent, and properties cut to one
 *       unsigned skin; from teams, the display name sent empty and the name as one of the stream's own, the entries
 *       kept;
 *   <li>from scoreboards, each objective's name as one of the stream's own (an empty one stays empty), its display
 *       name, render type and number format, and each score's holder, value, display and number format kept as they
 *       came, as a team's prefix and suffix are;
 *   <li>from {@code open_screen}, the window's title, and from {@code player_combat_kill}, the death message, each
 *       sent as an empty text;
 *   <li>from {@code show_dialog}, a dialog sent inline, sent as an empty compound; one named by its registry id stays;
 *   <li>from block entities, in {@code level_chunk_with_light} and {@code block_entity_data}, their data, sent absent.
 * </ul>
 *
 * A clientbound packet goes out only when it is one of these ({@link #CLIENTBOUND}) or carries nothing players write
 * ({@link #TEXT_FREE_CLIENTBOUND}); every other, {@link #WITHHELD_CLIENTBOUND} or not known here, is never sent,
 * whatever the service asks for. A serverbound packet goes out only when it is one of {@link #SERVERBOUND} or
 * {@link #TEXT_FREE_SERVERBOUND}; those the service's capture policy holds private ({@link #PRIVATE_SERVERBOUND}) and
 * those not known here are never sent. A packet with nothing to take is sent as the same array; one that can carry
 * text and does not read to its last byte, within {@link PlayerTextWire#MAX_WORK}, is never sent.
 *
 * <p>Nor is a score or team update the service already holds ({@link Scoreboard}): a {@code set_score} byte for byte
 * the last the stream sent for its objective and holder, or an update ({@code set_player_team} mode 2) byte for byte
 * the last the stream sent for its team, once the frame that carried that one has gone out. Nor is a score of an
 * objective the player sees in the list or below names and in no sidebar. These are counted apart from packets that
 * do not read.
 *
 * <p>Each packet's fields are walked as the client protocol frames them; the values inside (stacks, entity data,
 * particles) by the protocol's {@link PlayerTextCodec}. What goes is cut out of the packet's own bytes, and the rest is
 * sent as it came. Without the protocol's packet ids, no packet is sent. Without that codec, the scoreboard packets
 * ({@link #SCOREBOARD}) are withheld, and every other packet that can carry text and is not withheld goes out as it
 * came, but only on a socket whose connect said {@code textStripped} false, and the intake strips text itself then; on
 * one that said true, it is not sent.
 */
public final class PlayerText {
    /** Clientbound packets that can carry what players write, sent without it. */
    static final Set<String> CLIENTBOUND = Set.of(
            "container_set_slot",
            "container_set_content",
            "set_player_inventory",
            "set_cursor_item",
            "set_equipment",
            "set_entity_data",
            "open_screen",
            "player_combat_kill",
            "show_dialog",
            "resource_pack_push",
            "player_info_update",
            "set_player_team",
            "set_objective",
            "set_score",
            "reset_score",
            "set_display_objective",
            "explode",
            "level_particles",
            "block_entity_data",
            "level_chunk_with_light");
    /** Clientbound packets of numbers, positions, flags and registry ids alone, sent as they are. */
    static final Set<String> TEXT_FREE_CLIENTBOUND = Set.of(
            "add_entity",
            "add_entity_motion",
            "add_experience_orb",
            "add_transient_block",
            "animate",
            "award_stats",
            "block_changed_ack",
            "block_destruction",
            "block_event",
            "block_update",
            "bundle_delimiter",
            "change_difficulty",
            "chunk_batch_finished",
            "chunk_batch_start",
            "chunks_biomes",
            "clear_dialog",
            "clear_titles",
            "container_close",
            "container_set_data",
            "cooldown",
            "damage_event",
            "entity_event",
            "entity_position_sync",
            "forget_level_chunk",
            "game_event",
            "horse_screen_open",
            "hurt_animation",
            "initialize_border",
            "keep_alive",
            "level_event",
            "light_update",
            "login",
            "low_disk_space_warning",
            "mount_screen_open",
            "move_entity_pos",
            "move_entity_pos_rot",
            "move_entity_rot",
            "move_minecart_along_track",
            "move_vehicle",
            "open_book",
            "open_sign_editor",
            "ping",
            "player_abilities",
            "player_combat_end",
            "player_combat_enter",
            "player_info_remove",
            "player_look_at",
            "player_position",
            "player_rotation",
            "pong_response",
            "projectile_power",
            "recipe_book_remove",
            "recipe_book_settings",
            "remove_entities",
            "remove_mob_effect",
            "resource_pack_pop",
            "respawn",
            "rotate_head",
            "section_blocks_update",
            "select_advancements_tab",
            "set_border_center",
            "set_border_lerp_size",
            "set_border_size",
            "set_border_warning_delay",
            "set_border_warning_distance",
            "set_camera",
            "set_chunk_cache_center",
            "set_chunk_cache_radius",
            "set_default_spawn_position",
            "set_entity_link",
            "set_entity_motion",
            "set_experience",
            "set_health",
            "set_held_slot",
            "set_passengers",
            "set_simulation_distance",
            "set_time",
            "set_titles_animation",
            "sound",
            "sound_entity",
            "start_configuration",
            "stop_sound",
            "swing_animation",
            "take_item_entity",
            "teleport_entity",
            "ticking_state",
            "ticking_step",
            "update_attributes",
            "update_mob_effect");
    /**
     * Clientbound packets never sent: chat and command completions, plugin data and cookies, server text plugins fill
     * with what players write (titles, action bars, boss bars, the tab list's header, disconnects, server data and
     * links), stacks and NBT not stripped here (trades, maps, recipes, advancements, tag queries), transfers, and debug
     * and test data.
     */
    static final Set<String> WITHHELD_CLIENTBOUND = Set.of(
            "player_chat",
            "system_chat",
            "disguised_chat",
            "custom_payload",
            "command_suggestions",
            "custom_chat_completions",
            "delete_chat",
            "commands",
            "cookie_request",
            "store_cookie",
            "transfer",
            "disconnect",
            "set_title_text",
            "set_subtitle_text",
            "set_action_bar_text",
            "boss_event",
            "tab_list",
            "server_data",
            "server_links",
            "custom_report_details",
            "merchant_offers",
            "map_item_data",
            "tag_query",
            "update_advancements",
            "update_recipes",
            "update_tags",
            "recipe_book_add",
            "place_ghost_recipe",
            "game_rule_values",
            "post_effects",
            "waypoint",
            "test_instance_block_status",
            "game_test_highlight_pos",
            "debug_sample",
            "debug/block_value",
            "debug/chunk_value",
            "debug/entity_value",
            "debug/event");
    /** Serverbound packets that can carry what players write: the stacks a client sends with a click or creates. */
    static final Set<String> SERVERBOUND = Set.of("container_click", "set_creative_mode_slot");
    /** Serverbound packets of numbers, positions, flags and registry ids alone, sent as they are. */
    static final Set<String> TEXT_FREE_SERVERBOUND = Set.of(
            "accept_teleportation",
            "attack",
            "block_entity_tag_query",
            "bundle_item_selected",
            "change_difficulty",
            "change_game_mode",
            "chunk_batch_received",
            "client_command",
            "client_information",
            "client_tick_end",
            "configuration_acknowledged",
            "container_button_click",
            "container_close",
            "container_slot_state_changed",
            "debug_sample_subscription",
            "debug_subscription_request",
            "entity_tag_query",
            "interact",
            "keep_alive",
            "lock_difficulty",
            "move_player_pos",
            "move_player_pos_rot",
            "move_player_rot",
            "move_player_status_only",
            "move_vehicle",
            "paddle_boat",
            "pick_item",
            "pick_item_from_block",
            "pick_item_from_entity",
            "ping_request",
            "place_recipe",
            "player_abilities",
            "player_action",
            "player_command",
            "player_input",
            "player_loaded",
            "pong",
            "punch",
            "recipe_book_change_settings",
            "recipe_book_seen_recipe",
            "seen_advancements",
            "select_trade",
            "set_beacon",
            "set_carried_item",
            "set_game_rule",
            "spectate_entity",
            "spectator_action",
            "swing",
            "teleport_to_entity",
            "use_item",
            "use_item_on");
    /** Serverbound packets the service's capture policy holds private: chat, commands and plugin data, never sent. */
    static final Set<String> PRIVATE_SERVERBOUND = Set.of(
            "chat",
            "chat_ack",
            "chat_command",
            "chat_command_signed",
            "chat_session_update",
            "command_suggestion",
            "custom_payload",
            "custom_click_action",
            "cookie_response",
            "sign_update",
            "edit_book",
            "rename_item",
            "set_command_block",
            "set_command_minecart",
            "set_jigsaw_block",
            "set_structure_block",
            "set_test_block",
            "test_instance_block_action",
            "jigsaw_generate",
            "resource_pack");

    // Across every stream, for the status command.
    static final LongAdder stripped = new LongAdder();
    static final LongAdder unreadable = new LongAdder();
    static final LongAdder withheld = new LongAdder();
    static final LongAdder unstripped = new LongAdder();
    static final LongAdder unsent = new LongAdder();

    private static final int MAX_JSON_DEPTH = 64;
    private static final int MAX_JSON_NODES = 65536;
    /** Skins kept by their encoded texture value; past either bound a value is read again. */
    private static final int MAX_SKINS = 512;

    private static final int MAX_SKIN_KEY = 2048;
    /** A cached texture value that names no skin to keep. */
    private static final String NO_SKIN = "";
    /** No chat session: a tab list entry's own key and Mojang's signature of it stay on the server. */
    private static final byte[] NO_SESSION = {0};

    private static final Pattern SKIN_URL =
            Pattern.compile("https?://textures\\.minecraft\\.net/texture/[0-9a-f]{1,64}");

    /** What a strip answers for a packet that reads whole and the {@link Scoreboard} does not send. */
    private static final byte[] UNSENT = {};
    /** Packets that name objectives, which go out only under the stream's names for them. */
    static final Set<String> SCOREBOARD =
            Set.of("set_objective", "set_score", "reset_score", "set_display_objective");

    private static final Map<Integer, PlayerText> LOADED = new ConcurrentHashMap<>();
    private static final Map<String, String> SKINS = new ConcurrentHashMap<>();
    /** Protocols with packet ids whose codec did not load; once one is here, connects say {@code textStripped} false. */
    private static final Set<Integer> UNSTRIPPED = ConcurrentHashMap.newKeySet();
    /** Protocols CultAC knows whose packet ids did not load, warned about once. */
    private static final Set<Integer> NO_IDS = ConcurrentHashMap.newKeySet();

    private static final byte WITHHELD = 0;
    private static final byte TEXT_FREE = 1;
    private static final byte STRIP = 2;

    /** Null when the protocol has no codecs here. */
    private final ProtocolVersion version;

    private final PlayerTextCodec values;
    /** By packet id: each clientbound packet's identifier, null for one not known here; null when no id is known. */
    private final String[] clientbound;
    /** The ids of {@code set_display_objective} and {@code set_objective}; -1 when not known. */
    private final int displayObjectiveId, objectiveId;
    /** By packet id: {@link #STRIP}, {@link #TEXT_FREE}, or withheld; null when no id is known. */
    private final byte[] clientboundKinds;
    /** By packet id: each serverbound packet's identifier, null for one not known here; null when no id is known. */
    private final String[] serverbound;
    /** By packet id: {@link #STRIP}, {@link #TEXT_FREE}, or withheld; null when no id is known. */
    private final byte[] serverboundKinds;

    private final ProtocolContext openScreen;
    private final ProtocolContext combatKill;
    private final ProtocolContext explode;
    private final IdTable blockEntityTypes;

    /** Without ids, no packet is ever sent; without {@code values}, one that can carry text only unstripped. */
    PlayerText(
            int protocol,
            PlayerTextCodec values,
            ToIntFunction<String> clientboundIds,
            ToIntFunction<String> serverboundIds) {
        this(protocol, values, clientboundIds, serverboundIds, null);
    }

    /** As the four-argument constructor, with {@code protocol}'s data when it is loaded already. */
    private PlayerText(
            int protocol,
            PlayerTextCodec values,
            ToIntFunction<String> clientboundIds,
            ToIntFunction<String> serverboundIds,
            ProtocolData loaded) {
        Set<String> clientboundNames = new HashSet<>(CLIENTBOUND);
        clientboundNames.addAll(TEXT_FREE_CLIENTBOUND);
        clientboundNames.addAll(WITHHELD_CLIENTBOUND);
        this.clientbound = clientboundIds == null ? null : byId(clientboundNames, clientboundIds);
        this.displayObjectiveId = indexOf(clientbound, "set_display_objective");
        this.objectiveId = indexOf(clientbound, "set_objective");
        this.clientboundKinds = clientbound == null ? null : new byte[clientbound.length];
        for (int id = 0; clientbound != null && id < clientbound.length; id++) {
            String name = clientbound[id];
            if (name == null || WITHHELD_CLIENTBOUND.contains(name)) clientboundKinds[id] = WITHHELD;
            else clientboundKinds[id] = TEXT_FREE_CLIENTBOUND.contains(name) ? TEXT_FREE : STRIP;
        }
        Set<String> serverboundNames = new HashSet<>(SERVERBOUND);
        serverboundNames.addAll(TEXT_FREE_SERVERBOUND);
        serverboundNames.addAll(PRIVATE_SERVERBOUND);
        this.serverbound = serverboundIds == null ? null : byId(serverboundNames, serverboundIds);
        this.serverboundKinds = serverbound == null ? null : new byte[serverbound.length];
        for (int id = 0; serverbound != null && id < serverbound.length; id++) {
            String name = serverbound[id];
            if (name == null || PRIVATE_SERVERBOUND.contains(name)) serverboundKinds[id] = WITHHELD;
            else serverboundKinds[id] = TEXT_FREE_SERVERBOUND.contains(name) ? TEXT_FREE : STRIP;
        }
        ProtocolVersion supported = null;
        ProtocolContext openScreen = null;
        ProtocolContext combatKill = null;
        ProtocolContext explode = null;
        IdTable blockEntityTypes = null;
        if (values != null) {
            try {
                supported = ProtocolVersion.of(protocol);
                ProtocolData data = loaded != null ? loaded : ProtocolData.load(supported);
                openScreen = context(ClientboundPackets.OPEN_SCREEN, data);
                combatKill = context(ClientboundPackets.PLAYER_COMBAT_KILL, data);
                explode = context(ClientboundPackets.EXPLODE, data);
                blockEntityTypes = ModelRegistryData.load(supported).registry("minecraft:block_entity_type");
            } catch (RuntimeException | LinkageError unsupported) {
                values = null;
            }
        }
        this.values = values;
        for (int id = 0; values == null && clientbound != null && id < clientbound.length; id++) {
            if (clientbound[id] != null && SCOREBOARD.contains(clientbound[id])) clientboundKinds[id] = WITHHELD;
        }
        this.version = values == null ? null : supported;
        this.openScreen = openScreen;
        this.combatKill = combatKill;
        this.explode = explode;
        this.blockEntityTypes = blockEntityTypes;
    }

    /**
     * {@code protocol}'s; its packet ids are CultAC's for it, none when CultAC has none. One that cannot strip is not
     * kept, so the next capture tries again.
     */
    public static PlayerText of(int protocol) {
        PlayerText loaded = LOADED.get(protocol);
        if (loaded != null) return loaded;
        loaded = load(protocol, version -> ProtocolCodecs.decoder().playerText(version));
        if (loaded.values == null) {
            if (loaded.clientbound != null && UNSTRIPPED.add(protocol)) {
                LogUtil.warn("Cloud upload has no player text codecs for protocol " + protocol
                        + "; its packets that can carry text are sent unstripped, and connects say textStripped false");
            } else if (loaded.clientbound == null && known(protocol) && NO_IDS.add(protocol)) {
                LogUtil.warn(
                        "Cloud upload has no packet ids for protocol " + protocol + "; none of its packets are sent");
            }
            return loaded;
        }
        PlayerText raced = LOADED.putIfAbsent(protocol, loaded);
        return raced == null ? loaded : raced;
    }

    private static boolean known(int protocol) {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            if (version.protocol() == protocol) return true;
        }
        return false;
    }

    /** Whether every protocol loaded so far that has packet ids has its codec. */
    public static boolean strips() {
        return UNSTRIPPED.isEmpty();
    }

    /** As {@link #strips()}, once every protocol CultAC knows has been loaded. */
    public static boolean stripsEvery() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            if (!UNSTRIPPED.contains(version.protocol())) of(version.protocol());
        }
        return strips();
    }

    /** {@code protocol}'s, its codecs from {@code codecs}: with its ids and no codecs when they do not load. */
    static PlayerText load(int protocol, Function<ProtocolVersion, PlayerTextCodec> codecs) {
        ProtocolVersion version;
        ProtocolData data;
        IdTable clientbound;
        IdTable serverbound;
        try {
            version = ProtocolVersion.of(protocol);
            data = ProtocolData.load(version);
            clientbound = data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND);
            serverbound = data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND);
        } catch (RuntimeException unsupported) {
            return new PlayerText(protocol, null, null, null);
        }
        PlayerTextCodec values;
        try {
            values = codecs.apply(version);
        } catch (RuntimeException | LinkageError unavailable) {
            values = null;
        }
        return new PlayerText(
                protocol,
                values,
                name -> clientbound.id("minecraft:" + name),
                name -> serverbound.id("minecraft:" + name),
                data);
    }

    private static ProtocolContext context(PacketType<?> type, ProtocolData data) {
        return new ProtocolContext(
                type, data, ConnectionPhase.PLAY, type.wireNames().getFirst(), 0, 0);
    }

    private static String[] byId(Set<String> names, ToIntFunction<String> ids) {
        int max = -1;
        for (String name : names) max = Math.max(max, ids.applyAsInt(name));
        String[] byId = new String[max + 1];
        for (String name : names) {
            int id = ids.applyAsInt(name);
            if (id >= 0) byId[id] = name;
        }
        return byId;
    }

    /**
     * A clientbound packet, its id first: the same array when it carries nothing players write, a copy without it, or
     * null when it must not be sent. With {@code textStripped} false, a packet that can carry text goes out as it came
     * when this protocol has no codec.
     */
    byte[] clientbound(int id, byte[] packet, boolean textStripped, TeamNames teams) {
        return clientbound(id, packet, textStripped, teams, null);
    }

    /** As {@link #clientbound(int, byte[], boolean, TeamNames)}, read with {@code reader}; null reads afresh. */
    byte[] clientbound(int id, byte[] packet, boolean textStripped, TeamNames teams, Reader reader) {
        return clientbound(id, packet, 0, packet.length, textStripped, teams, reader);
    }

    /**
     * As {@link #clientbound(int, byte[], boolean, TeamNames, Reader)}, for the packet the {@code length} bytes of
     * {@code packet} from {@code offset}: {@code packet} itself when it goes out as it came.
     */
    byte[] clientbound(
            int id, byte[] packet, int offset, int length, boolean textStripped, TeamNames teams, Reader reader) {
        byte kind =
                clientboundKinds != null && id >= 0 && id < clientboundKinds.length ? clientboundKinds[id] : WITHHELD;
        if (kind == TEXT_FREE) return packet;
        if (kind == WITHHELD) {
            withheld.increment();
            return null;
        }
        if (values == null && !textStripped) return unstripped(packet);
        return counted(packet, strip(true, clientbound[id], packet, offset, length, teams, reader));
    }

    /** As {@link #clientbound(int, byte[], boolean, TeamNames)}, for a serverbound packet. */
    byte[] serverbound(int id, byte[] packet, boolean textStripped) {
        return serverbound(id, packet, textStripped, null);
    }

    /** As {@link #serverbound(int, byte[], boolean)}, read with {@code reader}; null reads afresh. */
    byte[] serverbound(int id, byte[] packet, boolean textStripped, Reader reader) {
        return serverbound(id, packet, 0, packet.length, textStripped, reader);
    }

    /**
     * As {@link #serverbound(int, byte[], boolean, Reader)}, for the packet the {@code length} bytes of {@code packet}
     * from {@code offset}: {@code packet} itself when it goes out as it came.
     */
    byte[] serverbound(int id, byte[] packet, int offset, int length, boolean textStripped, Reader reader) {
        if (serverbound == null) {
            withheld.increment();
            return null;
        }
        byte kind = id >= 0 && id < serverboundKinds.length ? serverboundKinds[id] : WITHHELD;
        if (kind == WITHHELD) {
            withheld.increment();
            return null;
        }
        if (kind == TEXT_FREE) return packet;
        if (values == null && !textStripped) return unstripped(packet);
        return counted(packet, strip(false, serverbound[id], packet, offset, length, null, reader));
    }

    /** Whether a packet goes out unstripped on a socket that said {@code textStripped} false: this protocol has no codec. */
    boolean unstripped(boolean clientbound, int id) {
        if (values != null || id < 0) return false;
        if (clientbound)
            return clientboundKinds != null && id < clientboundKinds.length && clientboundKinds[id] == STRIP;
        return serverbound != null
                && id < serverbound.length
                && serverbound[id] != null
                && SERVERBOUND.contains(serverbound[id]);
    }

    /** Whether clientbound packet {@code id} can change what a display slot shows. */
    boolean showsObjectives(int id) {
        return id >= 0 && (id == displayObjectiveId || id == objectiveId);
    }

    private static int indexOf(String[] names, String name) {
        for (int id = 0; names != null && id < names.length; id++) if (name.equals(names[id])) return id;
        return -1;
    }

    private static byte[] unstripped(byte[] packet) {
        unstripped.increment();
        return packet;
    }

    private static byte[] counted(byte[] packet, byte[] kept) {
        if (kept == UNSENT) {
            unsent.increment();
            return null;
        }
        if (kept == null) unreadable.increment();
        else if (kept != packet) stripped.increment();
        return kept;
    }

    /** One status line. */
    public static String summary() {
        return String.format(
                Locale.ROOT,
                "Player text: %d packets sent without it, %d unreadable not sent, %d withheld, %d sent unstripped,"
                        + " %d score and team updates the service holds not sent",
                stripped.sum(),
                unreadable.sum(),
                withheld.sum(),
                unstripped.sum(),
                unsent.sum());
    }

    /**
     * {@code packet} without what players write, the same array when it has none, or null when it does not read to its
     * last byte, as such a packet cannot be told clean, or the {@link Scoreboard} does not send it. Teams and objectives
     * are renamed by {@code teams}.
     */
    byte[] strip(boolean clientbound, String identifier, byte[] packet, TeamNames teams) {
        return strip(clientbound, identifier, packet, teams, null);
    }

    /** As {@link #strip(boolean, String, byte[], TeamNames)}, read with {@code reader}; null reads afresh. */
    byte[] strip(boolean clientbound, String identifier, byte[] packet, TeamNames teams, Reader reader) {
        byte[] kept = strip(clientbound, identifier, packet, 0, packet.length, teams, reader);
        return kept == UNSENT ? null : kept;
    }

    /** As {@link #strip(boolean, String, byte[], TeamNames, Reader)}, {@link #UNSENT} for one not sent that reads. */
    private byte[] strip(
            boolean clientbound,
            String identifier,
            byte[] packet,
            int offset,
            int length,
            TeamNames teams,
            Reader reader) {
        if (values == null) return null;
        Walk walk = reader == null ? new Walk() : reader.walk(this);
        walk.start(
                reader == null
                        ? Unpooled.wrappedBuffer(packet, offset, length)
                        : reader.wrap(packet, offset, length),
                teams);
        try {
            try {
                Wire.readVarInt(walk.in);
                boolean framed = clientbound ? walk.clientbound(identifier) : walk.serverbound(identifier);
                if (!framed || walk.in.isReadable()) return null;
            } catch (RuntimeException | StackOverflowError unreadable) {
                return null;
            }
            byte[] kept = walk.edits == null || walk.edits.isEmpty() ? packet : walk.edits.apply(walk.in, 0, length);
            if (walk.change == null) return kept;
            boolean sends = kept != packet
                    ? teams.scoreboard.sends(walk.change, walk.board, walk.holder, walk.slot, kept, 0, kept.length)
                    : teams.scoreboard.sends(walk.change, walk.board, walk.holder, walk.slot, packet, offset, length);
            return sends ? kept : UNSENT;
        } finally {
            if (reader != null) walk.start(null, null);
        }
    }

    /**
     * One stream's means of reading packets: a walk it reuses, and one buffer of up to {@link #MAX_KEPT_BYTES} a packet
     * that fits is copied into. Used only on its stream's event loop, one packet at a time.
     */
    static final class Reader {
        static final int MAX_KEPT_BYTES = 8 * 1024;
        private static final int MIN_KEPT_BYTES = 256;

        private ByteBuf kept;
        private Walk walk;

        /** {@code text}'s walk, reset by each start. */
        private Walk walk(PlayerText text) {
            if (walk == null || walk.owner() != text) walk = text.new Walk();
            return walk;
        }

        /**
         * A buffer holding {@code packet} as {@link Unpooled#wrappedBuffer(byte[])} does: its bytes from index 0, the
         * reader index and marks at 0 and the writer index at its length. Its capacity may be larger: a walk reads only
         * between the indices. Valid until the next call.
         */
        ByteBuf wrap(byte[] packet) {
            return wrap(packet, 0, packet.length);
        }

        /** As {@link #wrap(byte[])}, for the packet the {@code length} bytes of {@code packet} from {@code offset}. */
        ByteBuf wrap(byte[] packet, int offset, int length) {
            if (length == 0 || length > MAX_KEPT_BYTES) return Unpooled.wrappedBuffer(packet, offset, length);
            ByteBuf in = kept;
            if (in == null || in.capacity() < length) {
                int capacity = Math.max(MIN_KEPT_BYTES, Integer.highestOneBit(length - 1) << 1);
                in = Unpooled.wrappedBuffer(new byte[Math.min(MAX_KEPT_BYTES, capacity)]);
                kept = in;
            }
            in.setBytes(0, packet, offset, length);
            in.setIndex(0, 0).markReaderIndex().markWriterIndex().writerIndex(length);
            return in;
        }
    }

    /** One packet's fields, as its protocol frames them, and what is cut from them. */
    private final class Walk implements PlayerTextCodec.Cuts {
        ByteBuf in;
        TeamNames teams;
        Edits edits;
        /** What this packet changes in the stream's {@link Scoreboard} once it reads whole; null for nothing. */
        Change change;
        /** The objective or team {@link #change} names, as the stream names it; null for every objective. */
        String board;
        /** The score holder {@link #change} names. */
        String holder;
        /** The display slot {@link #change} names. */
        int slot;

        private int spent;

        /** Starts reading {@code in} afresh. */
        void start(ByteBuf in, TeamNames teams) {
            this.in = in;
            this.teams = teams;
            if (edits != null) edits.reset();
            change = null;
            board = null;
            holder = null;
            slot = 0;
            spent = 0;
        }

        PlayerText owner() {
            return PlayerText.this;
        }

        @Override
        public void cut(int start, int end, byte[] replacement) {
            work(1);
            if (edits == null) edits = new Edits();
            edits.add(start, end, replacement);
        }

        @Override
        public void work(int units) {
            spent = PlayerTextWire.charge(spent, units);
        }

        @Override
        public String skin(String textures) {
            return texture(textures);
        }

        /** False for a packet with no framing here. */
        boolean clientbound(String identifier) {
            switch (identifier) {
                case "container_set_slot" -> {
                    Wire.readVarInt(in); // Window.
                    Wire.readVarInt(in); // State.
                    in.skipBytes(2); // Slot.
                    values.stack(in, this);
                }
                case "container_set_content" -> {
                    Wire.readVarInt(in); // Window.
                    Wire.readVarInt(in); // State.
                    int slots = count();
                    for (int i = 0; i < slots; i++) values.stack(in, this);
                    values.stack(in, this); // Carried.
                }
                case "set_player_inventory" -> {
                    Wire.readVarInt(in); // Slot.
                    values.stack(in, this);
                }
                case "set_cursor_item" -> values.stack(in, this);
                case "set_equipment" -> {
                    Wire.readVarInt(in); // Entity.
                    int slot;
                    do {
                        slot = in.readUnsignedByte();
                        values.stack(in, this);
                    } while ((slot & 0x80) != 0);
                }
                case "set_entity_data" -> {
                    Wire.readVarInt(in); // Entity.
                    values.entityData(in, this);
                }
                case "open_screen" -> {
                    ClientboundPackets.OPEN_SCREEN.codec().read(in, openScreen);
                    text();
                }
                case "player_combat_kill" -> {
                    ClientboundPackets.PLAYER_COMBAT_KILL.codec().read(in, combatKill);
                    text();
                }
                case "show_dialog" -> {
                    if (Wire.readVarInt(in) == 0) PlayerTextWire.compound(in, this);
                }
                case "resource_pack_push" -> {
                    in.skipBytes(16); // Pack.
                    PlayerTextWire.emptyString(in, this); // URL: it can name the player.
                    string(); // Hash.
                    in.skipBytes(1); // Forced.
                    if (in.readBoolean()) text(); // Prompt.
                }
                case "player_info_update" -> playerInfo();
                case "set_player_team" -> team();
                case "set_objective" -> {
                    board = objective();
                    int method = in.readByte();
                    if (method == 0 || method == 2) {
                        PlayerTextWire.nbt(in); // Display name.
                        Wire.readVarInt(in); // Render type.
                        numberFormat();
                    }
                    change = switch (method) {
                        case 0 -> Change.CREATED;
                        case 1 -> Change.REMOVED;
                        default -> Change.OBJECTIVE;
                    };
                }
                case "set_score" -> {
                    holder = Wire.readString(in, Wire.MAX_STRING_LENGTH);
                    board = objective();
                    Wire.readVarInt(in); // Value.
                    if (in.readBoolean()) PlayerTextWire.nbt(in); // Display.
                    numberFormat();
                    change = Change.SCORE;
                }
                case "reset_score" -> {
                    holder = Wire.readString(in, Wire.MAX_STRING_LENGTH);
                    if (in.readBoolean()) board = objective();
                    change = Change.RESET;
                }
                case "set_display_objective" -> {
                    slot = Wire.readVarInt(in);
                    board = objective();
                    change = Change.DISPLAY;
                }
                case "explode" -> {
                    ClientboundPackets.EXPLODE.codec().read(in, explode);
                    // 26.4 sends the particle and the sound each behind a presence flag.
                    boolean optional = version.atLeast(ProtocolVersion.V26_4);
                    if (!optional || in.readBoolean()) values.particle(in, this);
                    if (!optional || in.readBoolean()) sound();
                    if (version.atLeast(ProtocolVersion.V1_21_9)) {
                        int particles = count();
                        for (int i = 0; i < particles; i++) {
                            values.particle(in, this);
                            in.skipBytes(8); // Scaling and speed.
                            Wire.readVarInt(in); // Weight.
                        }
                    }
                    // Plays its sound: on 26.3 alone, whose successor leaves the sound absent instead.
                    if (version.atLeast(ProtocolVersion.V26_3) && !optional) in.skipBytes(1);
                }
                case "level_particles" -> {
                    if (version.atLeast(ProtocolVersion.V26_3)) {
                        values.particle(in, this);
                        in.skipBytes(2 + 24 + 12 + 12); // Flags, position, offset and speeds.
                        Wire.readVarInt(in); // Count.
                        Wire.readVarInt(in); // Randomization.
                    } else {
                        in.skipBytes(version.atLeast(ProtocolVersion.V1_21_4) ? 2 : 1); // Flags.
                        in.skipBytes(24 + 12 + 4 + 4); // Position, offset, speed and count.
                        values.particle(in, this);
                    }
                }
                case "block_entity_data" -> {
                    in.skipBytes(8); // Position.
                    blockEntityTypes.name(Wire.readVarInt(in)); // Type: an unknown one throws.
                    PlayerTextWire.absent(in, this);
                }
                case "level_chunk_with_light" -> levelChunk();
                default -> {
                    return false;
                }
            }
            return true;
        }

        /** False for a packet with no framing here. */
        boolean serverbound(String identifier) {
            switch (identifier) {
                case "container_click" -> {
                    Wire.readVarInt(in); // Window.
                    Wire.readVarInt(in); // State.
                    in.skipBytes(3); // Slot and button.
                    Wire.readVarInt(in); // Mode.
                    int changed = count();
                    for (int i = 0; i < changed; i++) {
                        in.skipBytes(2); // Slot.
                        clicked();
                    }
                    clicked(); // Carried.
                }
                case "set_creative_mode_slot" -> {
                    in.skipBytes(2); // Slot.
                    values.creativeStack(in, this);
                }
                default -> {
                    return false;
                }
            }
            return true;
        }

        /** A stack a click sends: whole before 1.21.5, as hashes of its components, with no text, from then on. */
        private void clicked() {
            if (!version.atLeast(ProtocolVersion.V1_21_5)) {
                values.stack(in, this);
                return;
            }
            if (!in.readBoolean()) return;
            Wire.readVarInt(in); // Item.
            Wire.readVarInt(in); // Count.
            int components = count();
            for (int i = 0; i < components; i++) {
                Wire.readVarInt(in); // Type.
                in.skipBytes(4); // Hash.
            }
            int removed = count();
            for (int i = 0; i < removed; i++) Wire.readVarInt(in);
        }

        /** Tab list entries: identity, game mode, latency and listing kept, a display name sent empty. */
        private void playerInfo() {
            int actions = in.readUnsignedByte();
            if (!version.atLeast(ProtocolVersion.V1_21_4)) actions &= 0x7F; // No hat action before 1.21.4.
            int entries = count();
            for (int i = 0; i < entries; i++) {
                in.skipBytes(16); // Player.
                if ((actions & 0x01) != 0) {
                    Wire.readString(in, Wire.MAX_STRING_LENGTH); // Name.
                    properties();
                }
                if ((actions & 0x02) != 0) {
                    int start = in.readerIndex();
                    if (in.readBoolean()) {
                        in.skipBytes(16 + 8); // Session and key expiry.
                        in.skipBytes(length()); // Key.
                        in.skipBytes(length()); // Key signature.
                        cut(start, in.readerIndex(), NO_SESSION);
                    }
                }
                if ((actions & 0x04) != 0) Wire.readVarInt(in); // Game mode.
                if ((actions & 0x08) != 0) in.skipBytes(1); // Listed.
                if ((actions & 0x10) != 0) Wire.readVarInt(in); // Latency.
                if ((actions & 0x20) != 0 && in.readBoolean()) text(); // Display name.
                if ((actions & 0x40) != 0) Wire.readVarInt(in); // List order.
                if ((actions & 0x80) != 0) in.skipBytes(1); // Hat.
            }
        }

        /** A profile's properties: none but its one skin, unsigned, which goes too when it is not on Mojang's server. */
        private void properties() {
            int start = in.readerIndex();
            int properties = count();
            if (properties == 0) return;
            String textures = null;
            boolean skin = true;
            for (int p = 0; p < properties; p++) {
                String name = Wire.readString(in, Wire.MAX_STRING_LENGTH);
                String value = Wire.readString(in, Wire.MAX_STRING_LENGTH);
                if (in.readBoolean()) string(); // Signature.
                if (!name.equals("textures")) continue;
                skin = textures == null;
                textures = value;
            }
            String kept = skin && textures != null ? texture(textures) : null;
            ByteBuf out = Unpooled.buffer();
            try {
                if (kept == null) {
                    Wire.writeVarInt(out, 0);
                } else {
                    Wire.writeVarInt(out, 1);
                    Wire.writeString(out, "textures", Wire.MAX_STRING_LENGTH);
                    Wire.writeString(out, kept, Wire.MAX_STRING_LENGTH);
                    out.writeBoolean(false);
                }
                int length = in.readerIndex() - start;
                if (out.readableBytes() != length || !ByteBufUtil.equals(in, start, out, 0, length)) {
                    cut(start, in.readerIndex(), ByteBufUtil.getBytes(out));
                }
            } finally {
                out.release();
            }
        }

        /**
         * A team: its name sent as the stream's name for it, its mode, options, prefix, suffix and entries kept, and its
         * display name sent empty.
         */
        private void team() {
            int start = in.readerIndex();
            String team = Wire.readString(in, Wire.MAX_STRING_LENGTH);
            TeamNames.Name name = teams.named(team);
            cut(start, in.readerIndex(), name.encoded());
            board = name.digits();
            int mode = in.readByte();
            if (mode < 0 || mode > 4) throw new IllegalArgumentException("Unknown team mode " + mode);
            if (mode == 2) change = Change.TEAM_UPDATE;
            else if (mode <= 1) change = Change.TEAM_RESET;
            if (mode == 0 || mode == 2) {
                if (version.atLeast(ProtocolVersion.V26_2)) {
                    text(); // Display name.
                    PlayerTextWire.nbt(in); // Prefix.
                    PlayerTextWire.nbt(in); // Suffix.
                    Wire.readVarInt(in); // Name tags.
                    Wire.readVarInt(in); // Collisions.
                    if (in.readBoolean()) Wire.readVarInt(in); // Colour.
                    in.skipBytes(1); // Flags.
                } else {
                    text(); // Display name.
                    in.skipBytes(1); // Flags.
                    if (version.atLeast(ProtocolVersion.V1_21_5)) {
                        Wire.readVarInt(in); // Name tags.
                        Wire.readVarInt(in); // Collisions.
                    } else {
                        string(); // Name tags.
                        string(); // Collisions.
                    }
                    Wire.readVarInt(in); // Colour.
                    PlayerTextWire.nbt(in); // Prefix.
                    PlayerTextWire.nbt(in); // Suffix.
                }
            }
            if (mode == 0 || mode == 3 || mode == 4) {
                int entries = count();
                for (int i = 0; i < entries; i++) Wire.readString(in, Wire.MAX_STRING_LENGTH);
            }
        }

        /** An objective's name, sent as the stream's name for it, an empty one as it came; that name. */
        private String objective() {
            int start = in.readerIndex();
            String objective = Wire.readString(in, Wire.MAX_STRING_LENGTH);
            if (objective.isEmpty()) return objective;
            TeamNames.Name name = teams.named(objective);
            cut(start, in.readerIndex(), name.encoded());
            return name.digits();
        }

        /** A number format that may be absent: blank, styled (a style) or fixed (a text component), kept. */
        private void numberFormat() {
            if (!in.readBoolean()) return;
            int type = Wire.readVarInt(in);
            if (type == 1 || type == 2) PlayerTextWire.nbt(in);
            else if (type != 0) throw new IllegalArgumentException("Unknown number format " + type);
        }

        /** A chunk: its block entities' data sent absent, the rest as it came. */
        private void levelChunk() {
            in.skipBytes(8); // Position.
            if (!version.atLeast(ProtocolVersion.V1_21_5)) {
                PlayerTextWire.optionalNbt(in); // Heightmaps.
            } else {
                int heightmaps = count();
                for (int i = 0; i < heightmaps; i++) {
                    Wire.readVarInt(in); // Type.
                    in.skipBytes(Math.multiplyExact(length(), 8));
                }
            }
            in.skipBytes(length()); // Sections.
            int entities = count();
            for (int i = 0; i < entities; i++) {
                in.skipBytes(3); // Packed position.
                Wire.readVarInt(in); // Type.
                PlayerTextWire.absent(in, this);
            }
            for (int i = 0; i < 4; i++) { // Light masks.
                int words = length();
                in.skipBytes(version.atLeast(ProtocolVersion.V26_3) ? words : Math.multiplyExact(words, 8));
            }
            for (int i = 0; i < 2; i++) { // Sky, then block light.
                int arrays = count();
                for (int j = 0; j < arrays; j++) in.skipBytes(length());
            }
        }

        /** A sound by registry id, or inline: its name and an optional fixed range. */
        private void sound() {
            if (Wire.readVarInt(in) != 0) return;
            string();
            if (in.readBoolean()) in.skipBytes(4);
        }

        /** A text component, sent empty. */
        private void text() {
            PlayerTextWire.text(in, this);
        }

        private void string() {
            PlayerTextWire.string(in);
        }

        /** A count of values that each take at least a byte, charged to the walk. */
        private int count() {
            return PlayerTextWire.count(in, this);
        }

        /** A length of bytes skipped whole. */
        private int length() {
            return Wire.readLength(in, in.readableBytes());
        }
    }

    /**
     * One stream's names for teams and objectives: each name hashed under a key of the stream's own, so the same team
     * or objective keeps one name in the stream and no name can be read back or matched across streams. It also holds
     * the stream's {@link Scoreboard}.
     */
    static final class TeamNames {
        private static final SecureRandom KEYS = new SecureRandom();
        private static final byte[] HEX_DIGITS = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

        /** Names of up to this many chars are kept once worked out, at most {@link #MAX_NAMES} of them. */
        private static final int MAX_NAME_CHARS = 64;

        private static final int MAX_NAMES = 256;

        /** A name in this stream: as the protocol writes it, and its sixteen hex digits. */
        record Name(byte[] encoded, String digits) {}

        final Scoreboard scoreboard = new Scoreboard();

        private final byte[] key;
        private final Map<String, Name> names = new HashMap<>();
        private Mac mac;

        TeamNames() {
            this(null);
        }

        /** Names under {@code key}; a null one is drawn at random on first use. */
        TeamNames(byte[] key) {
            this.key = key;
        }

        /** {@code name}'s name in this stream, the team's or objective's. */
        Name named(String name) {
            Name known = names.get(name);
            if (known != null) return known;
            byte[] encoded = encoded(name);
            known = new Name(encoded, new String(encoded, 1, encoded.length - 1, StandardCharsets.US_ASCII));
            if (name.length() <= MAX_NAME_CHARS && names.size() < MAX_NAMES) names.put(name, known);
            return known;
        }

        /** {@code team}'s name in this stream: sixteen hex digits. */
        String of(String team) {
            if (mac == null) mac = mac(key);
            byte[] hash = mac.doFinal(team.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        }

        /** {@link #of}, as the protocol writes a string: its length, then its digits. */
        byte[] encoded(String team) {
            if (mac == null) mac = mac(key);
            byte[] hash = mac.doFinal(team.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[17];
            out[0] = 16;
            for (int i = 0; i < 8; i++) {
                out[1 + 2 * i] = HEX_DIGITS[(hash[i] >> 4) & 0xF];
                out[2 + 2 * i] = HEX_DIGITS[hash[i] & 0xF];
            }
            return out;
        }

        private static Mac mac(byte[] key) {
            byte[] secret = key;
            if (secret == null) {
                secret = new byte[32];
                KEYS.nextBytes(secret);
            }
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(secret, "HmacSHA256"));
                return mac;
            } catch (GeneralSecurityException missing) {
                throw new IllegalStateException(missing);
            }
        }
    }

    /** What a scoreboard or team packet changes in its stream's {@link Scoreboard}. */
    private enum Change {
        /** An objective removed (method 1). */
        REMOVED,
        SCORE,
        RESET,
        /** A team updated (mode 2). */
        TEAM_UPDATE,
        /** A team created or removed (mode 0 or 1). */
        TEAM_RESET,
        /** An objective shown in a display slot, or the slot cleared. */
        DISPLAY,
        /** An objective created (method 0). */
        CREATED,
        /** An objective updated (method 2). */
        OBJECTIVE
    }

    /**
     * One stream's last {@code set_score} for each objective and holder and last update for each team, each held as a
     * hash of its bytes with the frame it was tapped into. A packet byte for byte the one held is not sent once that
     * frame has gone out; a frame that does not go out whole takes every entry from it on with it, and a reset or
     * removal takes the entries it names. Each entry is charged {@link #ENTRY_BYTES} and its names, whatever its
     * packet's size, and each objective with scores held {@link #OBJECTIVE_BYTES}; what is held comes to at most
     * {@link #MAX_HELD_BYTES}, and past it a packet is sent each time. Objectives and teams are known by the stream's
     * names for them.
     *
     * <p>It also knows which objective each display slot shows. A score of an objective shown in the list or below
     * names and in no sidebar slot is not sent; one of an objective shown nowhere is. Slots are known only for
     * objectives whose creation was read here with every objective and display packet the client got since; scores of
     * any other objective are sent.
     */
    static final class Scoreboard {
        static final int MAX_HELD_BYTES = 256 * 1024;
        /** What an entry costs beyond its names: its map nodes, key and hash. */
        static final int ENTRY_BYTES = 112;
        /** What an objective with scores held costs: its map node, name and map of holders. */
        static final int OBJECTIVE_BYTES = 200;
        /** The display slot of the sidebar; slots from {@link #TEAM_SIDEBARS} on are the sidebars of each team color. */
        private static final int SIDEBAR = 1;
        private static final int TEAM_SIDEBARS = 3;
        static final int MAX_KNOWN = 64;

        private record Held(long hash, int length, long frame) {}

        /** By objective, by holder. */
        private final Map<String, Map<String, Held>> scores = new HashMap<>();

        private final Map<String, Held> teams = new HashMap<>();
        /** By display slot, the objective it shows, of those in {@link #known}. */
        private final Map<Integer, String> shown = new HashMap<>();
        /** Objectives whose every display slot is known, at most {@link #MAX_KNOWN}. */
        private final Set<String> known = new HashSet<>();
        /** Objective and display packets written to the client, and those of them read here. */
        private long expected, read;

        private long heldBytes;
        /** The frame packets are tapped into. */
        private long frame;
        /** The last frame that went out. */
        private long sent = Long.MIN_VALUE;

        private MessageDigest digest;

        /** Packets are tapped into frame {@code frame}. */
        void tapping(long frame) {
            this.frame = frame;
        }

        /** Frame {@code frame} went out, with every packet tapped into it. */
        void sent(long frame) {
            sent = Math.max(sent, frame);
        }

        /** Frame {@code frame} did not go out whole: what was tapped into it and later is not known to be sent. */
        void lost(long frame) {
            for (Iterator<Map.Entry<String, Map<String, Held>>> it = scores.entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, Map<String, Held>> objective = it.next();
                String name = objective.getKey();
                objective.getValue().entrySet().removeIf(score -> score.getValue().frame >= frame
                        && released(cost(name, score.getKey())));
                if (objective.getValue().isEmpty()) {
                    it.remove();
                    released(OBJECTIVE_BYTES);
                }
            }
            teams.entrySet().removeIf(team -> team.getValue().frame >= frame && released(cost(team.getKey(), "")));
        }

        /** An objective or display packet is written to the client. */
        void expect() {
            expected++;
        }

        /** An objective or display packet written to the client is read; one written before it and not read clears. */
        private void readObjectives() {
            if (read + 1 < expected) {
                shown.clear();
                known.clear();
            }
            read = expected;
        }

        /** What each display slot shows is not known: scores are sent until their objective is created again. */
        void unshown() {
            shown.clear();
            known.clear();
            read = expected;
        }

        /** Nothing the stream sent is known: the next update of each score and team is sent. */
        void clear() {
            scores.clear();
            teams.clear();
            heldBytes = 0;
            sent = Long.MIN_VALUE;
        }

        /**
         * Whether the {@code length} bytes of {@code packet} from {@code offset}, read whole, are sent; {@code board} is
         * its objective or team, {@code holder} its score holder and {@code slot} its display slot, as {@link Walk}
         * reads them.
         */
        boolean sends(Change change, String board, String holder, int slot, byte[] packet, int offset, int length) {
            switch (change) {
                case OBJECTIVE -> readObjectives();
                case CREATED -> {
                    readObjectives();
                    shown.values().removeIf(board::equals);
                    if (!known.remove(board) && known.size() < MAX_KNOWN) known.add(board);
                }
                case DISPLAY -> {
                    readObjectives();
                    if (known.contains(board)) shown.put(slot, board);
                    else shown.remove(slot);
                }
                case REMOVED -> {
                    readObjectives();
                    shown.values().removeIf(board::equals);
                    known.remove(board);
                    Map<String, Held> removed = scores.remove(board);
                    if (removed != null) {
                        for (String score : removed.keySet()) released(cost(board, score));
                        released(OBJECTIVE_BYTES);
                    }
                }
                case SCORE -> {
                    if (offSidebar(board)) return false;
                    Map<String, Held> holders = scores.get(board);
                    if (holders == null) {
                        holders = new HashMap<>();
                        scores.put(board, holders);
                        heldBytes += OBJECTIVE_BYTES;
                    }
                    boolean held = held(holders, holder, cost(board, holder), packet, offset, length);
                    if (holders.isEmpty()) {
                        scores.remove(board);
                        released(OBJECTIVE_BYTES);
                    }
                    return !held;
                }
                case RESET -> {
                    if (board == null) {
                        scores.entrySet()
                                .removeIf(objective -> reset(objective.getValue(), objective.getKey(), holder));
                    } else {
                        Map<String, Held> holders = scores.get(board);
                        if (holders != null && reset(holders, board, holder)) scores.remove(board);
                    }
                }
                case TEAM_UPDATE -> {
                    return !held(teams, board, cost(board, ""), packet, offset, length);
                }
                case TEAM_RESET -> {
                    if (teams.remove(board) != null) released(cost(board, ""));
                }
            }
            return true;
        }

        /**
         * Whether a packet byte for byte this one went out for {@code key}; when this one differs from that held, it is
         * held in its place, within the bound.
         */
        private boolean held(Map<String, Held> held, String key, int cost, byte[] packet, int offset, int length) {
            long hash = hash(packet, offset, length);
            Held last = held.get(key);
            if (last != null && last.hash == hash && last.length == length) return last.frame <= sent;
            if (last != null) {
                held.put(key, new Held(hash, length, frame));
            } else if (heldBytes + cost <= MAX_HELD_BYTES) {
                held.put(key, new Held(hash, length, frame));
                heldBytes += cost;
            }
            return false;
        }

        /** Whether {@code objective} is shown in the list or below names and in no sidebar slot. */
        private boolean offSidebar(String objective) {
            if (read < expected) unshown();
            if (!known.contains(objective)) return false;
            boolean shownElsewhere = false;
            for (Map.Entry<Integer, String> slot : shown.entrySet()) {
                if (!slot.getValue().equals(objective)) continue;
                if (slot.getKey() == SIDEBAR || slot.getKey() >= TEAM_SIDEBARS) return false;
                shownElsewhere = true;
            }
            return shownElsewhere;
        }

        /** Removes {@code holder}'s score from {@code objective}'s; whether it emptied them, their cost released. */
        private boolean reset(Map<String, Held> holders, String objective, String holder) {
            if (holders.remove(holder) != null) released(cost(objective, holder));
            return holders.isEmpty() && released(OBJECTIVE_BYTES);
        }

        private boolean released(int cost) {
            heldBytes -= cost;
            return true;
        }

        private static int cost(String board, String holder) {
            return ENTRY_BYTES + 2 * (board.length() + holder.length());
        }

        /** The first 64 bits of the bytes' SHA-256. */
        private long hash(byte[] packet, int offset, int length) {
            if (digest == null) {
                try {
                    digest = MessageDigest.getInstance("SHA-256");
                } catch (GeneralSecurityException missing) {
                    throw new IllegalStateException(missing);
                }
            }
            digest.update(packet, offset, length);
            byte[] sum = digest.digest();
            long hash = 0;
            for (int i = 0; i < 8; i++) hash = hash << 8 | sum[i] & 0xFF;
            return hash;
        }
    }

    /**
     * A texture property's value cut to its skin's URL alone; null when it names no skin on Mojang's server. Values seen
     * before are answered from {@link #SKINS}.
     */
    static String texture(String encoded) {
        if (encoded.length() > 8192) return null;
        String known = SKINS.get(encoded);
        if (known != null) return known.isEmpty() ? null : known;
        String skin = readTexture(encoded);
        if (encoded.length() <= MAX_SKIN_KEY) {
            if (SKINS.size() >= MAX_SKINS) SKINS.clear();
            SKINS.put(encoded, skin == null ? NO_SKIN : skin);
        }
        return skin;
    }

    private static String readTexture(String encoded) {
        String url;
        try (JsonReader reader = new JsonReader(
                new StringReader(new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8)))) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) return null;
            url = json(reader, 0, 0, new int[1]);
            if (reader.peek() != JsonToken.END_DOCUMENT
                    || url == null
                    || !SKIN_URL.matcher(url).matches()) {
                return null;
            }
        } catch (IllegalArgumentException | IllegalStateException | IOException invalid) {
            return null;
        }
        String minimal = "{\"textures\":{\"SKIN\":{\"url\":\"" + url + "\"}}}";
        return Base64.getEncoder().encodeToString(minimal.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The skin URL at {@code textures.SKIN.url} under the value the reader is at; {@code path} is how far along that
     * path the value is, {@code depth} how deep in the document, {@code nodes} how many names were read.
     */
    private static String json(JsonReader reader, int path, int depth, int[] nodes) throws IOException {
        if (depth >= MAX_JSON_DEPTH) throw new IllegalStateException("texture JSON too deep");
        String url = null;
        switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                Set<String> names = new HashSet<>();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (!names.add(name)) throw new IllegalArgumentException("duplicate field " + name);
                    if (++nodes[0] > MAX_JSON_NODES) throw new IllegalStateException("texture JSON too large");
                    int next = path == 0 && name.equals("textures")
                            ? 1
                            : path == 1 && name.equals("SKIN") ? 2 : path == 2 && name.equals("url") ? 3 : -1;
                    String child = json(reader, next, depth + 1, nodes);
                    if (child != null) url = child;
                }
                reader.endObject();
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                while (reader.hasNext()) json(reader, -1, depth + 1, nodes);
                reader.endArray();
            }
            case STRING -> {
                String value = reader.nextString();
                if (path == 3) url = value;
            }
            case END_DOCUMENT -> throw new IllegalArgumentException("truncated texture JSON");
            default -> reader.skipValue();
        }
        return url;
    }
}
