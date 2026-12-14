package com.aegisguard.testkit;

import com.aegisguard.scheduler.AegisScheduler;
import org.bukkit.entity.Entity;

import java.util.ArrayDeque;
import java.util.Queue;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link AegisScheduler} test doubles (#135). The real class is final and
 * bound to a running plugin, so tests use a Mockito mock whose dispatch
 * methods either run the task inline ({@link #immediate()}) or queue it for
 * a manual {@link Queued#drain()} — both report {@code ACCEPTED}.
 */
public final class ImmediateScheduler {

    private ImmediateScheduler() { }

    /** A scheduler that executes every submitted task synchronously. */
    public static AegisScheduler immediate() {
        return build(null);
    }

    /** A scheduler that queues tasks; {@link Queued#drain()} runs them. */
    public static Queued queued() {
        Queue<Runnable> tasks = new ArrayDeque<>();
        return new Queued(build(tasks), tasks);
    }

    private static AegisScheduler build(Queue<Runnable> sink) {
        AegisScheduler scheduler = mock(AegisScheduler.class);
        when(scheduler.isAccepting()).thenReturn(true);
        when(scheduler.runGlobal(any(Runnable.class))).thenAnswer(inv -> dispatch(inv.getArgument(0), sink));
        // The retired callback is nullable — callers like OfflinePlayers.resume
        // pass null, and any(Runnable.class) would not match it.
        when(scheduler.runEntity(any(Entity.class), any(Runnable.class), nullable(Runnable.class)))
                .thenAnswer(inv -> dispatch(inv.getArgument(1), sink));
        when(scheduler.runEntityLater(any(Entity.class), any(Runnable.class), nullable(Runnable.class), anyLong()))
                .thenAnswer(inv -> dispatch(inv.getArgument(1), sink));
        when(scheduler.runAt(any(org.bukkit.Location.class), any(Runnable.class)))
                .thenAnswer(inv -> dispatch(inv.getArgument(1), sink));
        when(scheduler.runAsync(any(Runnable.class))).thenAnswer(inv -> dispatch(inv.getArgument(0), sink));
        when(scheduler.runGlobalLater(any(Runnable.class), anyLong()))
                .thenAnswer(inv -> dispatch(inv.getArgument(0), sink));
        return scheduler;
    }

    private static AegisScheduler.DispatchResult dispatch(Runnable task, Queue<Runnable> sink) {
        if (sink != null) {
            sink.add(task);
        } else {
            task.run();
        }
        return AegisScheduler.DispatchResult.ACCEPTED;
    }

    /** The mock plus its pending-task queue. */
    public static final class Queued {
        private final AegisScheduler scheduler;
        private final Queue<Runnable> tasks;

        private Queued(AegisScheduler scheduler, Queue<Runnable> tasks) {
            this.scheduler = scheduler;
            this.tasks = tasks;
        }

        public AegisScheduler scheduler() {
            return scheduler;
        }

        public int pending() {
            return tasks.size();
        }

        /** Runs every queued task in submission order; returns how many ran. */
        public int drain() {
            int ran = tasks.size();
            while (!tasks.isEmpty()) {
                tasks.poll().run();
            }
            return ran;
        }
    }
}
