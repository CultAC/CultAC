package ac.cult.cultac.platform.velocity;

import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.utils.anticheat.LogUtil;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.MessageToMessageDecoder;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.jetbrains.annotations.Nullable;

/**
 * Forwards a backend's compressed frames to its client without compressing them again, when {@value
 * #ENABLED_PROPERTY} names a {@link Mode} other than off: a {@link CompressedForwarder} per Java client, a {@link
 * CompressedKeep} on its backend.
 */
final class VelocityCompressedForward {
    static final String ENABLED_PROPERTY = "cult.velocity.forwardCompressed";
    static final String COMPRESSION_DECODER = "compression-decoder";
    static final String VELOCITY_ENCODER =
            "com.velocitypowered.proxy.protocol.netty.MinecraftCompressorAndLengthEncoder";
    static final String VELOCITY_DECODER = "com.velocitypowered.proxy.protocol.netty.MinecraftCompressDecoder";
    static final String VELOCITY_JAVA_COMPRESSOR = "com.velocitypowered.natives.compression.JavaVelocityCompressor";
    static final String VELOCITY_LIBDEFLATE_COMPRESSOR =
            "com.velocitypowered.natives.compression.LibdeflateVelocityCompressor";
    static final String VELOCITY_NATIVES = "com.velocitypowered.natives.util.Natives";
    static final String VELOCITY_PRECONDITIONS = "com.velocitypowered.proxy.protocol.util.NettyPreconditions";
    static final String VELOCITY_QUIET_EXCEPTION = "com.velocitypowered.proxy.util.except.QuietDecoderException";

    private final ProxyServer proxy;
    private final Object plugin;
    private final Function<Player, Channel> channels;
    private final Class<?> encoderClass;
    private final Class<?> decoderClass;
    private final Compressors compressors;
    // Every decoder a keep links to is exactly decoderClass, so its handles are this one set.
    private final @Nullable CompressedKeep.Decode decode;
    private final AtomicBoolean[] warned = new AtomicBoolean[Refusal.values().length];
    private volatile Method inFlightMethod;
    private static volatile @Nullable MethodHandle thresholdGetter;
    private static volatile @Nullable MethodHandle decoderThresholdGetter;
    private static volatile @Nullable MethodHandle limiterGetter;
    private static volatile @Nullable MethodHandle encoderCompressorGetter;
    private static volatile @Nullable MethodHandle decoderCompressorGetter;
    private static volatile @Nullable MethodHandle disposedGetter;
    private static volatile @Nullable MethodHandle inflateMethod;
    private boolean listening;

    VelocityCompressedForward(ProxyServer proxy, Object plugin, Function<Player, Channel> channels, Codecs codecs) {
        this.proxy = proxy;
        this.plugin = plugin;
        this.channels = channels;
        this.encoderClass = codecs.encoder();
        this.decoderClass = codecs.decoder();
        this.compressors = codecs.compressors();
        this.decode = decode(decoderClass);
        for (int i = 0; i < warned.length; i++) warned[i] = new AtomicBoolean();
    }

    /**
     * Null unless {@value #ENABLED_PROPERTY} is {@code true} or {@code trusted-backends}; nothing is installed then.
     * {@code trusted-backends} assumes each backend sends exactly one zlib stream per compressed frame; on a libdeflate
     * frame whose body ends in the packet's Adler-32, bytes a backend sends after the stream may reach the client,
     * where a strict reader rejects the frame.
     */
    static @Nullable VelocityCompressedForward fromSystemProperties(
            ProxyServer proxy, Object plugin, Function<Player, Channel> channels) {
        ClassLoader loader = proxy.getClass().getClassLoader();
        return fromSystemProperties(
                proxy, plugin, channels, mode -> Codecs.resolve(loader, mode), () -> Selection.of(loader));
    }

    /**
     * {@link #fromSystemProperties(ProxyServer, Object, Function)} over {@code resolver} and the compressor factory
     * {@code selection} reports; {@code true} forwards only when that is Velocity's Java compressor's.
     */
    static @Nullable VelocityCompressedForward fromSystemProperties(
            ProxyServer proxy,
            Object plugin,
            Function<Player, Channel> channels,
            Function<Mode, @Nullable Codecs> resolver,
            Supplier<Selection> selection) {
        String value = System.getProperty(ENABLED_PROPERTY);
        Mode mode = Mode.of(value);
        if (mode == Mode.OFF) return null;
        if (mode == null) {
            LogUtil.warn("Unknown value '" + value + "' of " + ENABLED_PROPERTY + "; compressed frames are not"
                    + " forwarded");
            return null;
        }
        if (!CompressedForwarder.supported()) {
            LogUtil.warn("Cannot read the handler order, the pipelines' leak detection or the executor a handler was"
                    + " added with of this netty; compressed frames are not forwarded");
            return null;
        }
        Codecs codecs = resolver.apply(mode);
        if (codecs == null) {
            LogUtil.warn("Cannot find Velocity's compression classes; compressed frames are not forwarded");
            return null;
        }
        if (mode == Mode.ONE_STREAM) {
            Selection selected = selection.get();
            if (selected == Selection.LIBDEFLATE) {
                LogUtil.warn("Velocity compresses with libdeflate, whose frames " + ENABLED_PROPERTY + "=true does not"
                        + " forward; compressed frames are not forwarded");
                return null;
            }
            if (selected != Selection.JAVA) {
                LogUtil.warn("Cannot tell which compressor Velocity selected, and " + ENABLED_PROPERTY + "=true"
                        + " forwards only its Java compressor's frames; compressed frames are not forwarded");
                return null;
            }
        }
        return new VelocityCompressedForward(proxy, plugin, channels, codecs);
    }

