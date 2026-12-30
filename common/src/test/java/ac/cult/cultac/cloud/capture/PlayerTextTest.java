package ac.cult.cultac.cloud.capture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.IdTable;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Packets written byte for byte as their protocol frames them, with the text a player wrote in them and without: what
 * {@link PlayerText} keeps of the first is, byte for byte, the second, every field the service reads left as it was.
 */
class PlayerTextTest {
    private static final int PROTOCOL = 777;
    private static final PlayerText text = PlayerText.of(PROTOCOL);
    private static final PlayerText.TeamNames TEAMS = new PlayerText.TeamNames();

    @Test
    void everyProtocolStripsWithItsOwnCodecs() {
        for (int protocol = 768; protocol <= 777; protocol++) {
            int open = id(protocol, true, "open_screen");
            byte[] titled = bytes(out -> {
                varInt(out, open);
                varInt(out, 1);
                varInt(out, 2);
                text(out, "Bob's chest");
            });
            byte[] kept = PlayerText.of(protocol).clientbound(open, titled, true, TEAMS);
            assertNotNull(kept, "codecs for " + protocol);
            assertEquals(titled.length - "Bob's chest".length(), kept.length, "title of " + protocol);
            assertTrue(id(protocol, false, "edit_book") >= 0);
        }
    }

    @Test
    void blockEntitiesLoseTheirDataInChunksAndUpdates() {
        int chunk = id(PROTOCOL, true, "level_chunk_with_light");
        byte[] sign = levelChunk(chunk, true);
        assertArrayEquals(levelChunk(chunk, false), strip(sign));
        byte[] bare = levelChunk(chunk, false);
        assertSame(bare, strip(bare));
        assertNull(strip(Arrays.copyOf(sign, sign.length - 1)));

        int update = id(PROTOCOL, true, "block_entity_data");
        Consumer<ByteArrayOutputStream> head = out -> {
            varInt(out, update);
            for (int i = 0; i < 8; i++) out.write(i);
            varInt(out, 7);
        };
        byte[] written = bytes(out -> {
            head.accept(out);
            out.write(10);
            out.write(9);
            name(out, "messages");
            out.write(8);
            int32(out, 1);
            name(out, "Bob");
            out.write(0);
        });
        assertArrayEquals(
                bytes(out -> {
                    head.accept(out);
                    out.write(0);
                }),
                strip(written));
    }

    @Test
    void chunksOnEveryFramingLoseTheirBlockEntitiesData() {
        for (int protocol : new int[] {768, 769, 770, 776, 777}) {
            int chunk = id(protocol, true, "level_chunk_with_light");
            PlayerText text = PlayerText.of(protocol);
            byte[] sign = levelChunk(protocol, chunk, true);
            assertArrayEquals(
                    levelChunk(protocol, chunk, false),
                    text.clientbound(chunk, sign, true, TEAMS),
                    "chunk " + protocol);
            byte[] bare = levelChunk(protocol, chunk, false);
            assertSame(bare, text.clientbound(chunk, bare, true, TEAMS), "bare chunk " + protocol);
            assertNull(
                    text.clientbound(chunk, Arrays.copyOf(sign, sign.length - 1), true, TEAMS),
                    "cut chunk " + protocol);
        }
    }

    @Test
    void writingAClientSendsIsNeverSent() {
        for (String writing : List.of("sign_update", "edit_book", "rename_item")) {
            byte[] packet = {(byte) id(PROTOCOL, false, writing), 1, 2, 3};
            assertNull(text.serverbound(id(PROTOCOL, false, writing), packet, true), writing);
        }
    }

