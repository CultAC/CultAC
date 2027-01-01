package ac.cult.cultac.cloud;

import ac.cult.cultac.cloud.CaptureFixture.FakeUplink;
import ac.cult.cultac.cloud.CaptureFixture.FakeUplinks;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Record;
import ac.cult.cultac.cloud.intake.v3.Verdict;
import ac.cult.cultac.player.CultPlayer;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** The cloud capture of one player of a fixture outside this package, on sockets that keep what is sent. */
public final class CaptureTap implements AutoCloseable {
    private final FakeUplinks uplinks = new FakeUplinks();
    private final CultPlayer player;
    private String server;

    public CaptureTap(CultPlayer player, String server) throws Exception {
        this.player = player;
        this.server = server;
        loaded(true);
        CloudCapture.uplinks(uplinks);
        CloudCapture.segmentBinder((started, bind, playing) -> bind.accept(this.server));
        player.observer = new CloudCapture(player);
        CloudCapture.reconfigure(player);
    }

    private static void loaded(boolean loaded) throws Exception {
        Field field = CloudModule.class.getDeclaredField("loaded");
        field.setAccessible(true);
        field.setBoolean(null, loaded);
    }

    /** The player's next logins are on {@code server}. */
    public void server(String server) {
        this.server = server;
    }

    /** The service asks for every packet of the player on their server. */
    public void captureAll() {
        uplinks.socket(server).captureAll(player.getUniqueId());
    }

    /** The upload is turned off or on in the config. */
    public void enabled(boolean enabled) {
        uplinks.enabled = enabled;
        CloudCapture.reconfigure(player);
    }

    /** {@code cloud.uncaptured-servers} names {@code servers}. */
    public void uncaptured(String... servers) {
        CloudCapture.uncaptured(UncapturedServers.of(List.of(servers)));
    }

    /** What the engine said of each client tick on {@code server}, without the flags its checks raised. */
    public List<Verdict> verdicts(String server) {
        List<Verdict> verdicts = new ArrayList<>();
        for (Record record : records(server)) {
            if (record.getBodyCase() == Record.BodyCase.VERDICT)
                verdicts.add(record.getVerdict().toBuilder().clearFlags().build());
        }
        return verdicts;
    }

    /** How many flags the verdicts of {@code server} carry. */
    public int flags(String server) {
        int flags = 0;
        for (Record record : records(server)) {
            if (record.getBodyCase() == Record.BodyCase.VERDICT)
                flags += record.getVerdict().getFlagsCount();
        }
        return flags;
    }

    private List<Record> records(String server) {
        List<Record> records = new ArrayList<>();
        FakeUplink socket = uplinks.sockets.get(server);
        if (socket == null) return records;
        for (IntakeMessage message : socket.of(IntakeMessage.KindCase.FRAME))
            records.addAll(message.getFrame().getRecordsList());
        return records;
    }

    @Override
    public void close() throws Exception {
        CloudCapture.uplinks(CloudCapture.Uplinks.NONE);
        CloudCapture.segmentBinder(SegmentBinder.NONE);
        CloudCapture.uncaptured(UncapturedServers.NONE);
        loaded(false);
    }
}
