package dev.starbeam.engine.runtime;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Single-writer asynchronous runtime for one domain (docs/04):
 * bounded queue -> Structure Worker -> atomic PublishedState -> freshness-gated queries.
 *
 * <p>This implementation provides the full lifecycle contract (STARTING/REBUILDING/RUNNING/
 * RESYNCING/FAILED/CLOSED, accepted/applied revisions, PENDING/Unavailable/Current, fence on
 * queue overflow, full-baseline resync) around the existing {@link SealEngine}. Engine reads are
 * synchronized on the engine and validated against the published revision; it is a lock-guarded
 * single-writer view rather than a deep copy-on-write snapshot (see IMPLEMENTATION.md §6).</p>
 */
public final class StarbeamRuntime implements AutoCloseable {
    public enum Status {STARTING, REBUILDING, RUNNING, RESYNCING, FAILED, CLOSED}

    public enum SubmitStatus {ACCEPTED, OVERLOADED, REJECTED}

    public static final class SubmitResult {
        public final SubmitStatus status;
        public final long revision;
        public final String cause;
        public final CompletableFuture<SealEngine.BatchResult> future;

        SubmitResult(SubmitStatus status, long revision, String cause,
                     CompletableFuture<SealEngine.BatchResult> future) {
            this.status = status;
            this.revision = revision;
            this.cause = cause;
            this.future = future;
        }
    }

    private sealed interface Cmd permits Cmd.Apply, Cmd.Resync {
        long generation();

        long revision();

        record Apply(List<EngineChange> changes, long revision, long generation,
                     CompletableFuture<SealEngine.BatchResult> future) implements Cmd {
        }

        record Resync(SealEngine newEngine, long epoch, String policyVersion, long revision,
                      long generation, CompletableFuture<Long> future) implements Cmd {
        }
    }

    public record PublishedState(long revision, long epoch, String policyVersion, SealEngine engine,
                                 long publishedAtNanos) {
    }

    private final Object lock = new Object();
    private final ArrayBlockingQueue<Cmd> queue;
    private final Thread worker;
    private final long queueCapacity;
    private volatile Status status = Status.STARTING;
    private volatile SealEngine engine;
    private volatile long epoch;
    private volatile String policyVersion;
    private volatile long acceptedRevision;
    private volatile long appliedRevision;
    private volatile PublishedState published;
    private volatile boolean closed;
    private volatile String lastFailure;
    private long generation;
    private long totalBatches;
    private long totalOverloads;
    private long totalResyncs;
    private long totalApplyNanos;
    private long lastApplyNanos;
    private long lastBatchAtMillis;
    private boolean paused;

    public StarbeamRuntime(SealEngine initialEngine, long epoch, String policyVersion, int queueCapacity) {
        this(initialEngine, epoch, policyVersion, queueCapacity, 0L);
    }

    /**
     * @param initialRevision revision already represented by the baseline (e.g. warm-loaded .sbm
     *                        metadata revision); accepted/applied start at this value.
     */
    public StarbeamRuntime(SealEngine initialEngine, long epoch, String policyVersion, int queueCapacity,
                           long initialRevision) {
        if (initialEngine == null) {
            throw new IllegalArgumentException("initialEngine");
        }
        this.engine = initialEngine;
        this.epoch = epoch;
        this.policyVersion = policyVersion == null ? "-" : policyVersion;
        this.queueCapacity = Math.max(1, queueCapacity);
        this.queue = new ArrayBlockingQueue<>((int) this.queueCapacity);
        this.worker = new Thread(this::workerLoop, "Starbeam-Worker-" + epoch);
        this.worker.setDaemon(true);
        synchronized (lock) {
            // A complete baseline is supplied at construction: RUNNING from the first query.
            this.acceptedRevision = Math.max(0, initialRevision);
            this.appliedRevision = Math.max(0, initialRevision);
            this.published = new PublishedState(this.appliedRevision, epoch, this.policyVersion, initialEngine,
                    System.nanoTime());
            this.status = Status.RUNNING;
        }
        this.worker.start();
    }

    public Status status() {
        return status;
    }

    public long epoch() {
        return epoch;
    }

    public String policyVersion() {
        return policyVersion;
    }

    public long acceptedRevision() {
        return acceptedRevision;
    }

    public long appliedRevision() {
        return appliedRevision;
    }

    public long revision() {
        return appliedRevision;
    }

    public SealEngine engine() {
        return engine;
    }

    public PublishedState published() {
        return published;
    }

