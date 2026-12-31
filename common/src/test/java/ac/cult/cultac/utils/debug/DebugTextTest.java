package ac.cult.cultac.utils.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DebugTextTest {

    @Test
    void aTextReadsAsItWasAppendedWhateverChangesAfterwards() {
        SimpleCollisionBox box = new SimpleCollisionBox(0, 0, 0, 1, 1, 1, false);
        List<String> list = new ArrayList<>(List.of("first"));
        DebugText.Builder builder = new DebugText.Builder();
        builder.append(box).append(' ').append(list).append(' ').appendAll(list);
        String expected = box + " " + list + " " + list;

        DebugText text = builder.toText();
        box.offset(5, 5, 5);
        list.add("second");
        builder.append("appended later");

        assertEquals(expected, text.toString());
        assertEquals("appended later", builder.toString());
    }
}
