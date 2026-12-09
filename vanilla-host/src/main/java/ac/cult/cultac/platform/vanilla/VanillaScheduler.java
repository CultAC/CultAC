package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.entity.CultEntity;
import ac.cult.cultac.platform.api.scheduler.AsyncScheduler;
import ac.cult.cultac.platform.api.scheduler.EntityScheduler;
import ac.cult.cultac.platform.api.scheduler.GlobalRegionScheduler;
import ac.cult.cultac.platform.api.scheduler.PlatformScheduler;
import ac.cult.cultac.platform.api.scheduler.RegionScheduler;
import ac.cult.cultac.platform.api.scheduler.TaskHandle;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.runtime.RuntimeEnvironment;
import ac.cult.reload.host.HostEvents;
import ac.grim.grimac.api.plugin.GrimPlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The server thread, in server ticks, for global, region and entity work, as Bukkit's scheduler runs them on a
 * single-threaded server; a small daemon pool for asynchronous work. The tick queue advances on the host's tick event.
 */
public final class VanillaScheduler
        implements PlatformScheduler,
                GlobalRegionScheduler,
                EntityScheduler,
                RegionScheduler,
                AutoCloseable {
    private final PriorityQueue<Task> queue = new PriorityQueue<>();
    private final ScheduledThreadPoolExecutor async;
    private final AutoCloseable ticks;
    private final AsyncScheduler asyncView = async();
    private long tick;
    private long sequence;
    private boolean closed;

    public VanillaScheduler() {
        AtomicInteger threads = new AtomicInteger();
        async = new ScheduledThreadPoolExecutor(2, runnable -> {
            var thread = new Thread(runnable, "CultAC-async-" + threads.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        async.setRemoveOnCancelPolicy(true);
        ticks = HostEvents.subscribe(RuntimeEnvironment.host(), HostEvents.TICK, ignored -> tick());
    }

    @Override
    public @NotNull AsyncScheduler getAsyncScheduler() {
        return asyncView;
    }

    @Override
    public @NotNull GlobalRegionScheduler getGlobalRegionScheduler() {
        return this;
    }

    @Override
    public @NotNull EntityScheduler getEntityScheduler() {
        return this;
    }

    @Override
    public @NotNull RegionScheduler getRegionScheduler() {
        return this;
    }

    private void tick() {
        List<Task> due = new ArrayList<>();
        synchronized (this) {
            tick++;
            while (!queue.isEmpty() && queue.peek().due <= tick) due.add(queue.poll());
        }
        for (Task task : due) {
            if (task.cancelled) continue;
            try {
                task.run.run();
            } catch (Throwable failure) {
                ac.cult.cultac.utils.anticheat.LogUtil.warn("CultAC server task failed", failure);
            }
            if (task.period > 0 && !task.cancelled) {
                synchronized (this) {
                    if (closed) continue;
                    task.due = tick + task.period;
                    task.order = sequence++;
                    queue.add(task);
                }
            }
        }
    }

    private synchronized TaskHandle sync(Runnable run, long delayTicks, long periodTicks) {
        if (closed) throw new java.util.concurrent.RejectedExecutionException("CultAC scheduler is closed");
        var task = new Task(RuntimeEnvironment.guard(run), tick + Math.max(1, delayTicks), periodTicks, sequence++);
        queue.add(task);
        var host = RuntimeEnvironment.host();
        if (periodTicks > 0 && host != null) host.resources().track(task, () -> task.cancelled = true);
        return () -> task.cancelled = true;
    }

    private TaskHandle async(Runnable run, long delay, long period, TimeUnit unit) {
        Runnable guarded = RuntimeEnvironment.guard(run);
        ScheduledFuture<?> future = period > 0
                ? async.scheduleAtFixedRate(guarded, Math.max(0, delay), period, unit)
                : async.schedule(guarded, Math.max(0, delay), unit);
        var host = RuntimeEnvironment.host();
        if (period > 0 && host != null) host.resources().track(future, () -> future.cancel(false));
        return () -> future.cancel(false);
    }

    public TaskHandle runNow(@NotNull GrimPlugin plugin, @NotNull Runnable task) {
        return async(task, 0, 0, TimeUnit.MILLISECONDS);
    }

    public TaskHandle runDelayed(
            @NotNull GrimPlugin plugin, @NotNull Runnable task, long delay, @NotNull TimeUnit timeUnit) {
        return async(task, delay, 0, timeUnit);
    }

    public TaskHandle runAtFixedRate(
            @NotNull GrimPlugin plugin, @NotNull Runnable task, long delay, long period, @NotNull TimeUnit timeUnit) {
        if (period <= 0) throw new IllegalArgumentException("Non-positive task period");
        return async(task, delay, period, timeUnit);
    }

    /** Asynchronous, in ticks of 50 ms (the async scheduler's tick overload). */
    private TaskHandle asyncTicks(Runnable task, long initialDelayTicks, long periodTicks) {
        return async(task, initialDelayTicks * 50, periodTicks * 50, TimeUnit.MILLISECONDS);
    }

    @Override
    public TaskHandle run(@NotNull GrimPlugin plugin, @NotNull Runnable task) {
        return sync(task, 0, 0);
    }

    @Override
    public TaskHandle runDelayed(@NotNull GrimPlugin plugin, @NotNull Runnable task, long delay) {
        return sync(task, delay, 0);
    }

    @Override
    public TaskHandle runAtFixedRate(
            @NotNull GrimPlugin plugin, @NotNull Runnable task, long initialDelayTicks, long periodTicks) {
        if (periodTicks <= 0) throw new IllegalArgumentException("Non-positive task period");
        return sync(task, initialDelayTicks, periodTicks);
    }

    @Override
    public void cancel(@NotNull GrimPlugin plugin) {
        synchronized (this) {
            queue.forEach(task -> task.cancelled = true);
            queue.clear();
        }
    }

    @Override
    public void execute(
            @NotNull CultEntity entity,
            @NotNull GrimPlugin plugin,
            @NotNull Runnable run,
            @Nullable Runnable retired,
            long delay) {
        runDelayed(entity, plugin, run, retired, delay);
    }

    @Override
    public TaskHandle run(
            @NotNull CultEntity entity, @NotNull GrimPlugin plugin, @NotNull Runnable task, @Nullable Runnable retired) {
        return runDelayed(entity, plugin, task, retired, 0);
    }

    @Override
    public TaskHandle runDelayed(
            @NotNull CultEntity entity,
            @NotNull GrimPlugin plugin,
            @NotNull Runnable task,
            @Nullable Runnable retired,
            long delayTicks) {
        return sync(
                () -> {
                    if (entity.getNative() instanceof Entity nativeEntity && nativeEntity.isRemoved()) {
                        if (retired != null) retired.run();
                    } else task.run();
                },
                delayTicks,
                0);
    }

    @Override
    public void execute(
            @NotNull GrimPlugin plugin, @NotNull PlatformWorld world, int chunkX, int chunkZ, @NotNull Runnable task) {
        sync(task, 0, 0);
    }

    /** The async view: identical except that its tick-based fixed rate runs off the server thread. */
    private AsyncScheduler async() {
        return new AsyncScheduler() {
            @Override
            public TaskHandle runNow(@NotNull GrimPlugin plugin, @NotNull Runnable task) {
                return VanillaScheduler.this.runNow(plugin, task);
            }

            @Override
            public TaskHandle runDelayed(
                    @NotNull GrimPlugin plugin, @NotNull Runnable task, long delay, @NotNull TimeUnit timeUnit) {
                return VanillaScheduler.this.runDelayed(plugin, task, delay, timeUnit);
            }

            @Override
            public TaskHandle runAtFixedRate(
                    @NotNull GrimPlugin plugin,
                    @NotNull Runnable task,
                    long delay,
                    long period,
                    @NotNull TimeUnit timeUnit) {
                return VanillaScheduler.this.runAtFixedRate(plugin, task, delay, period, timeUnit);
            }

            @Override
            public TaskHandle runAtFixedRate(
                    @NotNull GrimPlugin plugin, @NotNull Runnable task, long initialDelayTicks, long periodTicks) {
                if (periodTicks <= 0) throw new IllegalArgumentException("Non-positive task period");
                return asyncTicks(task, initialDelayTicks, periodTicks);
            }

            @Override
            public void cancel(@NotNull GrimPlugin plugin) {
                VanillaScheduler.this.cancel(plugin);
            }
        };
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            queue.forEach(task -> task.cancelled = true);
            queue.clear();
        }
        try {
            ticks.close();
        } catch (Exception ignored) {
            // The relay holds nothing else of this scheduler.
        }
        async.shutdownNow();
    }

    private static final class Task implements Comparable<Task> {
        private final Runnable run;
        private final long period;
        private long due;
        private long order;
        private volatile boolean cancelled;

        private Task(Runnable run, long due, long period, long order) {
            this.run = run;
            this.due = due;
            this.period = period;
            this.order = order;
        }

        @Override
        public int compareTo(Task other) {
            int byDue = Long.compare(due, other.due);
            return byDue != 0 ? byDue : Long.compare(order, other.order);
        }
    }
}