    /** The compressor factory Velocity selected, by identity with each compressor's {@code FACTORY}. */
    enum Selection {
        JAVA,
        LIBDEFLATE,
        /** Neither factory, or one that cannot be read. */
        UNKNOWN;

        /** The selection {@code loader}'s Velocity reports, or {@link #UNKNOWN} when any part cannot be read. */
        static Selection of(@Nullable ClassLoader loader) {
            try {
                return of(
                        Class.forName(VELOCITY_NATIVES, true, loader)
                                .getField("compress")
                                .get(null),
                        Class.forName(VELOCITY_JAVA_COMPRESSOR, true, loader)
                                .getField("FACTORY")
                                .get(null),
                        Class.forName(VELOCITY_LIBDEFLATE_COMPRESSOR, true, loader)
                                .getField("FACTORY")
                                .get(null));
            } catch (Throwable failure) {
                return UNKNOWN;
            }
        }

        /** Which of {@code java} and {@code libdeflate} the supplier {@code factories} returns, by identity. */
        static Selection of(@Nullable Object factories, @Nullable Object java, @Nullable Object libdeflate) {
            if (!(factories instanceof Supplier<?> supplier)) return UNKNOWN;
            Object selected;
            try {
                selected = supplier.get();
            } catch (Throwable failure) {
                return UNKNOWN;
            }
            if (selected == null) return UNKNOWN;
            if (selected == java) return JAVA;
            if (selected == libdeflate) return LIBDEFLATE;
            return UNKNOWN;
        }
    }

    /** The values of {@value #ENABLED_PROPERTY}, ignoring case; any other value is off. */
    enum Mode {
        /** Unset or {@code false}. */
        OFF("false"),
        /** {@code true}: frames whose body Velocity's Java compressor reads to its end. */
        ONE_STREAM("true"),
        /** {@code trusted-backends}: those, and frames libdeflate inflates whose body ends in the packet's Adler-32. */
        TRUSTED_BACKENDS("trusted-backends");

        final String value;

        Mode(String value) {
            this.value = value;
        }

        /** The mode {@code value} names, {@link #OFF} when it is null, or null when it names none. */
        static @Nullable Mode of(@Nullable String value) {
            if (value == null) return OFF;
            for (Mode mode : values()) if (mode.value.equalsIgnoreCase(value)) return mode;
            return null;
        }
    }

    /** The compression encoder, decoder and compressor classes the forwarding handlers accept, by identity. */
    record Codecs(Class<?> encoder, Class<?> decoder, Compressors compressors) {
        /** Velocity's four classes as {@code loader} resolves them, under {@code mode}, or null when one cannot be. */
        static @Nullable Codecs resolve(@Nullable ClassLoader loader, Mode mode) {
            try {
                return new Codecs(
                        Class.forName(VELOCITY_ENCODER, false, loader),
                        Class.forName(VELOCITY_DECODER, false, loader),
                        new Compressors(
                                Class.forName(VELOCITY_JAVA_COMPRESSOR, false, loader),
                                Class.forName(VELOCITY_LIBDEFLATE_COMPRESSOR, false, loader),
                                mode));
            } catch (ClassNotFoundException | LinkageError failure) {
                return null;
            }
        }
    }

    /**
     * Velocity's two compressor classes: {@code java} consumes the input it inflates and deflates, {@code libdeflate}
     * reads and writes through memory addresses; {@code mode} says whose frames are forwarded.
     */
    record Compressors(Class<?> java, Class<?> libdeflate, Mode mode) {
        /** Whether {@code compressor}'s class is exactly one of the two classes. */
        boolean accepts(@Nullable Object compressor) {
            return is(compressor, java) || is(compressor, libdeflate);
        }

        /** Whether {@code mode} forwards frames that {@code compressor} inflates and encodes. */
        boolean forwards(@Nullable Object compressor) {
            return is(compressor, java) || (mode == Mode.TRUSTED_BACKENDS && is(compressor, libdeflate));
        }

