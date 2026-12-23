package ac.cult.cultac.manager;

/**
 * A check's flags in a punishment group's window when one of its ban commands ran: the check's name, its stable key and
 * how many flags it had there. An exact cloud check stands under its own name with the stable key of the category it
 * flagged under. A ban is split across its causes in proportion to their flags.
 */
public record BanCause(String check, String checkKey, int flags) {}