    public String lastFailure() {
        return lastFailure;
    }

    public long queueCapacity() {
        return queueCapacity;
    }

    /** Current number of queued commands (cheap backlog signal for listener coalescing). */
    public int queueSize() {
        return queue.size();
    }

    public long lastApplyNanos() {
        return lastApplyNanos;
    }

    public long lastBatchAtMillis() {
        return lastBatchAtMillis;
    }

    public long totalOverloads() {
        return totalOverloads;
    }

    public long totalResyncs() {
        return totalResyncs;
    }

    /** Test/ops hook: while paused the worker does not start new APPLY commands (queries go stale). */
    public void pauseWorker() {
        synchronized (lock) {
            paused = true;
        }
    }

    public void resumeWorker() {
        synchronized (lock) {
            paused = false;
            lock.notifyAll();
        }
    }

    // ------------------------------------------------------------------
    // submissions (non-blocking / deterministic wait variants)
    // ------------------------------------------------------------------

    /** Non-blocking submit. Returns Accepted, Overloaded(fence) or Rejected. */
    public SubmitResult submitChanges(List<EngineChange> changes) {
        return submit(changes, false);
    }

    /**
     * Same as {@link #submitChanges(List)} but allocates the completion future, allowing a
     * diagnostics caller (e.g. per-placement performance tracking) to observe the engine
     * BatchResult asynchronously without blocking the main thread.
     */
    public SubmitResult submitChangesWithFuture(List<EngineChange> changes) {
        return submit(changes, true);
    }

