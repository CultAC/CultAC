package ac.cult.cultac.network.routing;

import ac.cult.cultac.network.NetworkPlayer;
import ac.cult.cultac.network.NetworkRouting;
import ac.cult.cultac.network.routing.NetworkPlatform.OnlinePlayer;
import ac.cult.cultac.network.routing.RemoteCommands.Commands;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.cultac.utils.anticheat.LogThrottle;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.reload.api.HostContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

/**
 * This instance's network routing: the roster of every instance, handlers per message type, and messages to one
 * instance, to every other instance, or to this instance's engine generations over the in-process bus. Messages for
 * this instance never reach the broker and need no transport. Only the current generation publishes the roster: a
 * full snapshot every {@value #ROSTER_PERIOD_MILLIS} ms and, at most every {@value #DELTA_PERIOD_MILLIS} ms, one delta
 * with the joins, quits, backend switches, brand and shown-name changes reported since the last roster message, the
 * last report per player winning, or with a change in the servers verbose staff here cover or in this instance's
 * state, which every roster message lists with its role and build for network commands, or with records new to the
 * shared settings ({@link NetSettings}), which a full snapshot lists in full. Every generation of one host reports
 * into one shared map that only the current generation takes from, so a report made on a superseded generation rides
 * the current one's next roster message. The generation that drew the last roster number sends an empty snapshot when
 * it stops. The generations of one host check that they are current, draw the number and publish one at a time,
 * holding the shared counter's lock. At most {@value #MAX_QUEUED_MESSAGES} received messages of
 * {@value #MAX_QUEUED_BYTES} bytes in all wait to be read; the rest are dropped.
 */
public final class NetworkService implements NetworkRouting {
    /** In a roster's verbose servers: every server, players on no known server included. */
    public static final String EVERY_SERVER = "*";

    static final long ROSTER_PERIOD_MILLIS = 60_000;
    static final long DELTA_PERIOD_MILLIS = 2_000;
    static final long SWEEP_PERIOD_MILLIS = 1_000;
    static final int MAX_QUEUED_MESSAGES = 4096;
    static final long MAX_QUEUED_BYTES = 16L * 1024 * 1024;
    static final long STALE_WARNING_NANOS = TimeUnit.MINUTES.toNanos(5);
    /** The host-shared {@code AtomicLong} each roster message's number is drawn from, seeded with the wall clock. */
    static final String ROSTER_ORDER_KEY = "cultac.network.roster-order";
    /** The host-shared {@code String} naming this JVM in roster messages, to tell a duplicate instance id. */
    static final String NONCE_KEY = "cultac.network.nonce";
    /**
     * The host-shared {@code Map<UUID, String[]>} of each player reported since the last roster message: {@code {name,
     * server, brand}} for a join, switch, brand or shown-name change and an empty array for a quit. Generations load
     * their own classes, so it holds JDK types only. Past {@value #MAX_PENDING_REPORTS} players it holds only
     * {@link #FULL_ROSTER}, which the next delta turns into a full roster.
     */
    static final String REPORTS_KEY = "cultac.network.reports";

    static final int MAX_PENDING_REPORTS = 10_000;
    static final UUID FULL_ROSTER = new UUID(0L, 0L);

    private static final AtomicLong UNHOSTED_ROSTER_ORDER = new AtomicLong(System.currentTimeMillis());
    private static final String UNHOSTED_NONCE = UUID.randomUUID().toString();

    @FunctionalInterface
    public interface Registration extends AutoCloseable {
        @Override
        void close();
    }

    private final NetworkSettings settings;
    private final NetworkPlatform platform;
    private final @Nullable HostContext host;
    private final String instanceId;
    private final @Nullable MessageTransport transport;
    private final EnvelopeCodec codec;
    private final LongSupplier clock;
    /** Runs the roster tick; null schedules none. */
    private final @Nullable ScheduledExecutorService scheduler;
    /** Reads received messages in arrival order; null reads them on the caller's thread. */
    private final @Nullable ExecutorService receiver;

    private final String directChannel;
    private final String broadcastChannel;
    /** The direct channel with the instance id left off. */
    private final String channelPrefix;

    private final RosterCache roster = new RosterCache();
    private final Map<String, List<MessageHandler>> handlers = new ConcurrentHashMap<>();
    /** Also the lock the host's generations hold from a roster message's current check until it is sent. */
    private final AtomicLong rosterOrder;

    private final String nonce;