        /** Whether {@code compressor}'s class is exactly {@code type}. */
        static boolean is(@Nullable Object compressor, Class<?> type) {
            return compressor != null && compressor.getClass() == type;
        }
    }

    synchronized void listen() {
        if (listening) return;
        listening = true;
        proxy.getEventManager().register(plugin, this);
    }

    String describe() {
        return "Forwarding backends' compressed frames to clients (" + ENABLED_PROPERTY + "=" + compressors.mode().value
                + ")";
    }

    synchronized void close() {
        if (!listening) return;
        listening = false;
        proxy.getEventManager().unregisterListener(plugin, this);
    }

    /**
     * Installs the forwarder on a Java client's channel, on that channel's loop, after Cult's encoder; a refusal's
     * warning runs as one task on that loop, after the read that installs or the write that refuses.
     */
    void installClient(CultConnection connection, VelocityConnectionAdapter adapter, Player player) {
        Channel channel = connection.channel();
        if (connection.owner() != channel.eventLoop()) return;
        var pipeline = channel.pipeline();
        var forwarder = install(pipeline, encoderClass, decoderClass, compressors, refusal -> {
            // The forwarder hands its client-untrusted refusal to this loop already.
            if (refusal == Refusal.CLIENT_UNTRUSTED) refused(refusal);
            else deferred(channel, () -> refused(refusal)).run();
        });
        if (forwarder == null) return;
        adapter.compressedForwarder(forwarder);
        schedule(
                channel,
                decoderClass,
                compressors,
                decode,
                () -> player.getCurrentServer().orElse(null),
                this::refused);
    }

    /** Logs the first refusal of each kind, once across every loop; nothing the logger throws leaves this method. */
    void refused(Refusal refusal) {
        if (!warned[refusal.ordinal()].compareAndSet(false, true)) return;
        try {
            LogUtil.warn(refusal.warning);
        } catch (Throwable failure) {
        }
    }

    /**
     * Hands {@code warning} to {@code channel}'s loop as a task, which runs after the read or write that raises it; a
     * task the loop does not take is dropped, and nothing the hand-off throws leaves this method.
     */
    static Runnable deferred(Channel channel, Runnable warning) {
        return () -> {
            try {
                channel.eventLoop().execute(warning);
            } catch (Throwable failure) {
            }
        };
    }

    /** A getter bound to {@code encoder}'s {@code int threshold} when it is exactly of {@code encoderClass}, or null. */
    static @Nullable MethodHandle thresholdReader(@Nullable Object encoder, Class<?> encoderClass) {
        if (encoder == null || encoder.getClass() != encoderClass) return null;
        try {
            Class<?> type = encoder.getClass();
            MethodHandle getter = thresholdGetter;
            if (getter == null || getter.type().parameterType(0) != type) {
                getter = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                        .findGetter(type, "threshold", int.class);
                thresholdGetter = getter;
            }
            return getter.bindTo(encoder);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return null;
        }
    }

    /** A getter bound to {@code decoder}'s {@code packetLimiter} field, typed {@code ()Object}, or null. */
    static @Nullable MethodHandle limiterReader(Object decoder) {
        try {
            Class<?> type = decoder.getClass();
            MethodHandle getter = limiterGetter;
            if (getter == null || getter.type().parameterType(0) != type) {
                Class<?> field = type.getDeclaredField("packetLimiter").getType();
                getter = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                        .findGetter(type, "packetLimiter", field)
                        .asType(MethodType.methodType(Object.class, type));
                limiterGetter = getter;
            }
            return getter.bindTo(decoder);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return null;
        }
    }

    /** A getter bound to {@code decoder}'s {@code int threshold}, or null. */
    static @Nullable MethodHandle decoderThresholdReader(Object decoder) {
        try {
            Class<?> type = decoder.getClass();
            MethodHandle getter = decoderThresholdGetter;
            if (getter == null || getter.type().parameterType(0) != type) {
                getter = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                        .findGetter(type, "threshold", int.class);
                decoderThresholdGetter = getter;
            }
            return getter.bindTo(decoder);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return null;
        }
    }

