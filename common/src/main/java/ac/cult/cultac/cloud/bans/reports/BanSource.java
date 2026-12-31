package ac.cult.cultac.cloud.bans.reports;

import java.util.List;
import org.jetbrains.annotations.Nullable;

/** A ban plugin on this server whose bans can be read. Every call may block and none comes from the server's threads. */
public interface BanSource {
    /** The plugin's name as the cloud console shows it: letters, digits, spaces, dots, dashes; at most 32. */
    String plugin();

    /**
     * Letters and digits that are the same on every server which reads the same ban database; null when this one's bans
     * are its own or that can't be told.
     */
    @Nullable String store() throws Exception;

    /** Starts from the beginning: the running bans and, where the plugin keeps them, the past ones. */
    Reader open();

    interface Reader {
        /**
         * What is new since the last answer {@link #delivered}, at most {@link #MOST} of each; the same again until it
         * was. Empty when there is nothing new or it is too early to look again.
         */
        Changes next(long now) throws Exception;

        /** The last answer arrived. */
        void delivered();

        /** Another server reports this ban database: called now and then to be ready to take over from it. */
        void follow(long now) throws Exception;
    }

    /** The most bans, and the most unbans, of one answer: what the service takes in one request. */
    int MOST = 500;

    record Changes(List<ReportedBan> bans, List<ReportedUnban> unbans) {
        static final Changes NONE = new Changes(List.of(), List.of());

        boolean isEmpty() {
            return bans.isEmpty() && unbans.isEmpty();
        }

        int size() {
            return bans.size() + unbans.size();
        }
    }
}
