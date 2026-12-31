package ac.cult.cultac.cloud;

import ac.cult.cultac.cloud.intake.v3.Flag;
import ac.cult.cultac.cloud.intake.v3.Frame;
import ac.cult.cultac.cloud.intake.v3.Geometry;
import ac.cult.cultac.cloud.intake.v3.Intake;
import ac.cult.cultac.cloud.intake.v3.IntakeMessage;
import ac.cult.cultac.cloud.intake.v3.Record;
import ac.cult.cultac.cloud.intake.v3.Setback;
import ac.cult.cultac.cloud.intake.v3.Verdict;
import ac.cult.cultac.player.CultPlayer;
import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;

/** A real CloudCapture on {@code player}'s own channel, uploading to a fake socket whose frames it decodes. */
public final class RejectedCaptureProbe implements AutoCloseable {
    private final CaptureFixture.FakeUplinks uplinks = new CaptureFixture.FakeUplinks();
    private final Channel channel;
    public final CloudCapture capture;

    /** One FRAME as sent: its seq, serverbound record count, whether it opens with a GAP, and its verdicts. */
    public record Decoded(long seq, int serverbound, boolean gap, List<Verdict> verdicts) {
        public Verdict verdict() {
            if (verdicts.size() != 1)
                throw new AssertionError("frame " + seq + " has " + verdicts.size() + " verdicts");
            return verdicts.get(0);
        }

        public List<String> checks() {
            List<String> checks = new ArrayList<>();
            for (Flag flag : verdict().getFlagsList()) checks.add(flag.getCheck());
            return checks;
        }

        public long count(String check) {
            return checks().stream().filter(check::equals).count();
        }
    }

    public RejectedCaptureProbe(CultPlayer player, Channel channel) {
        this.channel = channel;
        CloudCapture.uplinks(uplinks);
        CloudCapture.segmentBinder((p, bind, playing) -> bind.accept("a"));
        capture = new CloudCapture(player);
        player.observer = capture;
        capture.reconfigure();
        runPending();
        uplinks.socket("a").captureAll(player.getUniqueId());
        runPending();
    }

    public void runPending() {
        ((EmbeddedChannel) channel).runPendingTasks();
    }

    /** Whether the fake socket takes frames; a refused frame is lost, and the next one sent opens with a GAP. */
    public void accepting(boolean accepting) {
        CaptureFixture.FakeUplink socket = uplinks.socket("a");
        socket.generation += accepting ? -1000 : 1000;
    }

    public List<IntakeMessage.KindCase> kinds() {
        return uplinks.socket("a").kinds();
    }

    /** Everything sent on the socket, as one Intake message. */
    public byte[] intake() {
        return Intake.newBuilder()
                .addAllMessages(uplinks.socket("a").sent)
                .build()
                .toByteArray();
    }

    public List<Decoded> decoded() {
        return decode(uplinks.socket("a").of(IntakeMessage.KindCase.FRAME));
    }

    public List<String> lines() {
        return lines(decoded());
    }

    static List<Decoded> decode(List<IntakeMessage> messages) {
        List<Decoded> out = new ArrayList<>();
        for (IntakeMessage message : messages) {
            Frame frame = message.getFrame();
            int serverbound = 0;
            boolean gap = false;
            List<Verdict> verdicts = new ArrayList<>();
            for (Record record : frame.getRecordsList()) {
                switch (record.getBodyCase()) {
                    case SERVERBOUND -> serverbound++;
                    case GAP -> gap = true;
                    case VERDICT -> verdicts.add(record.getVerdict());
                    default -> {}
                }
            }
            out.add(new Decoded(frame.getSeq(), serverbound, gap, verdicts));
        }
        return out;
    }

    /**
     * One line per frame: seq, serverbound records, GAP, then per verdict tick_end_seq, missing, engine_tick, which
     * engine fields it states, using_item, conditions, flags (check[:verbose]), setbacks, geometry (attack:type) and
     * target.
     */
    public static List<String> lines(List<Decoded> frames) {
        List<String> out = new ArrayList<>();
        for (Decoded frame : frames) {
            StringBuilder line = new StringBuilder("frame " + frame.seq() + " serverbound=" + frame.serverbound());
            if (frame.gap()) line.append(" GAP");
            for (Verdict v : frame.verdicts()) {
                line.append(" | tick_end_seq=").append(v.hasTickEndSeq() ? String.valueOf(v.getTickEndSeq()) : "-");
                line.append(" missing=").append(v.getMissing());
                line.append(" engine_tick=").append(v.getEngineTick());
                List<String> stated = new ArrayList<>();
                if (v.hasGround()) stated.add("ground=" + v.getGround());
                if (v.hasNoJumpDelay()) stated.add("no_jump_delay=" + v.getNoJumpDelay());
                if (v.hasVelocity()) stated.add("velocity");
                if (v.hasFall()) stated.add("fall");
                if (v.hasContext()) stated.add("context");
                if (v.hasInput()) stated.add("input");
                line.append(" stated=").append(stated);
                line.append(" using_item=").append(v.hasUsingItem() ? String.valueOf(v.getUsingItem()) : "-");
                line.append(" conditions=").append(Long.toBinaryString(v.getConditions()));
                line.append(" flags=[");
                for (int i = 0; i < v.getFlagsCount(); i++) {
                    Flag flag = v.getFlags(i);
                    if (i > 0) line.append(", ");
                    line.append(flag.getCheck());
                    if (!flag.getVerbose().isEmpty()) line.append(":").append(flag.getVerbose());
                }
                line.append("] setbacks=[");
                for (int i = 0; i < v.getSetbacksCount(); i++) {
                    Setback setback = v.getSetbacks(i);
                    if (i > 0) line.append(", ");
                    line.append(setback.getKind()).append("/").append(setback.getCheck());
                }
                line.append("] geometry=[");
                for (int i = 0; i < v.getGeometryCount(); i++) {
                    Geometry geometry = v.getGeometry(i);
                    if (i > 0) line.append(", ");
                    line.append(geometry.getAttack()).append(":").append(geometry.getType());
                    line.append(geometry.hasReach() ? "@" + Math.round(geometry.getReach() * 1000) / 1000.0 : "@miss");
                }
                line.append("] target=")
                        .append(v.hasTarget() ? String.valueOf(v.getTarget().getEntityId()) : "-");
            }
            out.add(line.toString());
        }
        return out;
    }

    @Override
    public void close() {
        CloudCapture.uplinks(CloudCapture.Uplinks.NONE);
        CloudCapture.segmentBinder(SegmentBinder.NONE);
    }
}