    @Test
    void privatePacketsAreNeverSentInEitherDirection() {
        ProtocolData data = ProtocolData.load(ProtocolVersion.of(PROTOCOL));
        IdTable serverbound = data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND);
        IdTable clientbound = data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND);
        for (String name : List.of("chat", "chat_command", "chat_command_signed", "custom_payload", "sign_update")) {
            assertTrue(serverbound.id("minecraft:" + name) >= 0, name);
        }
        for (String name : List.of("player_chat", "system_chat", "custom_payload", "command_suggestions")) {
            assertTrue(clientbound.id("minecraft:" + name) >= 0, name);
        }
        for (String name : PlayerText.PRIVATE_SERVERBOUND) {
            int id = serverbound.id("minecraft:" + name);
            if (id >= 0) assertNull(text.serverbound(id, new byte[] {(byte) id, 1, 2, 3}, true), name);
        }
        for (String name : PlayerText.WITHHELD_CLIENTBOUND) {
            int id = clientbound.id("minecraft:" + name);
            if (id >= 0) assertNull(text.clientbound(id, new byte[] {(byte) id, 1, 2, 3}, true, TEAMS), name);
        }
    }

    @Test
    void untouchedPacketsKeepTheirArrayAndUnreadableOnesAreDropped() {
        byte[] plain = slot(false);
        assertSame(plain, strip(plain));
        byte[] movement = {(byte) id(PROTOCOL, true, "move_entity_pos"), 1, 2, 3, 4, 5, 6, 7, 1};
        assertSame(movement, strip(movement));

        byte[] written = slot(true);
        long unreadable = PlayerText.unreadable.sum();
        assertNull(strip(Arrays.copyOf(written, written.length - 1)));
        assertNull(strip(Arrays.copyOf(written, written.length + 1)));
        assertEquals(unreadable + 2, PlayerText.unreadable.sum());
    }

    @Test
    void readerReusesWalkAndEditsCleanlyAcrossPackets() {
        PlayerText.Reader reader = new PlayerText.Reader();
        int slotId = id(PROTOCOL, true, "container_set_slot");
        byte[] written = slot(true);
        byte[] expectedStripped = slot(false);
        byte[] plain = slot(false);

        assertArrayEquals(expectedStripped, text.clientbound(slotId, written, true, TEAMS, reader));
        // Clean packet after a stripped packet keeps its original array reference.
        assertSame(plain, text.clientbound(slotId, plain, true, TEAMS, reader));
        // Unreadable packet after partial cuts resets cleanly for the next packet.
        assertNull(text.clientbound(slotId, Arrays.copyOf(written, written.length - 1), true, TEAMS, reader));
        assertArrayEquals(expectedStripped, text.clientbound(slotId, written, true, TEAMS, reader));
        assertSame(plain, text.clientbound(slotId, plain, true, TEAMS, reader));
    }

    @Test
    void aCodecClassThatCannotLoadFailsOpenLikeAMissingCodec() {
        PlayerText broken = PlayerText.load(PROTOCOL, version -> {
            throw new NoClassDefFoundError("codec");
        });
        int open = id(PROTOCOL, true, "open_screen");
        byte[] titled = {(byte) open, 1, 2, 8, 0, 1, 'B'};
        assertNull(broken.clientbound(open, titled, true, TEAMS));
        assertSame(titled, broken.clientbound(open, titled, false, TEAMS));
        long withheld = PlayerText.withheld.sum();
        for (String name : PlayerText.SCOREBOARD) {
            int id = id(PROTOCOL, true, name);
            assertNull(broken.clientbound(id, new byte[] {(byte) id, 0}, false, TEAMS), name);
            assertFalse(broken.unstripped(true, id), name);
        }
        assertEquals(withheld + PlayerText.SCOREBOARD.size(), PlayerText.withheld.sum());
    }

    @Test
    void anUnreadablePacketIsNeverSent() {
        byte[] written = slot(true);
        int slot = id(PROTOCOL, true, "container_set_slot");
        assertNull(text.clientbound(slot, Arrays.copyOf(written, written.length - 1), false, TEAMS));
    }

    @Test
    void withoutPacketIdsNothingIsSent() {
        PlayerText unknown = PlayerText.of(999);
        assertNotSame(unknown, PlayerText.of(999));
        assertNull(unknown.clientbound(1, new byte[] {1, 0}, false, TEAMS));
        assertNull(unknown.serverbound(1, new byte[] {1, 0}, false));
        assertTrue(PlayerText.strips());
    }

    @Test
    void everyPacketIsClassifiedOnce() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            ProtocolData data = ProtocolData.load(version);
            assertClassifiedOnce(
                    version + " clientbound ",
                    data.packets(ConnectionPhase.PLAY, PacketDirection.CLIENTBOUND),
                    List.of(PlayerText.CLIENTBOUND, PlayerText.TEXT_FREE_CLIENTBOUND, PlayerText.WITHHELD_CLIENTBOUND));
            assertClassifiedOnce(
                    version + " serverbound ",
                    data.packets(ConnectionPhase.PLAY, PacketDirection.SERVERBOUND),
                    List.of(PlayerText.SERVERBOUND, PlayerText.TEXT_FREE_SERVERBOUND, PlayerText.PRIVATE_SERVERBOUND));
        }
    }

    private static void assertClassifiedOnce(String where, IdTable packets, List<Set<String>> kinds) {
        for (int id = 0; id < packets.size(); id++) {
            String name = packets.name(id).substring("minecraft:".length());
            assertEquals(1, kinds.stream().filter(kind -> kind.contains(name)).count(), where + name);
        }
    }

    @Test
    void aPacketNotKnownHereIsNeverSent() {
        PlayerText text = new PlayerText(
                PROTOCOL, null, name -> name.equals("move_entity_pos") ? 3 : -1, name -> name.equals("swing") ? 3 : -1);
        byte[] moved = {3, 0};
        assertSame(moved, text.clientbound(3, moved, true, TEAMS));
        assertNull(text.clientbound(4, new byte[] {4, 0}, true, TEAMS));
        assertNull(text.clientbound(300, new byte[] {0}, true, TEAMS));
        byte[] swung = {3, 0};
        assertSame(swung, text.serverbound(3, swung, true));
        assertNull(text.serverbound(4, new byte[] {4, 0}, true));
        assertNull(text.serverbound(300, new byte[] {0}, true));
    }

    @Test
    void cookiesTransfersTitlesAndTradesAreNeverSent() {
        for (int protocol = 768; protocol <= 777; protocol++) {
            for (String name : List.of(
                    "store_cookie",
                    "transfer",
                    "tag_query",
                    "map_item_data",
                    "merchant_offers",
                    "set_title_text",
                    "set_subtitle_text",
                    "set_action_bar_text")) {
                int id = id(protocol, true, name);
                assertTrue(id >= 0, protocol + " " + name);
                assertNull(
                        PlayerText.of(protocol).clientbound(id, new byte[] {(byte) id, 0}, true, TEAMS),
                        protocol + " " + name);
            }
        }
    }

    /** What the service selects by default: none of it is withheld. */
    @Test
    void theDefaultSelectionIsNeverWithheld() {
        for (String name : List.of(
                "level_chunk_with_light",
                "forget_level_chunk",
                "block_update",
                "section_blocks_update",
                "add_entity",
                "remove_entities",
                "move_entity_pos",
                "move_entity_pos_rot",
                "move_entity_rot",
                "move_minecart_along_track",
                "entity_position_sync",
                "teleport_entity",
                "rotate_head",
                "set_entity_motion",
                "set_entity_data",
                "set_equipment",
                "set_entity_link",
                "set_passengers",
                "entity_event",
                "animate",
                "swing_animation",
                "hurt_animation",
                "damage_event",
                "take_item_entity",
                "update_attributes",
                "update_mob_effect",
                "remove_mob_effect",
                "projectile_power",
                "player_info_update",
                "player_info_remove",
                "ping",
                "keep_alive",
                "set_health",
                "explode",
                "sound",
                "sound_entity",
                "player_position",
                "player_rotation",
                "player_look_at",
                "open_screen",
                "horse_screen_open",
                "mount_screen_open",
                "open_book",
                "open_sign_editor",
                "container_close",
                "cooldown",
                "game_event",
                "set_player_team",
                "bundle_delimiter",
                "block_changed_ack",
                "ticking_state",
                "set_held_slot",
                "container_set_slot",
                "container_set_content",
                "set_player_inventory",
                "set_cursor_item",
                "show_dialog",
                "clear_dialog",
                "resource_pack_push",
                "resource_pack_pop",
                "player_combat_kill",
                "block_destruction",
                "level_event",
                "login",
                "respawn")) {
            assertTrue(PlayerText.CLIENTBOUND.contains(name) || PlayerText.TEXT_FREE_CLIENTBOUND.contains(name), name);
        }
    }

    /** Tab names and team display names go empty; who is listed, their latency, team affixes and players stay. */
    @Test
    void tabNamesAndTeamDisplayNamesGoEmptyAndAffixesAndMembershipStay() {
        int info = id(PROTOCOL, true, "player_info_update");
        Function<String, byte[]> entry = name -> bytes(out -> {
            varInt(out, info);
            out.write(0x01 | 0x08 | 0x10 | 0x20);
            varInt(out, 1);
            int64(out, 7);
            int64(out, 8);
            string(out, "Bob");
            varInt(out, 0);
            out.write(1);
            varInt(out, 42);
            out.write(1);
            text(out, name);
        });
        assertArrayEquals(entry.apply(""), strip(entry.apply("[Owner] Bob")));

        for (int protocol : new int[] {768, 770, 776, 777}) {
            int team = id(protocol, true, "set_player_team");
            Function<Boolean, byte[]> added = written -> bytes(out -> {
                varInt(out, team);
                string(out, written ? "red" : TEAMS.of("red"));
                out.write(0);
                if (protocol >= 776) {
                    text(out, written ? "Red Team" : "");
                    styled(out, "[R] ", "red");
                    text(out, " §l!");
                    varInt(out, 0);
                    varInt(out, 1);
                    out.write(1);
                    varInt(out, 12);
                    out.write(3);
                } else {
                    text(out, written ? "Red Team" : "");
                    out.write(3);
                    if (protocol >= 770) {
                        varInt(out, 0);
                        varInt(out, 1);
                    } else {
                        string(out, "always");
                        string(out, "never");
                    }
                    varInt(out, 12);
                    styled(out, "[R] ", "red");
                    text(out, " §l!");
                }
                varInt(out, 3);
                string(out, "Bob");
                string(out, "[Owner] Bob");
                string(out, "Alex");
            });
            assertArrayEquals(
                    added.apply(false),
                    PlayerText.of(protocol).clientbound(team, added.apply(true), true, TEAMS),
                    "team " + protocol);
            Function<String, byte[]> joined = name -> bytes(out -> {
                varInt(out, team);
                string(out, name);
                out.write(3);
                varInt(out, 1);
                string(out, "Steve");
            });
            assertArrayEquals(
                    joined.apply(TEAMS.of("red")),
                    PlayerText.of(protocol).clientbound(team, joined.apply("red"), true, TEAMS),
                    "join " + protocol);
        }
    }

    @Test
    void aTeamsEncodedNameIsItsNameAsTheProtocolWritesIt() {
        PlayerText.TeamNames teams = new PlayerText.TeamNames();
        Random random = new Random(5);
        for (int i = 0; i < 2000; i++) {
            char[] team = new char[random.nextInt(40)];
            for (int c = 0; c < team.length; c++) team[c] = (char) (i % 3 == 0 ? random.nextInt(0x3000) : 'a' + c);
            String name = new String(team);
            ByteBuf written = Unpooled.buffer();
            Wire.writeString(written, teams.of(name), Wire.MAX_STRING_LENGTH);
            assertArrayEquals(ByteBufUtil.getBytes(written), teams.encoded(name), name);
        }
    }

    /**
     * A team goes by a name of the stream's own and keeps every entry, whatever it names: a player, an entity's UUID or
     * a score holder such as a sidebar line.
     */
    @Test
    void teamsKeepEveryEntryUnderAnOpaqueName() {
        String uuid = "0f14d0ab-9605-4a62-a9e4-5ed26688389b";
        List<String> written = List.of("Steve", ".Alex", uuid, "Some NPC", "§6Coins: 12", "§a§r");
        PlayerText.TeamNames other = new PlayerText.TeamNames();
        for (ProtocolVersion version : ProtocolVersion.values()) {
            int protocol = version.protocol();
            int team = id(protocol, true, "set_player_team");
            String name = TEAMS.of("audit");
            assertEquals(16, name.length());
            assertNotEquals(name, other.of("audit"), "another stream names it apart");
            assertArrayEquals(
                    created(protocol, team, name, written),
                    PlayerText.of(protocol).clientbound(team, created(protocol, team, "audit", written), true, TEAMS),
                    "create " + protocol);
            for (int mode : new int[] {3, 4}) {
                assertArrayEquals(
                        members(team, name, mode, written),
                        PlayerText.of(protocol).clientbound(team, members(team, "audit", mode, written), true, TEAMS),
                        "mode " + mode + " " + protocol);
            }
            byte[] removed = bytes(out -> {
                varInt(out, team);
                string(out, "audit");
                out.write(1);
            });
            assertArrayEquals(
                    bytes(out -> {
                        varInt(out, team);
                        string(out, name);
                        out.write(1);
                    }),
                    PlayerText.of(protocol).clientbound(team, removed, true, TEAMS));
            byte[] unknown = bytes(out -> {
                varInt(out, team);
                string(out, "audit");
                out.write(5);
            });
            assertNull(PlayerText.of(protocol).clientbound(team, unknown, true, TEAMS), "mode 5 " + protocol);
        }
    }

    /** A sidebar line's holder stays in its team whether the team takes it before or after its score is set. */
    @Test
    void aTeamKeepsAScoreHolderBeforeAndAfterItsScore() {
        for (boolean joinFirst : new boolean[] {true, false}) {
            PlayerText.TeamNames teams = new PlayerText.TeamNames();
            int team = id(PROTOCOL, true, "set_player_team");
            int setScore = id(PROTOCOL, true, "set_score");
            List<String> holders = List.of("§a§r", "§b§r");
            byte[] join = members(team, "line1", 3, holders);
            byte[] score = score(setScore, "§a§r", "sidebar", 15, false, -1);
            byte[] first = text.clientbound(joinFirst ? team : setScore, joinFirst ? join : score, true, teams);
            byte[] second = text.clientbound(joinFirst ? setScore : team, joinFirst ? score : join, true, teams);
            assertNotNull(joinFirst ? second : first, "score, join first " + joinFirst);
            assertArrayEquals(
                    members(team, teams.of("line1"), 3, holders),
                    joinFirst ? first : second,
                    "join first " + joinFirst);
            assertArrayEquals(
                    created(PROTOCOL, team, teams.of("line2"), holders),
                    text.clientbound(team, created(PROTOCOL, team, "line2", holders), true, teams));
        }
    }

    /**
     * Each scoreboard packet walks as every protocol frames it: objective names go by the stream's names for them, an
     * empty one as it came, and display names, render types, number formats, holders and values stay byte for byte.
     */
    @Test
    void scoreboardsKeepTheirTextUnderTheStreamsObjectiveNames() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            int protocol = version.protocol();
            String where = " " + protocol;
            PlayerText text = PlayerText.of(protocol);
            PlayerText.TeamNames teams = new PlayerText.TeamNames();
            int objective = id(protocol, true, "set_objective");
            int display = id(protocol, true, "set_display_objective");
            int setScore = id(protocol, true, "set_score");
            int reset = id(protocol, true, "reset_score");
            String name = teams.of("sidebar");

            for (int format = -1; format <= 2; format++) {
                for (int method : new int[] {0, 2}) {
                    assertArrayEquals(
                            objective(objective, name, method, format),
                            text.clientbound(objective, objective(objective, "sidebar", method, format), true, teams),
                            "objective " + method + " format " + format + where);
                }
            }
            for (int slot : new int[] {1, 2, 18, 200}) {
                assertArrayEquals(
                        display(display, slot, name),
                        text.clientbound(display, display(display, slot, "sidebar"), true, teams),
                        "display " + slot + where);
            }
            byte[] cleared = display(display, 1, "");
            assertSame(cleared, text.clientbound(display, cleared, true, teams), "cleared" + where);
            for (int format = -1; format <= 2; format++) {
                for (boolean shown : new boolean[] {false, true}) {
                    int value = format * 2 + (shown ? 1 : 0);
                    assertArrayEquals(
                            score(setScore, "§a§r", name, value, shown, format),
                            text.clientbound(
                                    setScore, score(setScore, "§a§r", "sidebar", value, shown, format), true, teams),
                            "score " + format + " " + shown + where);
                }
            }
            assertArrayEquals(
                    reset(reset, "§a§r", name),
                    text.clientbound(reset, reset(reset, "§a§r", "sidebar"), true, teams),
                    "reset" + where);
            byte[] resetAll = reset(reset, "§a§r", null);
            assertSame(resetAll, text.clientbound(reset, resetAll, true, teams), "reset every objective" + where);
            for (int method : new int[] {1, 3}) {
                assertArrayEquals(
                        objective(objective, name, method, -1),
                        text.clientbound(objective, objective(objective, "sidebar", method, -1), true, teams),
                        "objective " + method + where);
            }

            long unreadable = PlayerText.unreadable.sum();
            long unsent = PlayerText.unsent.sum();
            int[] ids = {objective, display, setScore, reset};
            List<byte[]> packets = List.of(
                    objective(objective, "sidebar", 0, 2),
                    display(display, 1, "sidebar"),
                    score(setScore, "§a§r", "sidebar", 1, true, 2),
                    reset(reset, "§a§r", "sidebar"));
            for (int i = 0; i < ids.length; i++) {
                byte[] packet = packets.get(i);
                assertNull(text.clientbound(ids[i], Arrays.copyOf(packet, packet.length - 1), true, teams), where);
                assertNull(text.clientbound(ids[i], Arrays.copyOf(packet, packet.length + 1), true, teams), where);
            }
            byte[] unknownFormat = score(setScore, "§a§r", "sidebar", 1, false, 0);
            unknownFormat[unknownFormat.length - 1] = 3;
            assertNull(text.clientbound(setScore, unknownFormat, true, teams), "unknown number format" + where);
            assertEquals(unreadable + 9, PlayerText.unreadable.sum(), where);
            assertEquals(unsent, PlayerText.unsent.sum(), where);
        }
    }

    /**
     * A score the stream sent goes out again only once it changes, or once a reset, the objective's removal or a loss
     * of what the stream sent leaves the service's copy unknown, and goes out each time until the frame that carried it
     * has gone out; one not sent is counted apart from unreadable packets.
     */
    @Test
    void aScoreTheStreamSentIsNotSentAgainUnchanged() {
        PlayerText.TeamNames teams = new PlayerText.TeamNames();
        teams.scoreboard.sent(0);
        int setScore = id(PROTOCOL, true, "set_score");
        int reset = id(PROTOCOL, true, "reset_score");
        int objective = id(PROTOCOL, true, "set_objective");
        byte[] line = score(setScore, "§a§r", "sidebar", 3, true, 1);
        long unreadable = PlayerText.unreadable.sum();
        long unsent = PlayerText.unsent.sum();

        assertNotNull(text.clientbound(setScore, line, true, teams));
        assertNull(text.clientbound(setScore, line.clone(), true, teams));
        assertEquals(unsent + 1, PlayerText.unsent.sum());
        assertEquals(unreadable, PlayerText.unreadable.sum());
        assertNotNull(text.clientbound(setScore, score(setScore, "§b§r", "sidebar", 3, true, 1), true, teams));
        assertNotNull(text.clientbound(setScore, score(setScore, "§a§r", "other", 3, true, 1), true, teams));
        assertNotNull(text.clientbound(setScore, score(setScore, "§a§r", "sidebar", 3, true, 2), true, teams));
        assertNotNull(text.clientbound(setScore, line, true, teams));
        assertNull(text.clientbound(setScore, line, true, teams));

        assertNotNull(text.clientbound(reset, reset(reset, "§a§r", "sidebar"), true, teams));
        assertNotNull(text.clientbound(setScore, line, true, teams));
        assertNotNull(text.clientbound(reset, reset(reset, "§a§r", null), true, teams));
        assertNotNull(text.clientbound(setScore, line, true, teams));
        assertNull(text.clientbound(setScore, line, true, teams));
        assertNotNull(text.clientbound(objective, objective(objective, "sidebar", 1, -1), true, teams));
        assertNotNull(text.clientbound(setScore, line, true, teams));
        teams.scoreboard.lost(0);
        assertNotNull(text.clientbound(setScore, line, true, teams));
        assertNotNull(text.clientbound(setScore, line, true, new PlayerText.TeamNames()));
        assertNull(text.clientbound(setScore, line, true, teams));

        teams.scoreboard.tapping(1);
        byte[] next = score(setScore, "§a§r", "sidebar", 5, true, 1);
        assertNotNull(text.clientbound(setScore, next, true, teams));
        assertNotNull(text.clientbound(setScore, next, true, teams), "its frame not yet sent");
        teams.scoreboard.tapping(2);
        assertNotNull(text.clientbound(setScore, next, true, teams), "its frame not yet sent");
        teams.scoreboard.sent(1);
        assertNull(text.clientbound(setScore, next, true, teams));
        teams.scoreboard.lost(1);
        assertNotNull(text.clientbound(setScore, next, true, teams), "its frame lost");
        assertEquals(unsent + 5, PlayerText.unsent.sum());
        assertEquals(unreadable, PlayerText.unreadable.sum());
    }

    /**
     * Scores of an objective shown in the list or below names and in no sidebar slot are not sent; those of one shown
     * nowhere, in the sidebar or in a team's sidebar are, and a cleared slot or removed objective shows nothing.
     */
    @Test
    void scoresOfAnObjectiveShownOnlyInTheListOrBelowNamesAreNotSent() {
        PlayerText.TeamNames teams = new PlayerText.TeamNames();
        teams.scoreboard.sent(0);
        int objective = id(PROTOCOL, true, "set_objective");
        int display = id(PROTOCOL, true, "set_display_objective");
        int setScore = id(PROTOCOL, true, "set_score");
        int reset = id(PROTOCOL, true, "reset_score");

        assertNotNull(text.clientbound(objective, objective(objective, "health", 0, -1), true, teams));
        assertNotNull(text.clientbound(setScore, score(setScore, "Steve", "health", 1, false, -1), true, teams));
        for (int slot : new int[] {2, 0}) {
            assertNotNull(text.clientbound(display, display(display, slot, "health"), true, teams));
            byte[] health = score(setScore, "Steve", "health", 20 - slot, false, -1);
            assertNull(text.clientbound(setScore, health, true, teams), "slot " + slot);
            assertNotNull(text.clientbound(reset, reset(reset, "Steve", "health"), true, teams), "slot " + slot);
        }
        assertNotNull(text.clientbound(display, display(display, 1, "health"), true, teams));
        assertNotNull(text.clientbound(setScore, score(setScore, "Steve", "health", 20, false, -1), true, teams));
        assertNotNull(text.clientbound(display, display(display, 1, ""), true, teams));
        assertNull(text.clientbound(setScore, score(setScore, "Steve", "health", 19, false, -1), true, teams));
        assertNotNull(text.clientbound(display, display(display, 5, "health"), true, teams));
        assertNotNull(text.clientbound(setScore, score(setScore, "Steve", "health", 18, false, -1), true, teams));

        assertNotNull(text.clientbound(objective, objective(objective, "health", 1, -1), true, teams));
        assertNotNull(text.clientbound(setScore, score(setScore, "Steve", "health", 17, false, -1), true, teams));
    }

    /**
     * The scores a stream holds come to at most {@link PlayerText.Scoreboard#MAX_HELD_BYTES}, each charged
     * {@link PlayerText.Scoreboard#ENTRY_BYTES} and its names whatever its packet's size, and their objective
     * {@link PlayerText.Scoreboard#OBJECTIVE_BYTES}; one past it is sent each time.
     */
    @Test
    void theScoresAStreamHoldsAreBounded() {
        int setScore = id(PROTOCOL, true, "set_score");
        String wide = "x".repeat(4_000);
        for (int holderChars : new int[] {8, 30_000}) {
            PlayerText.TeamNames teams = new PlayerText.TeamNames();
            teams.scoreboard.sent(0);
            int fits = (PlayerText.Scoreboard.MAX_HELD_BYTES - PlayerText.Scoreboard.OBJECTIVE_BYTES)
                    / (PlayerText.Scoreboard.ENTRY_BYTES + 2 * (16 + holderChars));
            byte[] first = null;
            for (int i = 0; i <= fits; i++) {
                String holder = "x".repeat(holderChars - String.valueOf(i).length()) + i;
                byte[] line = bytes(out -> {
                    varInt(out, setScore);
                    string(out, holder);
                    string(out, "sidebar");
                    varInt(out, 1);
                    out.write(1);
                    text(out, wide);
                    out.write(0);
                });
                if (first == null) first = line;
                String where = holderChars + " " + i;
                assertNotNull(text.clientbound(setScore, line, true, teams), "first " + where);
                if (i < fits) assertNull(text.clientbound(setScore, line, true, teams), "held " + where);
                else assertNotNull(text.clientbound(setScore, line, true, teams), "past the bound " + where);
            }
            assertNull(text.clientbound(setScore, first, true, teams), "still held " + holderChars);
        }
    }

    /** Each objective with scores held is charged until a reset naming it takes its last score. */
    @Test
    void anObjectiveIsChargedWhileItHoldsScores() {
        int setScore = id(PROTOCOL, true, "set_score");
        int reset = id(PROTOCOL, true, "reset_score");
        PlayerText.TeamNames teams = new PlayerText.TeamNames();
        teams.scoreboard.sent(0);
        int fits = PlayerText.Scoreboard.MAX_HELD_BYTES
                / (PlayerText.Scoreboard.OBJECTIVE_BYTES + PlayerText.Scoreboard.ENTRY_BYTES + 2 * (16 + 5));
        for (int i = 0; i < fits; i++) {
            byte[] line = score(setScore, "Steve", "o" + i, 1, false, -1);
            assertNotNull(text.clientbound(setScore, line, true, teams), "first " + i);
            assertNull(text.clientbound(setScore, line, true, teams), "held " + i);
        }
        byte[] past = score(setScore, "Steve", "past", 1, false, -1);
        assertNotNull(text.clientbound(setScore, past, true, teams));
        assertNotNull(text.clientbound(setScore, past, true, teams), "past the bound");

        assertNotNull(text.clientbound(reset, reset(reset, "Steve", "o0"), true, teams));
        assertNotNull(text.clientbound(setScore, past, true, teams));
        assertNull(text.clientbound(setScore, past, true, teams), "held once o0 is gone");
    }

    /**
     * A team update byte for byte the last the stream sent for that team, once renamed and its display name sent empty,
     * is not sent; a create or a removal of the team, or a loss of what the stream sent, sends the next.
     */
    @Test
    void anUnchangedTeamUpdateIsNotSentAgain() {
        for (int protocol : new int[] {768, 770, 776, 777, 778}) {
            String where = " " + protocol;
            PlayerText text = PlayerText.of(protocol);
            PlayerText.TeamNames teams = new PlayerText.TeamNames();
            teams.scoreboard.sent(0);
            int team = id(protocol, true, "set_player_team");
            String name = teams.of("red");
            byte[] update = updated(protocol, team, "red", "Red Team", "[R] ");

            assertArrayEquals(
                    updated(protocol, team, name, "", "[R] "), text.clientbound(team, update, true, teams), where);
            assertNull(text.clientbound(team, update, true, teams), "same" + where);
            assertNull(
                    text.clientbound(team, updated(protocol, team, "red", "Blue Team", "[R] "), true, teams),
                    "display name alone" + where);
            assertNotNull(text.clientbound(team, updated(protocol, team, "blue", "Red Team", "[R] "), true, teams));
            assertNotNull(text.clientbound(team, updated(protocol, team, "red", "Red Team", "[RR] "), true, teams));
            assertNotNull(text.clientbound(team, update, true, teams), "back" + where);
            assertNull(text.clientbound(team, update, true, teams));
            assertNotNull(text.clientbound(team, created(protocol, team, "red", List.of("Steve")), true, teams));
            assertNotNull(text.clientbound(team, update, true, teams), "after create" + where);
            assertNotNull(text.clientbound(team, members(team, "red", 3, List.of("Alex")), true, teams));
            assertNull(text.clientbound(team, update, true, teams), "after join" + where);
            byte[] removed = bytes(out -> {
                varInt(out, team);
                string(out, "red");
                out.write(1);
            });
            assertNotNull(text.clientbound(team, removed, true, teams));
            assertNotNull(text.clientbound(team, update, true, teams), "after removal" + where);
            assertNull(text.clientbound(team, update, true, teams), "held" + where);
            teams.scoreboard.lost(0);
            assertNotNull(text.clientbound(team, update, true, teams), "after loss" + where);
            assertNotNull(text.clientbound(team, update, true, new PlayerText.TeamNames()), "other stream" + where);
        }
    }

    /** A team update (mode 2) with {@code display} as its display name and {@code prefix} in red. */
    private static byte[] updated(int protocol, int team, String name, String display, String prefix) {
        return bytes(out -> {
            varInt(out, team);
            string(out, name);
            out.write(2);
            if (protocol >= 776) {
                text(out, display);
                styled(out, prefix, "red");
                text(out, " §l!");
                varInt(out, 0);
                varInt(out, 1);
                out.write(1);
                varInt(out, 12);
                out.write(3);
            } else {
                text(out, display);
                out.write(3);
                if (protocol >= 770) {
                    varInt(out, 0);
                    varInt(out, 1);
                } else {
                    string(out, "always");
                    string(out, "never");
                }
                varInt(out, 12);
                styled(out, prefix, "red");
                text(out, " §l!");
            }
        });
    }

    /** A {@code set_objective} with a styled display name, integer scores and number format {@code format}. */
    private static byte[] objective(int id, String name, int method, int format) {
        return bytes(out -> {
            varInt(out, id);
            string(out, name);
            out.write(method);
            if (method == 0 || method == 2) {
                styled(out, "§6§lBob's Server", "gold");
                varInt(out, 0);
                numberFormat(out, format);
            }
        });
    }

    private static byte[] display(int id, int slot, String objective) {
        return bytes(out -> {
            varInt(out, id);
            varInt(out, slot);
            string(out, objective);
        });
    }

    /** A {@code set_score}, with a styled display when {@code shown}, and number format {@code format}. */
    private static byte[] score(int id, String holder, String objective, int value, boolean shown, int format) {
        return bytes(out -> {
            varInt(out, id);
            string(out, holder);
            string(out, objective);
            varInt(out, value);
            out.write(shown ? 1 : 0);
            if (shown) styled(out, "Bob's coins", "aqua");
            numberFormat(out, format);
        });
    }

    /** A {@code reset_score}, of every objective when {@code objective} is null. */
    private static byte[] reset(int id, String holder, String objective) {
        return bytes(out -> {
            varInt(out, id);
            string(out, holder);
            out.write(objective == null ? 0 : 1);
            if (objective != null) string(out, objective);
        });
    }

    /** A number format: blank (0), styled (1) in yellow, fixed (2) as a text; absent for -1. */
    private static void numberFormat(ByteArrayOutputStream out, int format) {
        out.write(format < 0 ? 0 : 1);
        if (format < 0) return;
        varInt(out, format);
        if (format == 1) {
            out.write(10);
            out.write(8);
            name(out, "color");
            name(out, "yellow");
            out.write(0);
        } else if (format == 2) {
            styled(out, "§c✦ Bob's", "gold");
        }
    }

    /** A team created with no options set and {@code members}. */
    private static byte[] created(int protocol, int team, String name, List<String> members) {
        return bytes(out -> {
            varInt(out, team);
            string(out, name);
            out.write(0);
            if (protocol >= 776) {
                text(out, "");
                text(out, "");
                text(out, "");
                varInt(out, 0);
                varInt(out, 0);
                out.write(0);
                out.write(0);
            } else {
                text(out, "");
                out.write(0);
                if (protocol >= 770) {
                    varInt(out, 0);
                    varInt(out, 0);
                } else {
                    string(out, "always");
                    string(out, "always");
                }
                varInt(out, 21);
                text(out, "");
                text(out, "");
            }
            varInt(out, members.size());
            for (String member : members) string(out, member);
        });
    }

    /** Members added to (mode 3) or taken from (mode 4) a team. */
    private static byte[] members(int team, String name, int mode, List<String> members) {
        return bytes(out -> {
            varInt(out, team);
            string(out, name);
            out.write(mode);
            varInt(out, members.size());
            for (String member : members) string(out, member);
        });
    }

    /** A particle effect showing a named item: the item keeps its count and loses its name, in each framing. */
    @Test
    void anItemParticleLosesItsNameInEveryFraming() {
        for (int protocol : new int[] {768, 769, 776, 777}) {
            int particles = id(protocol, true, "level_particles");
            int itemParticle = registry(protocol, "minecraft:particle_type", "minecraft:item");
            int customName = component(protocol, "custom_name");
            int damage = component(protocol, "damage");
            boolean templates = protocol >= 775;
            Consumer<ByteArrayOutputStream> fields = out -> {
                out.write(1);
                if (protocol >= 769) out.write(0);
                for (int i = 0; i < 3; i++) int64(out, Double.doubleToLongBits(i + 0.5));
                for (int i = 0; i < 3; i++) int32(out, Float.floatToIntBits(0.25f));
                if (protocol >= 777) {
                    for (int i = 0; i < 3; i++) int32(out, Float.floatToIntBits(0.1f));
                    varInt(out, 8);
                    varInt(out, 0);
                } else {
                    int32(out, Float.floatToIntBits(0.1f));
                    int32(out, 8);
                }
            };
            Function<Boolean, byte[]> effect = written -> bytes(out -> {
                varInt(out, particles);
                if (protocol < 777) fields.accept(out);
                varInt(out, itemParticle);
                if (!templates) varInt(out, 1);
                varInt(out, 900);
                if (templates) varInt(out, 1);
                varInt(out, written ? 2 : 1);
                varInt(out, 0);
                varInt(out, damage);
                varInt(out, 4);
                if (written) {
                    varInt(out, customName);
                    text(out, "Bob's blade");
                }
                if (protocol >= 777) fields.accept(out);
            });
            assertArrayEquals(
                    effect.apply(false),
                    PlayerText.of(protocol).clientbound(particles, effect.apply(true), true, TEAMS),
                    "particles on " + protocol);
        }
    }

    /** A trim whose material overrides eight thousand armour assets is not sent; one overriding two is. */
    @Test
    void aTrimWithThousandsOfOverridesIsNotSent() {
        for (ProtocolVersion version : ProtocolVersion.values()) {
            int protocol = version.protocol();
            // 26.3 trim materials carry no overrides.
            if (version.atLeast(ProtocolVersion.V26_3)) continue;
            int creative = id(protocol, false, "set_creative_mode_slot");
            int trim = component(protocol, "trim");
            Function<Integer, byte[]> slot = overrides -> bytes(out -> {
                byte[] data = trim(protocol, overrides);
                varInt(out, creative);
                int16(out, 36);
                varInt(out, 1);
                varInt(out, 900);
                varInt(out, 1);
                varInt(out, 0);
                varInt(out, trim);
                if (protocol >= 770) varInt(out, data.length);
                out.writeBytes(data);
            });
            assertNotNull(PlayerText.of(protocol).serverbound(creative, slot.apply(2), true), "2 in " + protocol);
            assertNull(PlayerText.of(protocol).serverbound(creative, slot.apply(8192), true), "8192 in " + protocol);
        }
    }

    /** A trim of a direct material with {@code overrides} armour overrides, and a pattern by its registry id. */
    private static byte[] trim(int protocol, int overrides) {
        return bytes(out -> {
            varInt(out, 0);
            string(out, "evil");
            if (protocol < 770) varInt(out, 900);
            if (protocol < 769) int32(out, Float.floatToIntBits(0.5f));
            varInt(out, overrides);
            for (int i = 0; i < overrides; i++) {
                string(out, "%04x".formatted(i));
                string(out, "x");
            }
            text(out, "");
            varInt(out, 1);
            if (protocol < 770) out.write(1);
        });
    }

    /** A stack of a hundred thousand model strings walks past the packet's budget and is not sent. */
    @Test
    void aPacketPastItsWorkBudgetIsNotSent() {
        int creative = id(PROTOCOL, false, "set_creative_mode_slot");
        int model = component(PROTOCOL, "custom_model_data");
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        varInt(data, 0);
        varInt(data, 0);
        varInt(data, 100_000);
        for (int i = 0; i < 100_000; i++) string(data, "x");
        varInt(data, 0);
        byte[] wide = bytes(out -> {
            varInt(out, creative);
            int16(out, 36);
            varInt(out, 1);
            varInt(out, 900);
            varInt(out, 1);
            varInt(out, 0);
            varInt(out, model);
            varInt(out, data.size());
            out.writeBytes(data.toByteArray());
        });
        long unreadable = PlayerText.unreadable.sum();
        assertNull(text.serverbound(creative, wide, true));
        assertEquals(unreadable + 1, PlayerText.unreadable.sum());
    }

    @Test
    void aSkinIsReadOnceAndAnsweredTheSameAfter() {
        String value = base64("{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/ab\"}}}");
        String first = PlayerText.texture(value);
        assertNotNull(first);
        assertSame(first, PlayerText.texture(value));
        String none = base64("{\"textures\":{}}");
        assertNull(PlayerText.texture(none));
        assertNull(PlayerText.texture(none));
    }

    /**
     * A {@code container_set_slot} of a damaged rare sword, named and with two lines of lore when {@code written}: the
     * components in the order a server writes them.
     */
    private static byte[] slot(boolean written) {
        int damage = component(PROTOCOL, "damage");
        int customName = component(PROTOCOL, "custom_name");
        int lore = component(PROTOCOL, "lore");
        int rarity = component(PROTOCOL, "rarity");
        int slot = id(PROTOCOL, true, "container_set_slot");
        return bytes(out -> {
            varInt(out, slot);
            varInt(out, 0);
            varInt(out, 4);
            out.write(0);
            out.write(36);
            varInt(out, 1);
            varInt(out, 900);
            varInt(out, written ? 4 : 2);
            varInt(out, 0);
            varInt(out, damage);
            varInt(out, 5);
            if (written) {
                varInt(out, customName);
                text(out, "Bob's blade");
                varInt(out, lore);
                varInt(out, 2);
                text(out, "first line");
                text(out, "second line");
            }
            varInt(out, rarity);
            varInt(out, 2);
        });
    }

    /** A damaged sword, named when {@code written}, as a 777 stack. */
    private static void blade(ByteArrayOutputStream out, boolean written) {
        varInt(out, 1);
        varInt(out, 900);
        varInt(out, written ? 2 : 1);
        varInt(out, 0);
        if (written) {
            varInt(out, component(PROTOCOL, "custom_name"));
            text(out, "Bob's blade");
        }
        varInt(out, component(PROTOCOL, "damage"));
        varInt(out, 3);
    }

    /**
     * A protocol 777 {@code level_chunk_with_light} with two block entities, the first a sign whose data is every NBT tag
     * type when {@code entityData}, else absent; with its light.
     */
    private static byte[] levelChunk(int id, boolean entityData) {
        return levelChunk(PROTOCOL, id, entityData);
    }

    /** As {@link #levelChunk(int, boolean)}, as {@code protocol} frames heightmaps and light masks. */
    private static byte[] levelChunk(int protocol, int id, boolean entityData) {
        return bytes(out -> {
            varInt(out, id);
            int32(out, 3);
            int32(out, -4);
            if (protocol <= 769) {
                out.write(10);
                out.write(12);
                name(out, "MOTION_BLOCKING");
                int32(out, 37);
                for (int i = 0; i < 37; i++) int64(out, -4 * 17L + i);
                out.write(0);
            } else {
                varInt(out, 2);
                for (int type : new int[] {1, 4}) {
                    varInt(out, type);
                    varInt(out, 37);
                    for (int i = 0; i < 37; i++) int64(out, -4 * 17L + i + type);
                }
            }
            varInt(out, 300);
            for (int i = 0; i < 300; i++) out.write(3 * 7 - 4 * 13 + i);
            varInt(out, 2);
            out.write(0x5A);
            int16(out, 64);
            varInt(out, 7);
            if (entityData) signNbt(out);
            else out.write(0);
            out.write(0x01);
            int16(out, -12);
            varInt(out, 300);
            out.write(0);
            for (int mask = 0; mask < 4; mask++) {
                if (protocol >= 777) {
                    varInt(out, 2);
                    out.write(0x0B);
                    out.write(mask);
                } else {
                    varInt(out, 1);
                    int64(out, 0x0B00L | mask);
                }
            }
            varInt(out, 2);
            for (int array = 0; array < 2; array++) {
                varInt(out, 2048);
                for (int i = 0; i < 2048; i++) out.write(i * (array + 3));
            }
            varInt(out, 1);
            varInt(out, 2048);
            for (int i = 0; i < 2048; i++) out.write(i * 5);
        });
    }

    /** A sign-like block entity's data: every NBT tag type, a list of compounds among them. */
    private static void signNbt(ByteArrayOutputStream out) {
        out.write(10);
        out.write(8);
        name(out, "id");
        name(out, "minecraft:sign");
        out.write(1);
        name(out, "glowing");
        out.write(1);
        out.write(2);
        name(out, "short");
        int16(out, -3);
        out.write(3);
        name(out, "int");
        int32(out, 42);
        out.write(4);
        name(out, "long");
        int64(out, 1L << 40);
        out.write(5);
        name(out, "float");
        int32(out, Float.floatToIntBits(1.5f));
        out.write(6);
        name(out, "double");
        int64(out, Double.doubleToLongBits(2.5));
        out.write(7);
        name(out, "bytes");
        int32(out, 3);
        out.write(1);
        out.write(2);
        out.write(3);
        out.write(9);
        name(out, "messages");
        out.write(10);
        int32(out, 2);
        for (int i = 0; i < 2; i++) {
            out.write(8);
            name(out, "text");
            name(out, "line " + i);
            out.write(0);
        }
        out.write(11);
        name(out, "ints");
        int32(out, 2);
        int32(out, 7);
        int32(out, 8);
        out.write(12);
        name(out, "longs");
        int32(out, 1);
        int64(out, 9);
        out.write(9);
        name(out, "empty");
        out.write(0);
        int32(out, 0);
        out.write(0);
    }

    private static byte[] strip(byte[] packet) {
        return text.clientbound(packet[0] & 0x7F | (packet[0] < 0 ? (packet[1] & 0x7F) << 7 : 0), packet, true, TEAMS);
    }

    private static int id(int protocol, boolean clientbound, String name) {
        int id = ProtocolData.load(ProtocolVersion.of(protocol))
                .packets(ConnectionPhase.PLAY, clientbound ? PacketDirection.CLIENTBOUND : PacketDirection.SERVERBOUND)
                .id("minecraft:" + name);
        assertTrue(id >= 0, name);
        return id;
    }

    private static int component(int protocol, String name) {
        return registry(protocol, "minecraft:data_component_type", "minecraft:" + name);
    }

    private static int registry(int protocol, String registry, String name) {
        int id = ModelRegistryData.load(ProtocolVersion.of(protocol))
                .registry(registry)
                .id(name);
        assertTrue(id >= 0, name);
        return id;
    }

    private static String base64(String json) {
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] bytes(Consumer<ByteArrayOutputStream> writer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writer.accept(out);
        return out.toByteArray();
    }

    private static void varInt(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write(value & 0x7F | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    private static void int16(ByteArrayOutputStream out, int value) {
        out.write(value >> 8);
        out.write(value);
    }

    private static void int32(ByteArrayOutputStream out, int value) {
        int16(out, value >> 16);
        int16(out, value);
    }

    private static void int64(ByteArrayOutputStream out, long value) {
        int32(out, (int) (value >> 32));
        int32(out, (int) value);
    }

    /** A protocol string: its UTF-8 length as a varint, then its UTF-8. */
    private static void string(ByteArrayOutputStream out, String value) {
        byte[] utf = value.getBytes(StandardCharsets.UTF_8);
        varInt(out, utf.length);
        out.writeBytes(utf);
    }

    /** An NBT name or string payload: its length in two bytes, then its UTF-8. */
    private static void name(ByteArrayOutputStream out, String name) {
        byte[] utf = name.getBytes(StandardCharsets.UTF_8);
        int16(out, utf.length);
        out.writeBytes(utf);
    }

    /** A text component as network NBT: a bare string tag. */
    private static void text(ByteArrayOutputStream out, String text) {
        out.write(8);
        name(out, text);
    }

    /** A text component as a network NBT compound of its text and color. */
    private static void styled(ByteArrayOutputStream out, String text, String color) {
        out.write(10);
        out.write(8);
        name(out, "text");
        name(out, text);
        out.write(8);
        name(out, "color");
        name(out, color);
        out.write(0);
    }
}
