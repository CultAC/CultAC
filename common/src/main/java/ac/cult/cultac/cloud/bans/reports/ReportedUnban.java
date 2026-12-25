package ac.cult.cultac.cloud.bans.reports;

import com.google.gson.JsonObject;
import java.util.UUID;
import org.jetbrains.annotations.Nullable;

/** The end staff gave one ban before its time, at epoch millis {@code at}; null for who or why the plugin does not say. */
public record ReportedUnban(String id, UUID player, long at, @Nullable String staff, @Nullable String reason) {
    public ReportedUnban {
        staff = ReportedBan.text(staff);
        reason = ReportedBan.text(reason);
    }

    JsonObject json() {
        JsonObject unban = new JsonObject();
        unban.addProperty("id", id);
        unban.addProperty("player", player.toString());
        unban.addProperty("at", at);
        if (staff != null) unban.addProperty("staff", staff);
        if (reason != null) unban.addProperty("reason", reason);
        return unban;
    }
}