    /**
     * The limiter's {@code account(int)}, {@code checkFrame} and quiet-exception constructor handles that a decode of
     * decoder class {@code type} completes with, resolved through its loader; null when one cannot be bound.
     */
    static @Nullable CompressedKeep.Decode decode(Class<?> type) {
        try {
            ClassLoader loader = type.getClassLoader();
            Class<?> limiter = type.getDeclaredField("packetLimiter").getType();
            Class<?> preconditions = Class.forName(VELOCITY_PRECONDITIONS, false, loader);
            Class<?> quiet = Class.forName(VELOCITY_QUIET_EXCEPTION, false, loader);
            if (!DecoderException.class.isAssignableFrom(quiet)) return null;
            MethodHandle account = MethodHandles.privateLookupIn(limiter, MethodHandles.lookup())
                    .findVirtual(limiter, "account", MethodType.methodType(boolean.class, int.class))
                    .asType(MethodType.methodType(boolean.class, Object.class, int.class));
            MethodHandle check = MethodHandles.privateLookupIn(preconditions, MethodHandles.lookup())
                    .findStatic(
                            preconditions,
                            "checkFrame",
                            MethodType.methodType(void.class, boolean.class, String.class, Object.class, Object.class));
            MethodHandle constructor = MethodHandles.privateLookupIn(quiet, MethodHandles.lookup())
                    .findConstructor(quiet, MethodType.methodType(void.class, String.class))
                    .asType(MethodType.methodType(DecoderException.class, String.class));
            return new CompressedKeep.Decode(account, check, constructor);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            return null;
        }
    }

    /**
     * The keep's handles for {@code decoder}, whose limiter {@code limiter} reads, with its class's {@link #decode}
     * handles {@code decode}, when its compressor is of a class whose frames {@code compressors} forwards, or null.
     */
    static CompressedKeep.Codec codec(
            Object decoder,
            @Nullable MethodHandle limiter,
            Compressors compressors,
            @Nullable CompressedKeep.Decode decode) {
        MethodHandle compressorReader = compressorReader(decoder, false);
        MethodHandle threshold = decoderThresholdReader(decoder);
        if (limiter == null || compressorReader == null || threshold == null || decode == null) return null;
        try {
            Object compressor = (Object) compressorReader.invokeExact();
            if (!compressors.forwards(compressor)) return null;
            Class<?> type = compressor.getClass();
            MethodHandle inflate = inflateMethod;
            if (inflate == null || inflate.type().parameterType(0) != type) {
                inflate = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                        .findVirtual(
                                type,
                                "inflate",
                                MethodType.methodType(void.class, ByteBuf.class, ByteBuf.class, int.class));
                inflateMethod = inflate;
            }
            boolean address = Compressors.is(compressor, compressors.libdeflate());
            return new CompressedKeep.Codec(decoder, threshold, limiter, inflate.bindTo(compressor), address, decode);
        } catch (Throwable failure) {
            return null;
        }
    }

    /**
     * The forwarder installed from its loop on a registered channel, in a pipeline that touches no message, directly
     * after an encoder exactly of {@code encoderClass} on the channel's loop, with a decoder exactly of {@code
     * decoderClass} sharing an open compressor of a class whose frames {@code compressors} forwards, or null.
     */
    static @Nullable CompressedForwarder install(
            ChannelPipeline pipeline, Class<?> encoderClass, Class<?> decoderClass, Compressors compressors) {
        return install(pipeline, encoderClass, decoderClass, compressors, refusal -> {});
    }

    /** As {@link #install}; {@code refused} hears why a present encoder receives no forwarder. */
    static @Nullable CompressedForwarder install(
            ChannelPipeline pipeline,
            Class<?> encoderClass,
            Class<?> decoderClass,
            Compressors compressors,
            Consumer<Refusal> refused) {
        return install(pipeline, encoderClass, decoderClass, compressors, CompressedKeep.NETTY_ALLOCATORS, refused);
    }