    /**
     * Submits and waits (outside the state lock) for the worker to apply the batch. Used by
     * commands/test drivers that need deterministic results; the main thread should normally use
     * {@link #submitChanges(List)}.
     */
    public SubmitResult submitChangesAndWait(List<EngineChange> changes, long timeoutMs) {
        SubmitResult r = submit(changes, true);
        if (r.status == SubmitStatus.ACCEPTED && r.future != null) {
            try {
                r.future.get(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                return new SubmitResult(SubmitStatus.ACCEPTED, r.revision, "WAIT_TIMEOUT", r.future);
            } catch (ExecutionException e) {
                return new SubmitResult(SubmitStatus.REJECTED, r.revision,
                        "APPLY_FAILED: " + e.getCause(), r.future);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new SubmitResult(SubmitStatus.REJECTED, r.revision, "INTERRUPTED", r.future);
            }
        }
        return r;
    }

    private SubmitResult submit(List<EngineChange> changes, boolean withFuture) {
        CompletableFuture<SealEngine.BatchResult> future = withFuture ? new CompletableFuture<>() : null;
        synchronized (lock) {
            if (closed || status == Status.CLOSED) {
                return new SubmitResult(SubmitStatus.REJECTED, appliedRevision, "ENGINE_CLOSED", future);
            }
            if (status == Status.FAILED) {
                return new SubmitResult(SubmitStatus.REJECTED, appliedRevision, "ENGINE_FAILED", future);
            }
            if (status == Status.RESYNCING) {
                return new SubmitResult(SubmitStatus.OVERLOADED, acceptedRevision, "RESYNC_IN_PROGRESS", future);
            }
            if (status != Status.RUNNING) {
                return new SubmitResult(SubmitStatus.OVERLOADED, acceptedRevision,
                        "BASELINE_NOT_READY", future);
            }
            long rev = acceptedRevision + 1;
            Cmd.Apply cmd = new Cmd.Apply(changes, rev, generation, future);
            if (!queue.offer(cmd)) {
                // Queue full: fence revision with no delta; enter RESYNCING; discard queued work.
                totalOverloads++;
                generation++;
                acceptedRevision = rev;
                status = Status.RESYNCING;
                queue.clear();
                lock.notifyAll();
                return new SubmitResult(SubmitStatus.OVERLOADED, rev, "QUEUE_FULL", future);
            }
            acceptedRevision = rev;
            return new SubmitResult(SubmitStatus.ACCEPTED, rev, null, future);
        }
    }

    /**
     * Replaces the whole domain baseline (initial recovery/resync/policy/epoch switch). During the
     * rebuild queries are PENDING; the new engine is installed by the worker and published at a
     * revision &gt;= the current fence.
     */
    public long resync(SealEngine newEngine, long newEpoch, String newPolicyVersion, long timeoutMs) {
        if (newEngine == null) {
            throw new IllegalArgumentException("newEngine");
        }
        CompletableFuture<Long> future = new CompletableFuture<>();
        Cmd.Resync cmd;
        synchronized (lock) {
            if (closed || status == Status.CLOSED) {
                return -1;
            }
            long gen = ++generation;
            long targetRev = status == Status.RESYNCING ? acceptedRevision : acceptedRevision + 1;
            acceptedRevision = targetRev;
            status = Status.RESYNCING;
            queue.clear();
            cmd = new Cmd.Resync(newEngine, newEpoch, newPolicyVersion == null ? "-" : newPolicyVersion,
                    targetRev, gen, future);
            if (!queue.offer(cmd)) {
                // capacity >= 1 and queue was just cleared; treat as failure
                status = Status.FAILED;
                lastFailure = "RESYNC_ENQUEUE_FAILED";
                return -1;
            }
            lock.notifyAll();
        }
        try {
            Long r = future.get(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
            return r == null ? -1 : r;
        } catch (TimeoutException e) {
            return -2;
        } catch (ExecutionException e) {
            return -3;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -4;
        }
    }

    public void fail(String reason) {
        synchronized (lock) {
            if (status == Status.CLOSED) {
                return;
            }
            status = Status.FAILED;
            lastFailure = reason;
            generation++;
            queue.clear();
            lock.notifyAll();
        }
    }

    // ------------------------------------------------------------------
    // worker
    // ------------------------------------------------------------------
    private void workerLoop() {
        while (true) {
            Cmd cmd;
            try {
                cmd = queue.take();
            } catch (InterruptedException e) {
                if (closed) {
                    return;
                }
                continue;
            }
            if (cmd instanceof Cmd.Resync r) {
                try {
                    long rev;
                    synchronized (lock) {
                        engine = r.newEngine();
                        epoch = r.epoch();
                        policyVersion = r.policyVersion();
                        acceptedRevision = r.revision();
                        appliedRevision = r.revision();
                        published = new PublishedState(r.revision(), epoch, policyVersion, r.newEngine(),
                                System.nanoTime());
                        status = Status.RUNNING;
                        lastFailure = null;
                        totalResyncs++;
                        rev = r.revision();
                        lock.notifyAll();
                    }
                    r.future().complete(rev);
                } catch (Throwable t) {
                    synchronized (lock) {
                        status = Status.FAILED;
                        lastFailure = "RESYNC_FAILED: " + t;
                        lock.notifyAll();
                    }
                    r.future().completeExceptionally(t);
                }
                continue;
            }
            Cmd.Apply a = (Cmd.Apply) cmd;
            synchronized (lock) {
                while (paused && !closed) {
                    try {
                        lock.wait(20);
                    } catch (InterruptedException e) {
                        if (closed) {
                            return;
                        }
                    }
                }
                if (a.generation() != generation || status != Status.RUNNING) {
                    // stale command from before a fence/resync: drop without applying
                    if (a.future() != null) {
                        a.future().complete(null);
                    }
                    continue;
                }
            }
            long t = System.nanoTime();
            try {
                SealEngine eng = engine;
                SealEngine.BatchResult br;
                synchronized (eng) {
                    br = eng.applyChanges(a.changes());
                }
                long ns = System.nanoTime() - t;
                synchronized (lock) {
                    if (a.generation() != generation) {
                        if (a.future() != null) {
                            a.future().complete(br);
                        }
                        continue;
                    }
                    appliedRevision = a.revision();
                    published = new PublishedState(a.revision(), epoch, policyVersion, eng, System.nanoTime());
                    totalBatches++;
                    totalApplyNanos += ns;
                    lastApplyNanos = ns;
                    lastBatchAtMillis = System.currentTimeMillis();
                    lock.notifyAll();
                }
                if (a.future() != null) {
                    a.future().complete(br);
                }
            } catch (Throwable ex) {
                synchronized (lock) {
                    status = Status.FAILED;
                    lastFailure = "APPLY_FAILED: " + ex;
                    generation++;
                    queue.clear();
                    lock.notifyAll();
                }
                if (a.future() != null) {
                    a.future().completeExceptionally(ex);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // queries
    // ------------------------------------------------------------------

    public SealQueryResult tryCurrent(long localPacked) {
        return tryCurrent(localPacked, epoch, policyVersion);
    }

    /**
     * Freshness-gated point query. Only returns Current when RUNNING, accepted == applied ==
     * published.revision, epoch/policy match, and the engine reference is the published one.
     */
    public SealQueryResult tryCurrent(long localPacked, long expectedEpoch, String expectedPolicy) {
        SealEngine eng = engine;
        if (eng == null || !BinaryStarMap.inBounds(localPacked)) {
            return new SealQueryResult.Unavailable("OUT_OF_DOMAIN", appliedRevision, acceptedRevision, epoch);
        }
        synchronized (eng) {
            Status st = status;
            long acc = acceptedRevision;
            long app = appliedRevision;
            PublishedState pub = published;
            if (st == Status.FAILED) {
                return new SealQueryResult.Unavailable("ENGINE_FAILED", app, acc, epoch);
            }
            if (st == Status.CLOSED || closed) {
                return new SealQueryResult.Unavailable("ENGINE_CLOSED", app, acc, epoch);
            }
            if (st != Status.RUNNING) {
                return new SealQueryResult.Pending(st == Status.RESYNCING ? "RESYNC_REQUIRED" : "BASELINE_NOT_READY",
                        app, acc, epoch);
            }
            if (pub == null || pub.engine() != eng) {
                return new SealQueryResult.Pending("BASELINE_NOT_READY", app, acc, epoch);
            }
            if (expectedEpoch != pub.epoch()) {
                return new SealQueryResult.Unavailable("EPOCH_MISMATCH", app, acc, pub.epoch());
            }
            if (expectedPolicy != null && !expectedPolicy.equals(pub.policyVersion())) {
                return new SealQueryResult.Unavailable("POLICY_MISMATCH", app, acc, pub.epoch());
            }
            if (acc != app || pub.revision() != app) {
                return new SealQueryResult.Pending("STALE_REVISION", app, acc, pub.epoch());
            }
            try {
                BinaryStarMap map = eng.map();
                boolean barrier = map.isBarrier(localPacked);
                boolean a = eng.isA(localPacked);
                int hit = map.columnMask(localPacked);
                boolean allSix = map.allSixHit(localPacked);
                if (a) {
                    int g = eng.groupOf(localPacked);
                    boolean open = eng.isOpen(g);
                    long firstCell = eng.firstCellOf(g);
                    return new SealQueryResult.Current(open ? "OPEN" : "SEALED", null, app, acc, pub.epoch(),
                            g, firstCell, eng.sizeOf(g), true, barrier, hit, allSix, new int[0], pub.revision());
                }
                int[] touching = eng.groupsTouching(localPacked);
                // Non-A: docs/04 point table. BARRIER -> TARGET_NOT_PASSABLE; PASSABLE non-A -> NOT_STAR_CLOSED.
                String reason = barrier ? "TARGET_NOT_PASSABLE" : "NOT_STAR_CLOSED";
                return new SealQueryResult.Current("OPEN", reason, app, acc, pub.epoch(), -1, -1L, 0,
                        false, barrier, hit, allSix, touching, pub.revision());
            } catch (Throwable t) {
                return new SealQueryResult.Unavailable("INCONSISTENT_SNAPSHOT", app, acc, pub.epoch());
            }
        }
    }

    /**
     * Waits for a fresh answer (non-main threads / tests). Returns Pending(TIMEOUT) on timeout.
     * Never blocks the worker; the caller is expected to be off the main thread in production.
     */
    public SealQueryResult awaitCurrent(long localPacked, long expectedEpoch, String expectedPolicy,
                                        long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(1, timeoutMs) * 1_000_000L;
        while (true) {
            SealQueryResult q = tryCurrent(localPacked, expectedEpoch, expectedPolicy);
            if (q instanceof SealQueryResult.Current || q instanceof SealQueryResult.Unavailable) {
                return q;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return new SealQueryResult.Pending("TIMEOUT", appliedRevision, acceptedRevision, epoch);
            }
            synchronized (lock) {
                try {
                    lock.wait(Math.min(50L, Math.max(1L, remaining / 1_000_000L)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new SealQueryResult.Pending("INTERRUPTED", appliedRevision, acceptedRevision, epoch);
                }
            }
        }
    }

    public String statsLine() {
        return "status=" + status + " epoch=" + epoch + " policy=" + policyVersion
                + " accepted=" + acceptedRevision + " applied=" + appliedRevision
                + " queue=" + queue.size() + "/" + queueCapacity + " batches=" + totalBatches
                + " overloads=" + totalOverloads + " resyncs=" + totalResyncs
                + " lastApplyMs=" + String.format(java.util.Locale.ROOT, "%.3f", lastApplyNanos / 1_000_000.0);
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            status = Status.CLOSED;
            generation++;
            queue.clear();
            lock.notifyAll();
        }
        worker.interrupt();
        try {
            worker.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
