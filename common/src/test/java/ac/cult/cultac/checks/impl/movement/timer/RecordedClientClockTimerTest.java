package ac.cult.cultac.checks.impl.movement.timer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.network.TestUsers;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.player.CultPlayer;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;

/**
 * TimerA and TimerVehicle over arrival times recorded at the proxy. Each window lists its counted client ticks in
 * order, one token each: microseconds since the previous tick, then, when a pong followed the tick, its delay after the
 * tick and the age of the ping it answers. Only the first pong after a tick moves the timer's known player clock.
 *
 * <p>Assumption: before the window's first tick the balance stands {@code startBalance} microseconds from that tick's
 * arrival. That is the balance the recorded flag implies when nothing flags and nothing lifts it earlier in the
 * window; the client's history before the window is not recorded.
 */
class RecordedClientClockTimerTest {
    private static final long US = 1_000L;
    private static final long START = 1_000_000_000_000L;

    /** A vanilla client about 80 ppm fast at its second flag, some 50 minutes in: ahead=24us, clock=125906us. */
    private static final Window QUARTZ_CLOCK = new Window(59300, -52_104, """
        0/38180/34243 49622/37207/32886 49225/38068/32965 50321/39192/34437 50618/40216/36067 49282/48748/43889 51940/34899/31969 49810/35466/32344
        48769/37495/33143 49655/8234/34192 50148/37791/33247 49908/37054/32408 49882/37926/33175 49387/38352/32971 50709/40082/35426 49994/36990/32132
        49741/37247/32329 50652/37982/33719 50364/49020/45093 49364/47749/43214 50664/37094/33216 49148/37273/32537 49828/38922/34009 50358/40554/36013
        49633/7127/33238 49705/38637/33427 50511/6901/32691 50810/36723/32826 48355/38921/33391 50252/39226/33946 50089 50900/1754/47446
        50194/37408/33291 50801/36816/33521 48226/38126/33053 50632/37569/33115 49393/38209/33154 51451/38357/34781 48840/38625/33887 50298/36802/32335
        49183/39844/34569 50013/38520/33277 50795/37228/32756 49388/37660/32571 49766/38443/33113 49864 52349/141/47047 50452/2318/32539
        48486/36797/32654 48825/38325/33001 50505/37708/32874 49665/38754/33575 51173/36879/32876 49714/37310/32990 49265/39155/34134 50085/5509/32385
        50422/39192/34705 50613/36198/32313 49668/36387/32154 49186/38337/33273 49546/6522/32750 52588/43601/40689 47525/38429/33039 50073/7567/32563
        50023/10754/34566 51253/37627/33598 49221/37321/32506 52019/36415/33618 50200/3946/32035 47598/47165/42182 50078/37378/32467 49691/4825/32213
        51037/36929/32731 49598/37580/32992 49902/38690/34007 51164/47426/43899 49281/38711/34466 50083/7444/34144 49514/36782/32145 49670/5561/32112
        49934/8477/33015 49689/6609/33664 51295/36562/32516 48979/39532/34473 49710/6512/32647 49886/39016/33553 49917/39016/33459 50546/44205/39190
        50631/39090/34712 49169/48614/43395 52413/16435/45817 47708/38598/33514 50331/36737/31974 49224/38276/32727 49789/38715/32984 50711/38941/33910
        49631/37506/32094 52006/36185/32795 48601/41082/36276 49558/38146/32913 50115/38899/33766 49555/40864/35304 50446/38760/33641 50990/37399/33277
        48781/6586/34209 50265/7280/34148 50286/40195/35394 49929/37634/32759 50345/5104/33158 49793/36954/32224 49632/38577/33470 49961/37583/32444
        50105/37660/32615 49895/37830/32697 49818/37850/32532 50351/38284/33325 49177/38427/32640 50096/39351/33655 50457/38815/33567 51202/48926/44880
        48999/1475/46420 54923/33274/33119 45149/37843/32862 50044/41844/36928 49881/37802/32755 49202/38803/32968 50939/7871/32405 50452/38159/33704
        49422/37585/32557 49784/37940/32696 49976/42267/36998 50303/38281/33291 51220 49253/2245/47754 49617/3278/48414 50217/37234/32588
        49889/38034/33278 49407/38860/33499 50431/37684/32760 49377/38059/32501 49791/39011/33260 50737/38213/33196 50095/38337/33408 49197/39176/33427
        49903/38025/32153 50788/38355/33314 50602 49689/2995/48243 49667/37434/32359 49787/38953/33664 49404/38122/32241 50935/38479/33530
        50242/37653/32927 49659/37380/32328 49281/38733/32951 50032/38477/32740 50202/38174/32628 49689/38157/32314 50039/4862/32091 50441/38219/32831
        50857/38269/33741 49382/50537/45374 50671/39164/34695 49369/38123/33010 49957/38159/32963 50085/37586/32523 49173/38269/32373 52925/35625/32667
        48236/37662/32909 49213/37975/32462 50347/37960/32788 50918/45916/41668 48812/40002/34558 50507/7329/34273 50519/36546/32151 50430/6033/33474
        48910/6255/32977 49754/39637/34326 49304/39903/33878 50702/5780/33178 49785/38681/33153 49606/38978/33039 50136/39259/33489 50496/38775/33464
        49948/5327/33182 49653/38684/32994 50918/37101/32353 50443/39900/35586 49069/40612/35352 49986/18427/43991 50076/38177/32973 49741/38668/33221
        50406/37563/32516 49217/7058/33234 50729/37968/32869 49119/39973/33997 50832/5521/32335 50021/39060/33932 49068/7845/33066
        """);