    /**
     * As {@link #install}; the forwarder forwards only under a client allocator {@code trustedAllocators} accepts, and
     * {@code refused} also hears the first write it refuses.
     */
    static @Nullable CompressedForwarder install(
            ChannelPipeline pipeline,
            Class<?> encoderClass,
            Class<?> decoderClass,
            Compressors compressors,
            Predicate<ByteBufAllocator> trustedAllocators,
            Consumer<Refusal> refused) {
        // Netty leaves a context added off its loop pending, and passes over its handler until the loop runs the add.
        if (!CompressedForwarder.supported()
                || !pipeline.channel().eventLoop().inEventLoop()
                || pipeline.get(CompressedForwarder.NAME) != null) return null;
        ChannelHandlerContext encoder = pipeline.context(CompressedForwarder.COMPRESSION_ENCODER);
        if (encoder == null) return null;
        if (CompressedForwarder.touches(pipeline)) {
            refused.accept(Refusal.LEAK_DETECTION);
            return null;
        }
        MethodHandle threshold = thresholdReader(encoder.handler(), encoderClass);
        if (threshold == null) {
            refused.accept(Refusal.THRESHOLD);
            return null;
        }
        ChannelHandlerContext decoder = pipeline.context(COMPRESSION_DECODER);
        if (decoder == null || decoder.handler().getClass() != decoderClass) {
            refused.accept(Refusal.DECODER);
            return null;
        }
        // An encoder added with an executor of its own keeps it on any loop the channel is registered on later.
        if (CompressedForwarder.ownExecutor(encoder) != null
                || encoder.executor() != pipeline.channel().eventLoop()
                || decoder.executor() != pipeline.channel().eventLoop()
                || !CompressedForwarder.onLoop(pipeline)) {
            refused.accept(Refusal.EXECUTOR);
            return null;
        }
        Object compressor = sharedCompressor(encoder.handler(), decoder.handler(), compressors);
        MethodHandle disposed = compressor == null ? null : disposedReader(compressor);
        if (disposed == null) {
            refused.accept(Refusal.COMPRESSOR);
            return null;
        }
        // Velocity creates every connection's compressor from one factory, so a backend's is of the client's class.
        if (!compressors.forwards(compressor)) {
            refused.accept(Refusal.LIBDEFLATE);
            return null;
        }
        boolean consume = Compressors.is(compressor, compressors.java());
        var forwarder = new CompressedForwarder(
                threshold,
                encoder,
                decoder,
                consume,
                compressors.mode().value,
                disposed,
                compressor,
                trustedAllocators,
                deferred(pipeline.channel(), () -> refused.accept(Refusal.CLIENT_UNTRUSTED)));
        if (forwarder.threshold() < 0) {
            refused.accept(Refusal.THRESHOLD);
            return null;
        }
        Refusal refusal = null;
        boolean unregistered = false;
        // The touch check admits only netty's pipeline class or a subclass, whose final mutators hold this monitor.
        synchronized (pipeline) {
            if (!CompressedForwarder.onLoop(pipeline)) {
                refusal = Refusal.EXECUTOR;
            } else {
                try {
                    pipeline.addAfter(CompressedForwarder.COMPRESSION_ENCODER, CompressedForwarder.NAME, forwarder);
                    ChannelHandlerContext added = pipeline.context(forwarder);
                    if (added == null
                            || added.isRemoved()
                            || encoder.isRemoved()
                            || !CompressedForwarder.follows(added, encoder)) refusal = Refusal.CHANGED;
                } catch (RuntimeException failure) {
                    refusal = Refusal.CHANGED;
                }
                // A handler in the pipeline when its channel reads registered sees that registration's unregistration.
                if (refusal == null && !forwarder.onClientLoop()) unregistered = true;
                if (refusal != null || unregistered) CompressedForwarder.remove(pipeline, forwarder);
            }
        }
        if (unregistered) return null;
        if (refusal != null) {
            refused.accept(refusal);
            return null;
        }
        return forwarder;
    }

    /**
     * The one compressor {@code encoder} and {@code decoder} hold, each read through its own getter, when it is exactly
     * of one of {@code compressors}' classes and its {@code disposed} flag reads false, or null.
     */
    static @Nullable Object sharedCompressor(Object encoder, Object decoder, Compressors compressors) {
        MethodHandle encoderReader = compressorReader(encoder, true);
        MethodHandle decoderReader = compressorReader(decoder, false);
        if (encoderReader == null || decoderReader == null) return null;
        try {
            Object compressor = (Object) encoderReader.invokeExact();
            if (compressor == null
                    || compressor != (Object) decoderReader.invokeExact()
                    || !compressors.accepts(compressor)) return null;
            MethodHandle disposed = disposedReader(compressor);
            return disposed != null && !(boolean) disposed.invokeExact() ? compressor : null;
        } catch (Throwable failure) {
            return null;
        }
    }

    /** A getter bound to {@code compressor}'s {@code boolean disposed} field, typed {@code ()boolean}, or null. */
    static @Nullable MethodHandle disposedReader(Object compressor) {
        try {
            Class<?> type = compressor.getClass();
            MethodHandle getter = disposedGetter;
            if (getter == null || getter.type().parameterType(0) != type) {
                getter = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                        .findGetter(type, "disposed", boolean.class);
                disposedGetter = getter;
            }
            return getter.bindTo(compressor);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return null;
        }
    }

    /** A getter bound to {@code codec}'s {@code compressor} field, typed {@code ()Object}, or null; cached per role. */
    static @Nullable MethodHandle compressorReader(Object codec, boolean encoder) {
        try {
            Class<?> type = codec.getClass();
            MethodHandle getter = encoder ? encoderCompressorGetter : decoderCompressorGetter;
            if (getter == null || getter.type().parameterType(0) != type) {
                Class<?> field = type.getDeclaredField("compressor").getType();
                getter = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                        .findGetter(type, "compressor", field)
                        .asType(MethodType.methodType(Object.class, type));
                if (encoder) encoderCompressorGetter = getter;
                else decoderCompressorGetter = getter;
            }
            return getter.bindTo(codec);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return null;
        }
    }

