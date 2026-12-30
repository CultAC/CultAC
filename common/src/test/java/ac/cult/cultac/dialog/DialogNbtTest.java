package ac.cult.cultac.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import ac.cult.blocksim.data.nbt.BinaryNbt;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.data.nbt.NbtValue.Kind;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.junit.jupiter.api.Test;

class DialogNbtTest {
    private static final UUID NOTCH = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    @Test
    void textKeepsItsColourDecorationsHoverAndChildren() {
        Component styled = Component.text("Label ", NamedTextColor.WHITE)
                .append(Component.text("Notch", TextColor.color(0x123456), TextDecoration.BOLD))
                .hoverEvent(HoverEvent.showText(Component.text("tip")));
        Map<String, NbtValue> nbt = DialogNbt.component(styled).values();
        assertEquals(text("Label "), nbt.get("text"));
        assertEquals(text("white"), nbt.get("color"));
        assertEquals(text("show_text"), compound(nbt.get("hover_event")).get("action"));
        Map<String, NbtValue> child =
                compound(((NbtValue.Sequence) nbt.get("extra")).values().get(0));
        assertEquals(text("#123456"), child.get("color"));
        assertEquals(bool(true), child.get("bold"));
        assertFalse(child.containsKey("italic"));
    }

    @Test
    void theEncodedDialogIsValidNetworkNbt() {
        NbtValue.Compound nbt = DialogNbt.encode(sample(), "cultac:dialog/1/");
        assertEquals(nbt, BinaryNbt.read(BinaryNbt.write(nbt)));
    }

    private static Dialog sample() {
        return Dialog.titled(Component.text("Title"))
                .text(Component.text("Step 1"))
                .head(NOTCH, "Notch", Component.text("Online"), 300)
                .input(new Dialog.Choice(
                        "confidence",
                        Component.text("Confidence"),
                        Dialog.DEFAULT_WIDTH,
                        List.of(
                                new Dialog.Option("high", Component.text("High"), true),
                                new Dialog.Option("extreme", Component.text("Extreme"), false))))
                .input(new Dialog.Slider(
                        "span", Component.text("Span"), "%s: last %s days", Dialog.DEFAULT_WIDTH, 1, 30, 7))
                .input(new Dialog.TextBox("note", Component.text("Note"), 300, 256, ""))
                .button(Component.text("Next"), Dialog.DEFAULT_WIDTH, click -> {})
                .button(Component.text("Other"), Component.text("Why"), 110, click -> {})
                .exit(Component.text("Back"), Dialog.DEFAULT_WIDTH, click -> {})
                .columns(3)
                .build();
    }

    private static Map<String, NbtValue> compound(NbtValue value) {
        return ((NbtValue.Compound) value).values();
    }

    private static NbtValue text(String value) {
        return new NbtValue.Text(value);
    }

    private static NbtValue bool(boolean value) {
        return new NbtValue.Numeric(Kind.BYTE, (byte) (value ? 1 : 0));
    }
}