    /** A client running about 0.36 % fast, flagged with ahead=9553us, clock=142633us. */
    private static final Window FAST_TIMER = new Window(54193, -100_135, """
        0/72313/124785 72355/60095/83724 60110 5962/63045/104605 63165/65928/108522 71709/61062/83092 61075 5922/57545/101325
        65558/61152/120614 61202 12455/55100/86606 55128/67622/102537 67641/65977/72171 65995 5855/60966/84347 60978/67980/106471
        67993/66879/71342 66891 5920/57208/86185 63160/60528/103310 66553/60785/69567 60793 12171/54924/85165 54934/67402/101825
        73266/60752/72422 66981 204/59882/88209 65983/61033/102910 67025/61667/71811 61676 6061/67238/145076 67264/61871/104642
        66889/60962/72952 61022 6104/59424/90283 59439/68523/106341 68552/62497/71419 67836 6148/57672/88002 57690/65711/102227
        72164/60450/70126 67132 6812/55086/90261 55161/61701/99809 67799/66250/120085 66523 5696/58917/86947 66722/59678/104005
        59699/67503/121004 67533 6149/55217/84730 61451/61405/103899 66932/60223/70019 66336 6530/53625/83568 59867/61627/148743
        67596/62483/73352 68662 6666/54486/87975 61305/60937/106462 68472/59532/123132 59564 11856/55968/90978 61369/60619/107862
        66849/60917/122949 66823 6165/54356/160243 59932/60638/149713 66592/61023/72644 66974 6044/55279/89261 61150/60854/154745
        66928/59517/122912 65556 170/61288/141534 66993/59762/105476 65173/62168/68775 68037 153/60855/91038 67007/62108/60066
        67746/61704/78626 61729 6216/61617/106690 66856/61139/57056 61155/60712/73311 72609/60929/90966 60947 6107/60543/108953
        60592/62613/75774 68939 6644/55061/91149 62569/60018/59523 66004/61081/77017 67049 5891/54326/92519 60582/62239/94317
        62294/67020/76617 67108 6021/55988/89796 62085/61759/58191 68260/60953/75654 60971 11812/56758/93854 63262/61232/61417
        61266/63344/76543 69828 151/63878/93195 63918/62165/59938 65990/64587/76142 70882 7385/54924/94735 67480/55093/62287
        55110/66771/80022 73033 6134/55071/95989 55085/66951/110929 67029/60886/73217 67186 11841/53578/97180 53993/63682/59817
        70174/61009/77314 61034 6044/61024/96154 67253/60945/59484 60967/67040/81242 67055 6542/61217/95951 61262/67738/64388
        67767/60996/75535 67022 6187/55390/91736 67775/54148/60125 60303/59983/73761 66228 11995/49462/91852 55607/67402/96370
        67416/61448/127490 67365 5747/53636/94775 60045/60767/112399 66885/61643/129856 61680 11450/55527/96570 60678/66089/80353
        66103/60519/79846 66871 5951/55658/95588 61744/64694/67163 64711/67186/132578 67203 5963/62447/102345 62474/62061/112942
        68354 6316/54852/81975 54866/67065/146138 73570/60548/116794 66725 6026/55197/131894 60978/60961/100289 67138/60680/115278
        60695 5385/60969/84265 67029/61206/101074 67032/60890/64802 67047 6112/54965/86313 55002/67127/99221 73104/61234/115882
        61260 5541/58945/84354 64845/60532/98162 66470/62145/68166 62161 5452/61383/85523 75223/52872/101236 59111
        5996/54844/68835 54989/66905/84160 66915/67098/103639 67112 6043 62776/65644/136618 65657/62055/97075 68112
        6078/54847/64534 60890/65014/89035 65033/62358/100283 67629 6593/55211/67119 61538/61464/84542 67652/57162/98482 63172
        11974/54303/70647 54313/66170/106796 72284/60057/100885 66234 239/60857/69303 66814/60870/86210 67122 238/61998/105448
        """);

