package ac.cult.cultac.checks.impl.prediction;

import ac.cult.cultac.utils.anticheat.NumFormatter;
import ac.cult.cultac.utils.anticheat.StringReturner;
import ac.cult.cultac.utils.data.KnownInput;

/** The input snapshot used by the flag, even if the observer reads it after another movement. */
public record RecordedInput(double offset, KnownInput keys) implements StringReturner {
    private static final String MARK = " keys=";
    private static final int WIDTH = 7;

    @Override
    public String getString() {
        return NumFormatter.formatNumberStandard(offset) + " " + keys;
    }

    /** {@code recorded} with a key list it holds shortened to one letter a key; text cut before that list stays whole. */
    String shorten(String recorded) {
        int start = recorded.indexOf(" KnownInput[");
        if (start < 0 || keys == null) return recorded;
        return recorded.substring(0, start) + MARK
                + (keys.forward() ? 'F' : '-')
                + (keys.backward() ? 'B' : '-')
                + (keys.left() ? 'L' : '-')
                + (keys.right() ? 'R' : '-')
                + (keys.jump() ? 'J' : '-')
                + (keys.shift() ? 'C' : '-')
                + (keys.sprint() ? 'S' : '-');
    }

    /** Whether both texts read the same with their key lists written out and cut at the byte budget: one verbose slot. */
    public static boolean samePrefix(String a, String b) {
        int start = a.length() - WIDTH - MARK.length();
        if (start < 0 || b.length() != a.length() || !a.startsWith(MARK, start)
                || !a.regionMatches(0, b, 0, start + MARK.length())) return false;
        int room = PredictionResult.RECORDED_VERBOSE_BYTES - PredictionResult.bytes(a.substring(0, start + 1));
        return writtenOutPrefix(a, room).equals(writtenOutPrefix(b, room));
    }

    private static String writtenOutPrefix(String text, int room) {
        int i = text.length() - WIDTH;
        KnownInput input = new KnownInput(
                text.charAt(i) == 'F',
                text.charAt(i + 1) == 'B',
                text.charAt(i + 2) == 'L',
                text.charAt(i + 3) == 'R',
                text.charAt(i + 4) == 'J',
                text.charAt(i + 5) == 'C',
                text.charAt(i + 6) == 'S');
        return PredictionResult.words(input.toString(), room);
    }
}