    /** {@code encoder}'s threshold, as {@code reader}, a {@link #thresholdReader} bound to it, reads it. */
    static int encoderThreshold(Object encoder, MethodHandle reader) throws Throwable {
        return encoder.getClass() == EncoderThreshold.TYPE
                ? (int) EncoderThreshold.GETTER.invokeExact(encoder)
                : (int) reader.invokeExact();
    }

    /** {@code decoder}'s threshold, as {@code reader}, a {@link #decoderThresholdReader} bound to it, reads it. */
    static int decoderThreshold(Object decoder, MethodHandle reader) throws Throwable {
        return decoder.getClass() == DecoderThreshold.TYPE
                ? (int) DecoderThreshold.GETTER.invokeExact(decoder)
                : (int) reader.invokeExact();
    }

    /** {@code compressor}'s disposed flag, as {@code reader}, a {@link #disposedReader} bound to it, reads it. */
    static boolean disposed(Object compressor, MethodHandle reader) throws Throwable {
        return compressor.getClass() == Disposed.TYPE
                ? (boolean) Disposed.GETTER.invokeExact(compressor)
                : (boolean) reader.invokeExact();
    }

    /** A getter for an object of its declaring class, typed with an {@code Object} receiver, or null. */
    private static @Nullable MethodHandle erased(@Nullable MethodHandle getter) {
        return getter == null ? null : getter.asType(getter.type().changeParameterType(0, Object.class));
    }

    // The getters resolved before a holder's first use, as constants the JIT inlines; an object of another class reads
    // through its own bound getter.
    private static final class EncoderThreshold {
        private static final @Nullable MethodHandle GETTER;
        private static final @Nullable Class<?> TYPE;

        static {
            MethodHandle getter = thresholdGetter;
            GETTER = erased(getter);
            TYPE = getter == null ? null : getter.type().parameterType(0);
        }
    }

    private static final class DecoderThreshold {
        private static final @Nullable MethodHandle GETTER;
        private static final @Nullable Class<?> TYPE;

        static {
            MethodHandle getter = decoderThresholdGetter;
            GETTER = erased(getter);
            TYPE = getter == null ? null : getter.type().parameterType(0);
        }
    }

    private static final class Disposed {
        private static final @Nullable MethodHandle GETTER;
        private static final @Nullable Class<?> TYPE;

        static {
            MethodHandle getter = disposedGetter;
            GETTER = erased(getter);
            TYPE = getter == null ? null : getter.type().parameterType(0);
        }
    }

    /**
     * Why {@link #install} gives no forwarder to a client with a compression encoder, why a forwarder disables, or why
     * a backend's keep holds no frames.
     */
    enum Refusal {
        /** The encoder is not of the accepted class, or its threshold cannot be read. */
        THRESHOLD("Cannot read a client's compression threshold; its frames are compressed by Velocity"),
        /** The client has no compression decoder of the accepted class. */
        DECODER("A client's compression decoder is not Velocity's; its frames are compressed by Velocity"),
        /**
         * The encoder was added with an executor of its own, or the encoder, the decoder or another handler runs on an
         * executor other than the client channel's event loop.
         */
        EXECUTOR("A client's compression encoder was added with an executor of its own, or it, its decoder or another"
                + " handler runs off its channel's event loop; its frames are compressed by Velocity"),
        /**
         * The encoder and the decoder do not hold one open compressor of Velocity's classes, or either compressor
         * cannot be read.
         */
        COMPRESSOR("A client's compression encoder and decoder do not share one open Velocity compressor; its frames"
                + " are compressed by Velocity"),
        /** The shared compressor is libdeflate's and the mode forwards only Java compressors' frames. */
        LIBDEFLATE("Velocity compresses with libdeflate, whose frames are forwarded only when " + ENABLED_PROPERTY
                + " is trusted-backends; frames are compressed by Velocity"),
        /** After the insert, the encoder is not the validated one or the forwarder does not directly follow it. */
        CHANGED("A client's compression encoder is not where the forwarder expects it after the insert; its frames are"
                + " compressed by Velocity"),
        /**
         * The client's pipeline was built with netty's leak detection enabled, is not netty's pipeline class or a
         * subclass of it, or how it was built cannot be read.
         */
        LEAK_DETECTION("A client's pipeline was built with Netty's leak detection enabled, or is not Netty's own"
                + " pipeline; its frames are compressed by Velocity"),
        /**
         * Netty's leak detection is enabled, or the backend's allocator or netty's leak detector is not of netty's own
         * classes; the keep unlinks.
         */
        UNTRUSTED("Netty's leak detection is enabled, or a backend's allocator or leak detector is not netty's own; its"
                + " frames are compressed by Velocity"),
        /**
         * Netty's leak detection is enabled, or a client's allocator or netty's leak detector is not of netty's own
         * classes; the forwarder disables.
         */
        CLIENT_UNTRUSTED(
                "Netty's leak detection is enabled, or a client's allocator or leak detector is not netty's own;"
                        + " its frames are framed and compressed by Velocity");