    @Test
    void aFastQuartzClockRunsAheadOnlyWhenTicksChargeFullFiftyMilliseconds() throws Exception {
        assertEquals(List.of(new OverBudget(59498, 24, 125903)), overBudget(QUARTZ_CLOCK, true));
        assertEquals(List.of(), overBudget(QUARTZ_CLOCK, false));
    }

    @Test
    void aFastTimerRunsAheadAtBothCharges() throws Exception {
        assertEquals(List.of(new OverBudget(54392, 9553, 142620)), overBudget(FAST_TIMER, true));
        assertEquals(List.of(new OverBudget(54392, 7553, 142620)), overBudget(FAST_TIMER, false));
    }

    @Test
    void timerVehicleChargesTheSameClientClock() throws Exception {
        assertEquals(List.of(new OverBudget(59498, 24, 125903)), overBudget(QUARTZ_CLOCK, true, VehicleTimer.class));
        assertEquals(List.of(), overBudget(QUARTZ_CLOCK, false, VehicleTimer.class));
    }

    /**
     * 851 s of one session's counted ticks, 17023 of them in a row, holding both of its live flags: ahead=77us at 46961
     * and ahead=24us at 59500. Anchored on the first flag, full ticks run ahead at both; the default tolerance never
     * does. The stretch carries no pongs, so the floor stays where the window starts; replayed with its recorded pongs,
     * the balance never falls to the floor either, at either charge.
     */
    @Test
    void anchoredOnItsFirstFlagAQuartzClockRunsAheadTwiceIn851SecondsOnlyOnFullTicks() throws Exception {
        Window stretch = new Window(45066, -58_023, quartzClockStretch());
        assertEquals(List.of(new Lead(46959, 77), new Lead(59526, 142)), leads(overBudget(stretch, true)));
        assertEquals(List.of(), leads(overBudget(stretch, false)));
    }

    @Test
    void theToleranceStaysWithinOneTick() {
        assertEquals(50_000_000L, AbstractTimerCheck.tickCharge(-1));
        assertEquals(50_000_000L, AbstractTimerCheck.tickCharge(0));
        assertEquals(49_990_000L, AbstractTimerCheck.tickCharge(200));
        assertEquals(50L, AbstractTimerCheck.tickCharge(999_999));
        assertEquals(50L, AbstractTimerCheck.tickCharge(1_000_000));
        assertEquals(50L, AbstractTimerCheck.tickCharge(Integer.MAX_VALUE));
    }