    private final Backlog inbox;
    private final LogThrottle badSignatures = new LogThrottle();
    private final LogThrottle staleDrops = new LogThrottle(STALE_WARNING_NANOS, System::nanoTime);
    private final AtomicBoolean rosterTooLarge = new AtomicBoolean();
    private final AtomicBoolean brandsLeftOut = new AtomicBoolean();
    private final AtomicBoolean shownLeftOut = new AtomicBoolean();
    private final AtomicBoolean duplicateId = new AtomicBoolean();
    private final RemoteCommands commands;
    private final NetCommands.Local netLocal;
    private final NetCommands netCommands;
    private final NetSettings netSettings;
    private final PlayerSearchNetwork searches;
    private volatile Function<UUID, Map<String, List<String>>> searchDetails = ignored -> Map.of();
    private final Map<String, Function<UUID, Map<String, List<String>>>> searchProviders;
    private volatile Function<UUID, @Nullable String> shownNames = ignored -> null;
    private final Map<String, Function<UUID, @Nullable String>> shownProviders;

    private @Nullable InProcessBus bus;
    private volatile boolean running;
    private volatile Supplier<Set<String>> verbose = Set::of;
    /** The verbose servers the last roster message listed; guarded by {@link #rosterOrder}. */
    private Set<String> verboseSent = Set.of();
    /** The state the last roster message listed; guarded by {@link #rosterOrder}. */
    private RosterCache.@Nullable State stateSent;
    /** The shared settings' records as the last roster message left them; guarded by {@link #rosterOrder}. */
    private Set<NetSettings.Record> settingsSent = Set.of();
    /** The last roster number this generation drew; guarded by {@link #rosterOrder}. */
    private long rosterDrawn = Long.MIN_VALUE;
    /** The {@value #REPORTS_KEY} map, a local one without a host; guarded by itself. */
    private final Map<UUID, String[]> reports;