        final String warning;

        Refusal(String warning) {
            this.warning = warning;
        }
    }

    /**
     * Removes the forwarder, whose {@code handlerRemoved} ends its backend link on the loop the client is registered
     * on at the removal; runs on the client's loop or its packet owner.
     */
    static void uninstall(Channel client) {
        var pipeline = client.pipeline();
        if (pipeline.get(CompressedForwarder.NAME) instanceof CompressedForwarder forwarder) {
            CompressedForwarder.remove(pipeline, forwarder);
        }
    }

    @Subscribe(async = false)
    public void connected(ServerConnectedEvent event) {
        Player player = event.getPlayer();
        RegisteredServer server = event.getServer();
        Channel client = client(player);
        if (client == null) return;
        // Velocity resumes the backend's reads with a task it queues on this loop after every handler returns.
        schedule(
                client,
                decoderClass,
                compressors,
                decode,
                () -> {
                    Object inFlight = inFlight(player);
                    return inFlight instanceof ServerConnection connection && connection.getServer() == server
                            ? inFlight
                            : null;
                },
                this::refused);
    }

    @Subscribe(async = false)
    public void postConnected(ServerPostConnectEvent event) {
        Player player = event.getPlayer();
        Channel client = client(player);
        if (client != null)
            schedule(
                    client,
                    decoderClass,
                    compressors,
                    decode,
                    () -> player.getCurrentServer().orElse(null),
                    this::refused);
    }

