package ac.cult.cultac.manager;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.manager.alerts.AlertSubject;
import ac.cult.cultac.manager.config.EnglishDefaults;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import ac.cult.cultac.utils.data.webhook.discord.Embed;
import ac.cult.cultac.utils.data.webhook.discord.WebhookMessage;
import ac.grim.grimac.api.config.ConfigManager;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.jetbrains.annotations.Nullable;

/**
 * What staff are told of a ban the cloud service sends: one line for those who get alerts, one Discord message and one
 * console line. It is written while the player is here, since the ban disconnects them, and sent once it is known how
 * the ban ended.
 */
public final class CloudBanNotice {
    private static final String UNKNOWN = "n/a";

    /** Null once they left, when all that is known of them is {@link #subject}. */
    private final @Nullable CultPlayer player;

    private final AlertSubject subject;
    private final String name;
    private final BanReason why;
    private final Component banned;
    private final Component failed;
    /** The Discord message of a ban that failed for what it is given, of one that ran for null; null when Discord is off. */
    private final @Nullable Function<@Nullable String, Embed> embed;

    /** Shows a line about a player to the staff who get alerts. */
    private final BiConsumer<AlertSubject, Component> staff;

    private final DiscordManager discord;

    CloudBanNotice(
            CultPlayer player, BanReason why, BiConsumer<AlertSubject, Component> staff, DiscordManager discord) {
        this(player, AlertSubject.of(player), why, staff, discord);
    }

    CloudBanNotice(
            @Nullable CultPlayer player,
            AlertSubject subject,
            BanReason why,
            BiConsumer<AlertSubject, Component> staff,
            DiscordManager discord) {
        this.staff = staff;
        this.discord = discord;
        this.player = player;
        this.why = why;
        this.subject = subject;
        name = subject.name();
        banned = line("cloud-ban", "was banned for ", null);
        failed = line("cloud-ban-failed", "could not be banned for ", null);
        embed = embed();
    }

    private @Nullable Function<@Nullable String, Embed> embed() {
        if (discord.isDisabled()) return null;
        try {
            return discord.banEmbed(player, subject, why);
        } catch (RuntimeException | LinkageError failure) {
            LogUtil.error("Could not write the Discord message of a cloud ban", failure);
            return null;
        }
    }

    /** Of the ban of {@code player} for {@code why}, on the player's packet thread. */
    public static CloudBanNotice of(CultPlayer player, BanReason why) {
        return new CloudBanNotice(player, why, CloudBanNotice::tell, CultAPI.INSTANCE.getDiscordManager());
    }

    /** Of the ban of {@code subject}, who left, for {@code why}. */
    public static CloudBanNotice left(AlertSubject subject, BanReason why) {
        return new CloudBanNotice(null, subject, why, CloudBanNotice::tell, CultAPI.INSTANCE.getDiscordManager());
    }

    /**
     * The placeholders of a player with what a message says of {@code subject}, who left: {@value #UNKNOWN} for all but
     * their name, id and server.
     */
    static Map<String, String> known(AlertSubject subject) {
        Map<String, String> values = new HashMap<>();
        for (String placeholder :
                CultAPI.INSTANCE.getExternalAPI().getVariableReplacements().keySet()) values.put(placeholder, UNKNOWN);
        values.put("%world%", UNKNOWN);
        values.put("%player%", subject.name());
        values.put("%uuid%", String.valueOf(subject.uuid()));
        if (subject.server() != null) values.put("%server%", subject.server());
        return values;
    }

    /** The ban ran as {@code command}. */
    public void banned(String command) {
        LogUtil.info(name + " was banned for " + why.group() + ". Command: " + command);
        show(banned);
        post(null);
    }

    /** The ban did not go through because of {@code error}. */
    public void failed(String error) {
        LogUtil.warn(name + " could not be banned for " + why.group() + ": " + error);
        show(failed);
        post(error);
    }

    /** This server bans the player for nothing now because of {@code reason}; on the player's packet thread. */
    public void withheld(String reason) {
        LogUtil.info(name + " would have been banned for " + why.group() + " (" + reason + ")");
        show(line("cloud-ban-withheld", "would have been banned for ", reason));
    }

    /** Shows {@code line} to staff; Discord is told even when that fails. */
    private void show(Component line) {
        try {
            staff.accept(subject, line);
        } catch (RuntimeException | LinkageError failure) {
            LogUtil.error("Could not show staff the cloud ban of " + name, failure);
        }
    }

    /** Every subscriber but the console, which has a line of its own. */
    private static void tell(AlertSubject subject, Component line) {
        AlertManagerImpl alerts = CultAPI.INSTANCE.getAlertManager();
        alerts.sendAlert(subject, line, new AlertManagerImpl.Recipients(Collections.singleton(null), null));
        alerts.forwardAlert(MessageUtil.relayed(line));
    }

    private void post(@Nullable String error) {
        if (embed != null) discord.sendWebhookMessage(new WebhookMessage().addEmbeds(embed.apply(error)));
    }

    /** The message {@code key}; {@code plain} and the group when a placeholder in it fails, so the ban still runs. */
    private Component line(String key, String plain, @Nullable String withheld) {
        Map<String, String> values = new HashMap<>();
        values.put("ban_group", why.group());
        values.put("ban_withheld", withheld);
        Component line;
        try {
            line = written(config().getStringElse(key, EnglishDefaults.string("messages", key)), values);
            if (line.hoverEvent() == null) line = line.hoverEvent(HoverEvent.showText(hover()));
        } catch (RuntimeException | LinkageError failure) {
            LogUtil.error("Could not write the staff line " + key, failure);
            line = Component.text(name + " " + plain + why.group() + (withheld == null ? "" : " (" + withheld + ")"));
        }
        if (why.player() == null || line.clickEvent() != null) return line;
        return line.clickEvent(ClickEvent.openUrl(why.player()));
    }

    /** The lines of {@code cloud-ban-hover}. */
    private Component hover() {
        List<String> lines = new ArrayList<>(config().getStringListElse(
                        "cloud-ban-hover", EnglishDefaults.stringList("messages", "cloud-ban-hover")));
        if (why.player() != null) {
            lines.add(config().getStringElse(
                            "cloud-ban-hover-page", EnglishDefaults.string("messages", "cloud-ban-hover-page")));
        }
        return written(String.join("\n", lines), Map.of("ban_group", why.group()));
    }

    private Component written(String template, Map<String, String> values) {
        for (Map.Entry<String, String> value : values.entrySet()) {
            if (value.getValue() != null) {
                template = template.replace("%" + value.getKey() + "%", MessageUtil.plainText(value.getValue()));
            }
        }
        if (player == null) {
            for (Map.Entry<String, String> value : known(subject).entrySet()) {
                template = template.replace(value.getKey(), MessageUtil.plainText(value.getValue()));
            }
        }
        return MessageUtil.miniMessage(MessageUtil.replacePlaceholdersForMiniMessage(player, template));
    }

    private static ConfigManager config() {
        return CultAPI.INSTANCE.getConfigManager().getConfig();
    }
}