    NetworkService(
            NetworkSettings settings,
            NetworkPlatform platform,
            @Nullable HostContext host,
            String instanceId,
            byte @Nullable [] key,
            @Nullable MessageTransport transport,
            LongSupplier clock,
            @Nullable ScheduledExecutorService scheduler,
            @Nullable ExecutorService receiver,
            LogThrottle dropWarnings,
            Commands commands,
            NetCommands.Local netLocal) {
        this.searches = new PlayerSearchNetwork(this, clock);
        this.settings = settings;
        this.platform = platform;
        this.host = host;
        this.searchProviders = host == null ? new ConcurrentHashMap<>() : sharedSearchProviders(host);
        this.shownProviders = host == null ? new ConcurrentHashMap<>() : sharedShownProviders(host);
        this.instanceId = instanceId;
        this.transport = transport;
        this.clock = clock;
        this.scheduler = scheduler;
        this.receiver = receiver;
        this.codec = new EnvelopeCodec(
                key, instanceId, this::knownType, new SharedClaims(host, "envelope/" + UUID.randomUUID(), clock));
        this.directChannel = NetworkSettings.channel(key, instanceId);
        this.broadcastChannel = NetworkSettings.channel(key, NetworkSettings.ALL);
        this.channelPrefix = NetworkSettings.channel(key, "");
        this.rosterOrder = host == null
                ? UNHOSTED_ROSTER_ORDER
                : (AtomicLong) host.shared(ROSTER_ORDER_KEY, () -> new AtomicLong(System.currentTimeMillis()));
        this.nonce = host == null
                ? UNHOSTED_NONCE
                : (String) host.shared(NONCE_KEY, () -> UUID.randomUUID().toString());
        this.reports = host == null ? new LinkedHashMap<>() : sharedReports(host);
        this.inbox = new Backlog(
                "Dropped a received network message: " + MAX_QUEUED_MESSAGES + " messages or "
                        + MAX_QUEUED_BYTES / (1024 * 1024) + " MB are already waiting",
                MAX_QUEUED_MESSAGES,
                MAX_QUEUED_BYTES,
                dropWarnings);
        this.commands = new RemoteCommands(this, clock, commands, host);
        this.commands.register();
        this.netLocal = netLocal;
        this.netCommands = new NetCommands(this, clock, netLocal, host);
        this.netCommands.register();
        this.netSettings = new NetSettings(this, clock, netLocal, host);
        this.netSettings.register();
        this.netSettings.listen(netCommands::settingsChanged);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, String[]> sharedReports(HostContext host) {
        return (Map<UUID, String[]>) host.shared(REPORTS_KEY, () -> new LinkedHashMap<UUID, String[]>());
    }

    /** A service for {@code settings}, without a transport and with one error logged when they cannot start one. */
    static NetworkService create(NetworkSettings settings, NetworkPlatform platform, @Nullable HostContext host) {
        String instanceId = settings.resolveInstanceId(platform::redisBungeeId, platform::address);
        if (NetCommands.reserved(instanceId))
            LogUtil.warn("This instance's id " + instanceId + " is also a /cult net target; network commands reach it"
                    + " as id:" + instanceId);
        byte[] key = settings.resolveSecret(platform.defaultSecret());
        Redaction redaction = Redaction.of(settings);
        MessageTransport transport = transport(settings, platform, instanceId, key, redaction);
        ScheduledExecutorService scheduler = null;
        ExecutorService receiver = null;
        if (transport != null) {
            LogUtil.info("Network routing over " + transport.name() + " as instance " + instanceId + ", signing with "
                    + keySource(settings, platform) + ", on channels " + NetworkSettings.channel(key, "") + "*");
            scheduler = Executors.newSingleThreadScheduledExecutor(daemon("CultAC network"));
            RuntimeEnvironment.track(scheduler, scheduler::shutdownNow);
            receiver = Executors.newSingleThreadExecutor(daemon("CultAC network receiver"));
            RuntimeEnvironment.track(receiver, receiver::shutdownNow);
        }
        return new NetworkService(
                settings,
                platform,
                host,
                instanceId,
                key,
                transport,
                System::currentTimeMillis,
                scheduler,
                receiver,
                new LogThrottle(),
                RemoteCommands.CULT,
                NetCommands.CULT);
    }

    /** Where the signing key came from, for the start line; instances that name different sources may disagree. */
    private static String keySource(NetworkSettings settings, NetworkPlatform platform) {
        if (!settings.secret().isEmpty()) return "network.secret";
        byte[] platformSecret = platform.defaultSecret();
        if (platformSecret != null && platformSecret.length > 0)
            return platform.proxy() ? "the proxy's forwarding secret" : "the forwarding secret in paper-global.yml";
        return "a key derived from the network." + settings.type() + " credentials";
    }

    private static ThreadFactory daemon(String name) {
        return task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private static @Nullable MessageTransport transport(
            NetworkSettings settings,
            NetworkPlatform platform,
            String instanceId,
            byte @Nullable [] key,
            Redaction redaction) {
        String name = settings.transport();
        if (NetworkSettings.NONE.equals(name)) return null;
        if (name == null) {
            LogUtil.error("Network routing off: network.type is not one of " + NetworkSettings.ACCEPTED);
            return null;
        }
        String invalid = NetworkSettings.invalidInstanceId(instanceId);
        if (invalid != null) {
            LogUtil.error("Network routing off: the instance id \"" + instanceId + "\" cannot name a channel because "
                    + invalid + "; set network.instance-id");
            return null;
        }
        if (key == null) {
            LogUtil.error("Cross-server features are off: CultAC has nothing to sign its messages with. Set a password"
                    + " (or a NATS token) on your Redis or NATS server, or run behind Velocity with modern"
                    + " forwarding.");
            return null;
        }
        try {
            MessageTransport transport = switch (name) {
                case NetworkSettings.REDIS ->
                    new RedisTransport(settings.redis(), redaction, RedisTransport.Timings.DEFAULT);
                case NetworkSettings.NATS -> new NatsTransport(settings.nats(), redaction, NatsTransport.NATS);
                default -> platform.redisBungee();
            };
            if (transport == null)
                LogUtil.error("Network routing off: network.type is redisbungee, but RedisBungee is not installed on"
                        + " this proxy or cannot be reached");
            return transport;
        } catch (IllegalArgumentException invalidSetting) {
            LogUtil.error("Network routing off: " + redaction.redact(invalidSetting.getMessage()));
            return null;
        }
    }

    synchronized void start() {
        if (running) return;
        running = true;
        bus = InProcessBus.join(host, text -> enqueue(text, false, true));
        if (transport != null) {
            transport.start(
                    List.of(directChannel, broadcastChannel),
                    (channel, text) -> enqueue(text, channel.equals(broadcastChannel), false));
            netSettings.start();
            publishRoster();
        }
        if (scheduler != null) {
            scheduler.scheduleAtFixedRate(
                    this::tick, ROSTER_PERIOD_MILLIS, ROSTER_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
            scheduler.scheduleAtFixedRate(
                    this::sendDelta, DELTA_PERIOD_MILLIS, DELTA_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
            scheduler.scheduleAtFixedRate(
                    this::sweepCommands, SWEEP_PERIOD_MILLIS, SWEEP_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Leaves the bus, its reports left for the current generation; the generation that drew the last roster number says
     * goodbye, as being current cannot tell.
     */
    void stop() {
        stop(Runnable::run);
    }

    /** As {@link #stop()}, closing the transport, which may wait for its backlog, on {@code closing}. */
    synchronized void stop(Executor closing) {
        if (!running) return;
        running = false;
        if (bus != null) bus.leave();
        if (transport != null) {
            synchronized (rosterOrder) {
                if (host == null || rosterOrder.get() == rosterDrawn)
                    publish(
                            NetworkSettings.ALL,
                            RosterCache.TYPE,
                            rosterBody(List.of(), true, List.of(), Set.of(), null, List.of()));
            }
            closing.execute(transport::close);
        }
        if (scheduler != null) scheduler.shutdownNow();
        if (receiver != null) receiver.shutdownNow();
        commands.close();
        netCommands.close();
        netSettings.close();
        searches.close();
        if (host != null) searchProviders.remove(host.generationId(), searchDetails);
        if (host != null) shownProviders.remove(host.generationId(), shownNames);
    }

    NetworkSettings settings() {
        return settings;
    }

    public String transportName() {
        return transport == null ? NetworkSettings.NONE : transport.name();
    }

    /** Adds a handler for messages of {@code type}; a type no handler takes is dropped on arrival. */
    public Registration on(String type, MessageHandler handler) {
        handlers.computeIfAbsent(type, ignored -> new CopyOnWriteArrayList<>()).add(handler);
        return () -> handlers.computeIfPresent(type, (ignored, list) -> {
            list.remove(handler);
            return list.isEmpty() ? null : list;
        });
    }

    /** Sends {@code body} to {@code instance}, over the bus for this one; false when nothing could carry it. */
    public boolean send(String instance, String type, JsonObject body) {
        if (instance.equals(instanceId)) return sendLocal(type, body);
        if (!running) return false;
        return publish(instance, type, body);
    }

    /** Sends {@code body} to every other instance; false without a transport. */
    public boolean broadcast(String type, JsonObject body) {
        return send(NetworkSettings.ALL, type, body);
    }

    /** Sends {@code body} to every engine generation on this instance, this one included. */
    public boolean sendLocal(String type, JsonObject body) {
        InProcessBus bus = this.bus;
        if (!running || bus == null) return false;
        bus.send(codec.encode(Envelope.create(type, instanceId, instanceId, clock.getAsLong(), body)));
        return true;
    }

    /**
     * Has each roster message list the {@code wanted} servers: those whose players staff here with verbose on cover,
     * {@link #EVERY_SERVER} for all of them. A delta goes out when the list changes.
     */
    public void verbose(Supplier<Set<String>> wanted) {
        verbose = wanted;
    }

    /** The servers whose players the verbose staff on instances heard from lately cover. */
    public Set<String> peersWantVerbose() {
        return roster.verbose(clock.getAsLong());
    }

    /** Reports a join or a backend switch here. Any thread. */
    public void playerChanged(OnlinePlayer player) {
        report(player.uuid(), new String[] {player.name(), player.server(), player.brand()});
    }

    /** Reports {@code brand} as {@code uuid}'s client brand while the platform lists them online here. Any thread. */
    public void brandChanged(UUID uuid, @Nullable String brand) {
        if (transport == null) return;
        for (OnlinePlayer player : platform.onlinePlayers()) {
            if (player.uuid().equals(uuid)) {
                report(uuid, new String[] {player.name(), player.server(), brand});
                return;
            }
        }
    }

    /**
     * Reports a change of the name {@code uuid}'s own client lists them under, which the next roster message reads
     * from the providers, while the platform lists them online here. Any thread.
     */
    public void shownNameChanged(UUID uuid) {
        if (transport == null) return;
        for (OnlinePlayer player : platform.onlinePlayers()) {
            if (player.uuid().equals(uuid)) {
                report(uuid, new String[] {player.name(), player.server(), player.brand()});
                return;
            }
        }
    }

    /** Reports a quit here. Any thread. */
    public void playerLeft(UUID uuid) {
        report(uuid, new String[0]);
    }

    private void report(UUID uuid, String[] report) {
        if (transport == null) return;
        synchronized (reports) {
            if (!running || reports.containsKey(FULL_ROSTER)) return;
            if (reports.size() >= MAX_PENDING_REPORTS && !reports.containsKey(uuid)) {
                reports.clear();
                reports.put(FULL_ROSTER, new String[0]);
                return;
            }
            reports.put(uuid, report);
        }
    }

    void tick() {
        try {
            roster.expire(clock.getAsLong());
            if (!running) return;
            netSettings.tick();
            publishRoster();
        } catch (RuntimeException failure) {
            LogUtil.warn("Network roster update failed", failure);
        }
    }

    /** Sends what was reported since the last roster message as one delta, when it changes anything. */
    void sendDelta() {
        if (transport == null) return;
        try {
            synchronized (rosterOrder) {
                if (!running || !current()) return;
                boolean full;
                synchronized (reports) {
                    full = reports.containsKey(FULL_ROSTER);
                }
                if (full) {
                    publishRoster();
                    return;
                }
                List<OnlinePlayer> changed = new ArrayList<>();
                List<UUID> left = new ArrayList<>();
                synchronized (reports) {
                    for (Map.Entry<UUID, String[]> report : reports.entrySet()) {
                        String[] player = report.getValue();
                        if (player.length == 0) left.add(report.getKey());
                        else changed.add(withShown(new OnlinePlayer(report.getKey(), player[0], player[1], player[2])));
                    }
                    reports.clear();
                }
                Set<String> wanted = Set.copyOf(verbose.get());
                RosterCache.State state = state();
                List<NetSettings.Record> records = netSettings.records();
                List<NetSettings.Record> fresh = new ArrayList<>();
                for (NetSettings.Record record : records) {
                    if (!settingsSent.contains(record)) fresh.add(record);
                }
                if (changed.isEmpty()
                        && left.isEmpty()
                        && wanted.equals(verboseSent)
                        && Objects.equals(state, stateSent)
                        && fresh.isEmpty()) return;
                verboseSent = wanted;
                stateSent = state;
                settingsSent = Set.copyOf(records);
                publish(NetworkSettings.ALL, RosterCache.TYPE, rosterBody(changed, false, left, wanted, state, fresh));
            }
        } catch (RuntimeException failure) {
            LogUtil.warn("Network roster update failed", failure);
        }
    }

    private void drainReports() {
        synchronized (reports) {
            reports.clear();
        }
    }

    /** Whether this generation answers for the instance: no host runs others, or the host names it current. */
    boolean current() {
        return host == null || host.current();
    }

    /** Whether this generation answers for {@code player}: it holds them, or no generation does and it is current. */
    boolean answers(UUID player) {
        return switch (platform.holder(player)) {
            case THIS -> true;
            case OTHER -> false;
            case NONE -> current();
        };
    }

    /** Whether {@code player} is online on this instance, whichever generation holds them. */
    boolean online(UUID player) {
        for (OnlinePlayer each : platform.onlinePlayers()) {
            if (each.uuid().equals(player)) return true;
        }
        return false;
    }

    @Nullable
    Object remoteSenderBase() {
        return platform.remoteSenderBase();
    }

    NetworkPlatform platform() {
        return platform;
    }

    /** Whether this instance is a proxy. */
    boolean proxy() {
        return platform.proxy();
    }

    /** The other instances heard from lately, as their rosters describe them. */
    List<RosterCache.Instance> instances() {
        return roster.instances(clock.getAsLong());
    }

    NetCommands netCommands() {
        return netCommands;
    }

    NetSettings netSettings() {
        return netSettings;
    }

    void sweepCommands() {
        try {
            commands.sweep();
        } catch (RuntimeException failure) {
            LogUtil.warn("Network command timeout check failed", failure);
        }
    }

    /** Publishes a full snapshot, which covers every report so far; one made while it is taken rides the next delta. */
    private void publishRoster() {
        if (transport == null) return;
        synchronized (rosterOrder) {
            if (!running || !current()) return;
            drainReports();
            Set<String> wanted = Set.copyOf(verbose.get());
            List<OnlinePlayer> players = new ArrayList<>();
            for (OnlinePlayer player : platform.onlinePlayers()) players.add(withShown(player));
            RosterCache.State state = state();
            List<NetSettings.Record> records = netSettings.records();
            verboseSent = wanted;
            stateSent = state;
            settingsSent = Set.copyOf(records);
            publish(
                    NetworkSettings.ALL,
                    RosterCache.TYPE,
                    rosterBody(players, true, List.of(), wanted, state, records));
        }
    }

    /**
     * A roster body with this instance's role, build, {@code state} and the shared settings' {@code records}, and the
     * next number drawn; called holding {@link #rosterOrder}.
     */
    private JsonObject rosterBody(
            Collection<OnlinePlayer> players,
            boolean full,
            Collection<UUID> left,
            Set<String> wanted,
            RosterCache.@Nullable State state,
            List<NetSettings.Record> records) {
        JsonObject body = RosterCache.body(players, full, left, wanted, nonce);
        if (!records.isEmpty()) body.add(NetSettings.SETTINGS, NetSettings.json(records));
        body.addProperty(RosterCache.ROLE, platform.proxy() ? RosterCache.PROXY : RosterCache.SERVER);
        try {
            body.addProperty(RosterCache.BUILD, netLocal.build());
        } catch (RuntimeException unknown) {
            // The roster goes out without the build.
        }
        if (state != null) body.add(RosterCache.STATE, state.toJson());
        rosterDrawn = rosterOrder.incrementAndGet();
        body.addProperty(RosterCache.ORDER, rosterDrawn);
        return body;
    }

    /** This instance's state for the roster; null when it cannot be read now. */
    private RosterCache.@Nullable State state() {
        try {
            return netLocal.state(platform).withBackends(backends());
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    /** The backend servers this instance answers for: on a proxy each one registered with it, else its own id. */
    List<String> backends() {
        if (!platform.proxy()) return List.of(instanceId);
        Set<String> names = new TreeSet<>();
        for (String name : platform.backends()) {
            if (name != null && RosterCache.backendName(name)) names.add(name);
            if (names.size() >= RosterCache.MAX_LISTED) break;
        }
        return List.copyOf(names);
    }

    private boolean publish(String to, String type, JsonObject body) {
        MessageTransport transport = this.transport;
        if (transport == null) return false;
        String text = codec.encode(Envelope.create(type, instanceId, to, clock.getAsLong(), body));
        JsonObject sent = body;
        if (EnvelopeCodec.utf8Length(text) > EnvelopeCodec.MAX_BYTES
                && type.equals(RosterCache.TYPE)
                && body.has(RosterCache.BRANDS)) {
            JsonObject withoutBrands = body.deepCopy();
            withoutBrands.remove(RosterCache.BRANDS);
            sent = withoutBrands;
            text = codec.encode(Envelope.create(type, instanceId, to, clock.getAsLong(), withoutBrands));
            if (EnvelopeCodec.utf8Length(text) <= EnvelopeCodec.MAX_BYTES && brandsLeftOut.compareAndSet(false, true))
                LogUtil.warn("Network roster sent without client brands: "
                        + platform.onlinePlayers().size()
                        + " players with their brands do not fit in " + EnvelopeCodec.MAX_BYTES + " bytes; other"
                        + " instances do not see the brands of this instance's players");
        }
        if (EnvelopeCodec.utf8Length(text) > EnvelopeCodec.MAX_BYTES
                && type.equals(RosterCache.TYPE)
                && sent.has(RosterCache.SHOWN)) {
            JsonObject withoutShown = sent.deepCopy();
            withoutShown.remove(RosterCache.SHOWN);
            sent = withoutShown;
            text = codec.encode(Envelope.create(type, instanceId, to, clock.getAsLong(), withoutShown));
            if (EnvelopeCodec.utf8Length(text) <= EnvelopeCodec.MAX_BYTES && shownLeftOut.compareAndSet(false, true))
                LogUtil.warn("Network roster sent without shown names: "
                        + platform.onlinePlayers().size()
                        + " players with their shown names do not fit in " + EnvelopeCodec.MAX_BYTES + " bytes;"
                        + " other instances do not find this instance's players by the names they are listed under");
        }
        if (EnvelopeCodec.utf8Length(text) > EnvelopeCodec.MAX_BYTES
                && type.equals(RosterCache.TYPE)
                && sent.has(NetSettings.SETTINGS)) {
            JsonObject withoutSettings = sent.deepCopy();
            JsonObject settings = new JsonObject();
            settings.add(NetSettings.SETTINGS, withoutSettings.remove(NetSettings.SETTINGS));
            publish(to, NetSettings.STATE, settings);
            text = codec.encode(Envelope.create(type, instanceId, to, clock.getAsLong(), withoutSettings));
        }
        if (EnvelopeCodec.utf8Length(text) > EnvelopeCodec.MAX_BYTES) {
            if (!type.equals(RosterCache.TYPE))
                LogUtil.warn("Network message of type " + type + " not sent: it is over " + EnvelopeCodec.MAX_BYTES
                        + " bytes");
            else if (rosterTooLarge.compareAndSet(false, true))
                LogUtil.warn("Network roster not sent: "
                        + platform.onlinePlayers().size()
                        + " players do not fit in " + EnvelopeCodec.MAX_BYTES + " bytes; other instances cannot route"
                        + " commands to them");
            return false;
        }
        transport.publish(to.equals(NetworkSettings.ALL) ? broadcastChannel : channelPrefix + to, text);
        return true;
    }

    private void enqueue(String text, boolean broadcast, boolean local) {
        if (!running) return;
        int size = EnvelopeCodec.utf8Length(text);
        if (size > EnvelopeCodec.MAX_BYTES) return;
        ExecutorService receiver = this.receiver;
        if (receiver == null) {
            receive(text, broadcast, local);
            return;
        }
        if (!inbox.admit(size)) return;
        try {
            receiver.execute(() -> {
                try {
                    receive(text, broadcast, local);
                } finally {
                    inbox.release(size);
                }
            });
        } catch (RejectedExecutionException stopped) {
            inbox.release(size);
        }
    }

    void receive(String text, boolean broadcast, boolean local) {
        long now = clock.getAsLong();
        EnvelopeCodec.Result result = codec.decode(text, broadcast, local, now);
        Envelope envelope = result.envelope();
        if (result.drop() != null || envelope == null) {
            dropped(result.drop(), envelope, now);
            return;
        }
        if (!local && !envelope.from().equals(instanceId)) {
            boolean appeared = roster.heardAt(envelope.from(), now) == Long.MIN_VALUE;
            if (envelope.type().equals(RosterCache.TYPE)) roster.apply(envelope.from(), envelope.body(), now);
            else roster.heard(envelope.from(), now);
            if (appeared) netSettings.appeared(envelope.from(), envelope.type());
        }
        for (MessageHandler handler : handlers.getOrDefault(envelope.type(), List.of())) {
            try {
                handler.handle(envelope);
            } catch (RuntimeException failure) {
                LogUtil.warn(
                        "Network message of type " + envelope.type() + " from " + envelope.from() + " failed", failure);
            }
        }
    }

    private void dropped(EnvelopeCodec.@Nullable Drop drop, @Nullable Envelope envelope, long now) {
        if (drop == EnvelopeCodec.Drop.BAD_SIGNATURE)
            badSignatures.warn(
                    "bad-signature",
                    "Dropped a network message with a bad signature: something that can publish on this network's"
                            + " broker channels does not hold its signing key",
                    null);
        if (envelope == null) return;
        if (drop == EnvelopeCodec.Drop.STALE)
            staleDrops.warn(
                    "stale:" + envelope.from(),
                    "Dropping network messages from " + envelope.from() + ": its clock is " + (envelope.ts() - now)
                            + " ms off this instance's, more than " + EnvelopeCodec.MAX_SKEW_MILLIS
                            + " ms; sync the clocks",
                    null);
        else if (drop == EnvelopeCodec.Drop.UNKNOWN_TYPE)
            LogUtil.debug("Dropped a network message of unknown type " + envelope.type() + " from " + envelope.from());
        else if (drop == EnvelopeCodec.Drop.OWN_BROADCAST
                && envelope.type().equals(RosterCache.TYPE)
                && envelope.body().get(RosterCache.NONCE) instanceof JsonPrimitive other
                && !other.getAsString().equals(nonce)
                && duplicateId.compareAndSet(false, true))
            LogUtil.warn("Another instance uses this instance's id " + instanceId
                    + "; give each instance its own network.instance-id");
    }

    private boolean knownType(String type) {
        return type.equals(RosterCache.TYPE) || handlers.containsKey(type);
    }

    @Override
    public boolean enabled() {
        return running && transport != null;
    }

    @Override
    public String instanceId() {
        return instanceId;
    }

    @Override
    public Optional<NetworkPlayer> locate(String nameOrUuid) {
        UUID uuid = uuid(nameOrUuid);
        for (OnlinePlayer player : platform.onlinePlayers()) {
            if (matches(player.uuid(), player.name(), uuid, nameOrUuid)) return Optional.of(local(player));
        }
        long now = clock.getAsLong();
        NetworkPlayer found = null;
        long foundHeard = Long.MIN_VALUE;
        for (NetworkPlayer player : roster.players(now)) {
            if (!matches(player.uuid(), player.name(), uuid, nameOrUuid)) continue;
            long heard = roster.heardAt(player.instance(), now);
            if (found == null || heard > foundHeard) {
                found = player;
                foundHeard = heard;
            }
        }
        return Optional.ofNullable(found);
    }

    boolean onlineElsewhere(UUID player) {
        return roster.lists(player, clock.getAsLong());
    }

    @Override
    public Collection<NetworkPlayer> roster() {
        long now = clock.getAsLong();
        Map<UUID, NetworkPlayer> players = new LinkedHashMap<>();
        Map<UUID, Long> heard = new HashMap<>();
        for (NetworkPlayer player : roster.players(now)) {
            long at = roster.heardAt(player.instance(), now);
            Long previous = heard.get(player.uuid());
            if (previous == null || at > previous) {
                players.put(player.uuid(), player);
                heard.put(player.uuid(), at);
            }
        }
        for (OnlinePlayer player : platform.onlinePlayers()) players.put(player.uuid(), local(player));
        return List.copyOf(players.values());
    }

    @Override
    public List<NetworkPlayer> listedAs(String name) {
        Map<UUID, NetworkPlayer> found = new LinkedHashMap<>();
        List<NetworkPlayer> players = new ArrayList<>();
        for (OnlinePlayer player : platform.onlinePlayers()) players.add(local(player));
        players.addAll(roster.players(clock.getAsLong()));
        for (NetworkPlayer player : players) {
            if (player.shown() != null && player.shown().equalsIgnoreCase(name))
                found.putIfAbsent(player.uuid(), player);
        }
        return List.copyOf(found.values());
    }

    /**
     * Runs {@code line} here when this generation answers for {@code where}, else on the generation or instance that
     * does. A command forwarded here is never forwarded again.
     */
    @Override
    public CompletableFuture<Boolean> run(Sender sender, String line, NetworkPlayer where) {
        return run(sender, line, where, null);
    }

    @Override
    public CompletableFuture<Boolean> run(Sender sender, String line, NetworkPlayer where, @Nullable String shown) {
        if (where.instance().equals(instanceId) && answers(where.uuid())) return commands.runHere(sender, line, where);
        if (sender instanceof RemoteCommandSource forwarded) {
            forwarded.targetLeft();
            return CompletableFuture.completedFuture(false);
        }
        return commands.forward(sender, line, where, shown);
    }

    @Override
    public boolean otherGeneration(UUID player) {
        return platform.holder(player) == NetworkPlatform.Holder.OTHER;
    }

    public void searchDetails(Function<UUID, Map<String, List<String>>> provider) {
        searchDetails = provider;
        if (host != null) searchProviders.put(host.generationId(), provider);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Function<UUID, Map<String, List<String>>>> sharedSearchProviders(HostContext host) {
        return (Map<String, Function<UUID, Map<String, List<String>>>>)
                host.shared("cultac.network.search-providers", ConcurrentHashMap::new);
    }

    private Map<String, List<String>> details(UUID uuid) {
        Map<String, List<String>> found = searchDetails.apply(uuid);
        if (!found.isEmpty()) return found;
        for (var provider : searchProviders.values()) {
            found = provider.apply(uuid);
            if (!found.isEmpty()) return found;
        }
        return Map.of();
    }

    /**
     * Gives each roster message the name {@code provider} says a player here is listed under on their own client, null
     * when it holds none; the providers of this host's other generations answer for the players they hold.
     */
    public void shownNames(Function<UUID, @Nullable String> provider) {
        shownNames = provider;
        if (host != null) shownProviders.put(host.generationId(), provider);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Function<UUID, @Nullable String>> sharedShownProviders(HostContext host) {
        return (Map<String, Function<UUID, @Nullable String>>)
                host.shared("cultac.network.shown-providers", ConcurrentHashMap::new);
    }

    private @Nullable String shown(UUID uuid) {
        String found = shownNames.apply(uuid);
        if (found != null) return found;
        for (var provider : shownProviders.values()) {
            found = provider.apply(uuid);
            if (found != null) return found;
        }
        return null;
    }

    private OnlinePlayer withShown(OnlinePlayer player) {
        return new OnlinePlayer(player.uuid(), player.name(), player.server(), player.brand(), shown(player.uuid()));
    }

    List<NetworkPlayer> searchPlayers() {
        return platform.onlinePlayers().stream()
                .map(p -> new NetworkPlayer(p.uuid(), p.name(), instanceId, p.server(), p.brand(), details(p.uuid())))
                .toList();
    }

    @Override
    public CompletableFuture<SearchResult> search(String query) {
        return searches.search(query, Sender.CONSOLE_UUID.toString());
    }

    @Override
    public CompletableFuture<SearchResult> search(String query, UUID sender) {
        return searches.search(query, sender.toString());
    }

    private NetworkPlayer local(OnlinePlayer player) {
        return new NetworkPlayer(
                player.uuid(),
                player.name(),
                instanceId,
                player.server(),
                player.brand(),
                Map.of(),
                shown(player.uuid()));
    }

    private static boolean matches(UUID playerUuid, String name, @Nullable UUID uuid, String query) {
        return uuid != null ? uuid.equals(playerUuid) : name.equalsIgnoreCase(query);
    }

    private static @Nullable UUID uuid(String nameOrUuid) {
        try {
            return UUID.fromString(nameOrUuid);
        } catch (IllegalArgumentException notUuid) {
            return null;
        }
    }
}