    private @Nullable Channel client(Player player) {
        try {
            return channels.apply(player);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    /**
     * Links the client's forwarder, on the client's loop, to the backend {@code server} names when the task runs; a
     * task that runs while the client is unregistered or on another loop, or that the loop does not take, does nothing,
     * and nothing the hand-off throws leaves this method.
     */
    private static void schedule(
            Channel client,
            Class<?> decoderClass,
            Compressors compressors,
            @Nullable CompressedKeep.Decode decode,
            Supplier<Object> server,
            Consumer<Refusal> refused) {
        try {
            client.eventLoop().execute(() -> {
                // A task queued on a loop can run after the client has left it.
                if (!client.isRegistered() || !client.eventLoop().inEventLoop()) return;
                if (!(client.pipeline().get(CompressedForwarder.NAME) instanceof CompressedForwarder forwarder)) return;
                Channel backend;
                try {
                    Object connection = server.get();
                    backend = connection == null ? null : VelocityBackendChannels.channel(connection);
                } catch (RuntimeException failure) {
                    forwarder.linkStatus("lookup-failed");
                    return;
                }
                if (backend != null) link(forwarder, client, backend, decoderClass, compressors, decode, refused);
            });
        } catch (Throwable failure) {
        }
    }

    private @Nullable Object inFlight(Player player) {
        try {
            Method method = inFlightMethod;
            if (method == null) inFlightMethod = method = player.getClass().getMethod("getConnectionInFlight");
            return method.invoke(player);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return null;
        }
    }

    /** Links {@code forwarder} to {@code backend}; runs on the client's loop. */
    static void link(
            CompressedForwarder forwarder,
            Channel client,
            Channel backend,
            Class<?> decoderClass,
            Compressors compressors) {
        link(forwarder, client, backend, decoderClass, compressors, decode(decoderClass), refusal -> {});
    }

    /**
     * As {@link #link}; {@code decode} holds the {@link #decode} handles of {@code decoderClass}, and {@code refused}
     * hears why the backend's keep holds no frames.
     */
    static void link(
            CompressedForwarder forwarder,
            Channel client,
            Channel backend,
            Class<?> decoderClass,
            Compressors compressors,
            @Nullable CompressedKeep.Decode decode,
            Consumer<Refusal> refused) {
        if (forwarder.disabled || !client.isActive()) return;
        if (backend.eventLoop() != client.eventLoop()) {
            forwarder.unlink();
            forwarder.linkStatus("loop");
            return;
        }
        if (!backend.isActive()) {
            forwarder.linkStatus("backend-inactive");
            return;
        }
        place(
                forwarder,
                client.pipeline(),
                backend,
                decoderClass,
                compressors,
                decode,
                CompressedKeep.NETTY_ALLOCATORS,
                refused);
    }

    /**
     * Places the keep, in a registered backend's pipeline that touches no message, before the backend's decoder exactly
     * of {@code decoderClass} holding a compressor of one of {@code compressors}' classes; one loop for both.
     */
    static void place(
            CompressedForwarder forwarder,
            ChannelPipeline client,
            Channel backend,
            Class<?> decoderClass,
            Compressors compressors) {
        place(forwarder, client, backend, decoderClass, compressors, CompressedKeep.NETTY_ALLOCATORS);
    }

    /** As {@link #place}; the keep holds frames only under an allocator {@code trustedAllocators} accepts. */
    static void place(
            CompressedForwarder forwarder,
            ChannelPipeline client,
            Channel backend,
            Class<?> decoderClass,
            Compressors compressors,
            Predicate<ByteBufAllocator> trustedAllocators) {
        place(forwarder, client, backend, decoderClass, compressors, trustedAllocators, refusal -> {});
    }

    /** As {@link #place}; {@code refused} hears each read whose trust check refuses, which unlinks the keep. */
    static void place(
            CompressedForwarder forwarder,
            ChannelPipeline client,
            Channel backend,
            Class<?> decoderClass,
            Compressors compressors,
            Predicate<ByteBufAllocator> trustedAllocators,
            Consumer<Refusal> refused) {
        place(forwarder, client, backend, decoderClass, compressors, decode(decoderClass), trustedAllocators, refused);
    }

    /** As {@link #place}; {@code decode} holds the {@link #decode} handles of {@code decoderClass}, or is null. */
    static void place(
            CompressedForwarder forwarder,
            ChannelPipeline client,
            Channel backend,
            Class<?> decoderClass,
            Compressors compressors,
            @Nullable CompressedKeep.Decode decode,
            Predicate<ByteBufAllocator> trustedAllocators,
            Consumer<Refusal> refused) {
        if (forwarder.disabled || forwarder.linkedTo(backend)) return;
        forwarder.unlink();
        var pipeline = backend.pipeline();
        ChannelHandlerContext decoder = pipeline.context(COMPRESSION_DECODER);
        if (decoder == null) {
            forwarder.linkStatus("backend-uncompressed");
            return;
        }
        if (CompressedForwarder.touches(pipeline)) {
            forwarder.linkStatus(CompressedKeep.LEAK_DETECTION);
            return;
        }
        Object handler = decoder.handler();
        if (handler.getClass() != decoderClass
                || !(handler instanceof MessageToMessageDecoder<?>)
                || !CompressedKeep.supported()) {
            forwarder.linkStatus("backend-decoder");
            return;
        }
        if (CompressedForwarder.ownExecutor(decoder) != null
                || decoder.executor() != pipeline.channel().eventLoop()
                || !CompressedForwarder.onLoop(pipeline)) {
            forwarder.linkStatus("backend-executor");
            return;
        }
        MethodHandle limiter = limiterReader(handler);
        if (CompressedKeep.limited(limiter)) {
            forwarder.linkStatus(CompressedKeep.LIMITED);
            return;
        }
        if (decode == null) {
            forwarder.linkStatus("backend-decoder");
            return;
        }
        CompressedKeep.Codec codec = codec(handler, limiter, compressors, decode);
        if (codec == null) {
            forwarder.linkStatus("backend-compressor");
            return;
        }
        if (!CompressedForwarder.adjacent(client)) {
            forwarder.disable("adjacency");
            return;
        }
        if (pipeline.get(CompressedKeep.NAME) != null) {
            forwarder.linkStatus("backend-occupied");
            return;
        }
        var keep = new CompressedKeep(
                forwarder, trustedAllocators, deferred(backend, () -> refused.accept(Refusal.UNTRUSTED)));
        ChannelHandlerContext keepContext;
        // The touch check admits only netty's pipeline class or a subclass, whose final mutators hold this monitor.
        synchronized (pipeline) {
            if (!CompressedForwarder.onLoop(pipeline)) {
                forwarder.linkStatus("backend-executor");
                return;
            }
            try {
                pipeline.addBefore(COMPRESSION_DECODER, CompressedKeep.NAME, keep);
            } catch (RuntimeException failure) {
                forwarder.linkStatus("backend-install-failed");
                keep.markEnded();
                CompressedForwarder.remove(pipeline, keep);
                return;
            }
            keepContext = pipeline.context(keep);
            if (keepContext == null
                    || keepContext.isRemoved()
                    || decoder.isRemoved()
                    || !CompressedForwarder.follows(decoder, keepContext)) {
                forwarder.linkStatus("backend-adjacency");
                keep.markEnded();
                CompressedForwarder.remove(pipeline, keep);
                return;
            }
            // A handler in the pipeline when its channel reads registered sees that registration's unregistration.
            boolean registered = backend.isRegistered();
            if (!registered || !backend.eventLoop().inEventLoop()) {
                forwarder.linkStatus(registered ? "loop" : CompressedKeep.UNREGISTERED);
                keep.markEnded();
                CompressedForwarder.remove(pipeline, keep);
                return;
            }
        }
        keep.attach(keepContext, decoder, codec);
        forwarder.link(backend, keep);
    }
}