    private record Window(int firstSeq, long startBalance, String ticks) {}

    private record Lead(int seq, long ahead) {}

    private static List<Lead> leads(List<OverBudget> overBudget) {
        return overBudget.stream().map(o -> new Lead(o.seq, o.ahead)).toList();
    }

    /**
     * The stretch's ticks in this class's token format. The resource gives each tick's delay after the previous one in
     * 100 us steps from 50 ms ({@code -3} is 49.7 ms), or in microseconds after a {@code ~} where windows join.
     */
    private static String quartzClockStretch() throws Exception {
        try (InputStream in = RecordedClientClockTimerTest.class.getResourceAsStream("quartz-clock-851s.txt.gz");
                GZIPInputStream gzip = new GZIPInputStream(in)) {
            StringBuilder ticks = new StringBuilder();
            for (String token : new String(gzip.readAllBytes(), StandardCharsets.US_ASCII)
                    .trim()
                    .split("\\s+")) {
                long micros = token.startsWith("~")
                        ? Long.parseLong(token.substring(1))
                        : (500 + Long.parseLong(token)) * 100;
                ticks.append(micros).append(' ');
            }
            return ticks.toString();
        }
    }

    /** A tick a timer found ahead of the server's clock: its seq, the lead and the proven clock's age, in us. */
    private record OverBudget(int seq, long ahead, long clock) {}

    private static List<OverBudget> overBudget(Window window, boolean fullTicks) throws Exception {
        return overBudget(window, fullTicks, TimerCheck.class);
    }

    /** Runs the window through one timer charging full 50 ms ticks or the default tolerance. */
    private static List<OverBudget> overBudget(
            Window window, boolean fullTicks, Class<? extends AbstractTimerCheck> check) throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel();
        OfflineCultTestBootstrap.installConfig();
        User user = TestUsers.create(new User.Profile(UUID.randomUUID(), ".Recorded_Clock"), channel);
        CultPlayer player = new CultPlayer(user);
        player.setDisabled(true);
        try {
            AbstractTimerCheck timer = player.checkManager.getListener(check);
            if (fullTicks) timer.tickCharge = 50_000_000L;
            long[] now = {START};
            timer.nanoTime = () -> now[0];
            // Pings sent before the window are older than anything in it.
            timer.knownPlayerClockTime = START - 1_000_000 * US;
            timer.lastMovementPlayerClock = START - 1_000_000 * US;
            timer.timerBalanceRealTime = START + window.startBalance * US;
            Field playerClock = CultPlayer.class.getDeclaredField("playerClockAtLeast");
            playerClock.setAccessible(true);

            List<OverBudget> overBudget = new ArrayList<>();
            long tickAt = START;
            int seq = window.firstSeq;
            for (String token : window.ticks.trim().split("\\s+")) {
                String[] parts = token.split("/");
                tickAt += Long.parseLong(parts[0]) * US;
                now[0] = tickAt;
                long before = timer.timerBalanceRealTime;
                long ahead = before + timer.tickCharge - tickAt;
                long clock = tickAt - timer.knownPlayerClockTime;
                timer.recordTimerEventForPacketDecision(false, true);
                // Only the over-budget branch takes back the charge it just added.
                if (timer.timerBalanceRealTime == before) overBudget.add(new OverBudget(seq, ahead / US, clock / US));
                if (parts.length == 3) {
                    now[0] = tickAt + Long.parseLong(parts[1]) * US;
                    playerClock.setLong(player, now[0] - Long.parseLong(parts[2]) * US);
                    timer.recordTimerEventForPacketDecision(true, false);
                }
                seq++;
            }
            return overBudget;
        } finally {
            player.onRemove();
            channel.runPendingTasks();
            channel.runScheduledPendingTasks();
            channel.finishAndReleaseAll();
        }
    }
}
