package ac.cult.cultac.utils.latency;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.blocksim.data.nbt.CanonicalSnbt;
import ac.cult.blocksim.data.nbt.NbtValue;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ClientBlockEntityFieldsTest {
    private static final NbtValue.Compound EMPTY = new NbtValue.Compound(Map.of());

    private static NbtValue.Compound tag(String snbt) {
        return (NbtValue.Compound) CanonicalSnbt.parse(snbt);
    }

    @Test
    void signsShareOneInstancePerWaxAndCommandFlags() {
        String command = "{messages:[{text:'a',click_event:{action:'run_command',command:'x'}},'','','']}";
        var plain = ClientBlockEntityFields.load("minecraft:sign", tag("{front_text:{messages:['a','','','']}}"));
        assertSame(plain, ClientBlockEntityFields.load("minecraft:sign", tag("{back_text:{messages:['b','','','']}}")));
        assertSame(plain, ClientBlockEntityFields.load("minecraft:sign", EMPTY));
        assertNotSame(plain, ClientBlockEntityFields.load("minecraft:hanging_sign", EMPTY));
        var waxed = ClientBlockEntityFields.load("minecraft:sign", tag("{is_waxed:1b}"));
        var front = ClientBlockEntityFields.load("minecraft:sign", tag("{front_text:" + command + "}"));
        var back = ClientBlockEntityFields.load("minecraft:sign", tag("{back_text:" + command + "}"));
        for (var key : List.of("is_waxed", "front_has_commands", "back_has_commands")) {
            assertFalse(plain.data().get(key).getAsBoolean(), key);
            assertEquals(key.equals("is_waxed"), waxed.data().get(key).getAsBoolean(), key);
            assertEquals(key.equals("front_has_commands"), front.data().get(key).getAsBoolean(), key);
            assertEquals(key.equals("back_has_commands"), back.data().get(key).getAsBoolean(), key);
        }
    }

    @Test
    void containersShareOnlyEmptyContents() {
        var empty = ClientBlockEntityFields.load("minecraft:barrel", EMPTY);
        assertSame(empty, ClientBlockEntityFields.load("minecraft:barrel", tag("{Items:[]}")));
        assertEquals("minecraft:chest", ClientBlockEntityFields.load("minecraft:chest", EMPTY).type());
        var filled = tag("{Items:[{Slot:3b,id:'minecraft:stone',count:2}]}");
        var first = ClientBlockEntityFields.load("minecraft:barrel", filled);
        assertNotEquals(empty.savedData(), first.savedData());
        assertEquals(1, ((NbtValue.Sequence) first.savedData().values().get("Items")).values().size());
        assertNotSame(first, ClientBlockEntityFields.load("minecraft:barrel", filled));
        assertEquals(List.of(), ((NbtValue.Sequence) empty.savedData().values().get("Items")).values());
    }

    @Test
    void aShulkerBoxStartsClosed() {
        var data = ClientBlockEntityFields.load("minecraft:shulker_box", EMPTY).data();
        assertEquals("CLOSED", data.get("animation_status").getAsString());
        assertEquals(0F, data.get("progress").getAsFloat());
    }
}
