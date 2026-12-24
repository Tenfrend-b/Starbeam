package dev.starbeam.engine.runtime;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;

import java.util.ArrayList;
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
 *
 * <p><b>Overflow auto-recovery (D-04).</b> A full queue fences the current generation, discards all
 * queued work (failing every affected future with a {@link RuntimeFailureException} whose
 * {@linkplain RuntimeFailureException#causeCode() causeCode} is {@code QUEUE_FULL}), enters
 * {@link Status#RESYNCING}, and schedules exactly one automatic full-baseline rebuild. The rebuild
 * is built off the runtime lock (on a dedicated recovery thread) from an injectable
 * {@link RecoveryBaselineSource}; when no source was injected it falls back to a deep copy of the
 * current map plus a fresh {@link SealEngine}, and exposes a {@linkplain #recoveryWarning()
 * warning}. On success the new baseline is published at the fence revision and the runtime becomes
 * {@link Status#RUNNING}; failure or timeout marks it {@link Status#FAILED} with an explicit
 * {@link #lastFailure()} and is never retried automatically (an explicit {@link #resync} remains
 * the recovery fallback). While {@code RESYNCING}, newly submitted batches are accepted into the
 * bounded queue and are applied only after the rebuilt baseline is installed; if the queue fills
 * again, it is fenced again ({@code QUEUE_FULL_DURING_RESYNC}) and the in-flight rebuild continues
 * to publish at the newest fence revision. While the worker is user-paused the automatic rebuild is
 * deferred until {@link #resumeWorker()}, whereas explicit {@link #resync} still runs while paused
 * (preserving the pre-existing control-plane behaviour).</p>
 *
 * <p><b>Pause nesting (D-08).</b> Pauses are reference counted: every {@link #pauseWorker()} must be
 * balanced by a {@link #resumeWorker()}, and internal callers (archive save/load) can nest a pause
 * without clearing a user pause. {@link #isWorkerPaused()} and {@link #workerPauseDepth()} expose
 * the state.</p>
 */
public final class StarbeamRuntime implements AutoCloseable {
    public enum Status {STARTING, REBUILDING, RUNNING, RESYNCING, FAILED, CLOSED}

    public enum SubmitStatus {ACCEPTED, OVERLOADED, REJECTED}

    /** Default budget for one automatic full-baseline rebuild (see {@link #setAutoRecoveryTimeoutMillis}). */
    public static final long DEFAULT_AUTO_RECOVERY_TIMEOUT_MS = 60_000L;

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

    /**
     * Explicit, machine-readable failure of a runtime operation. Queued Apply commands that are
     * dropped by a fence complete their futures exceptionally with this type (never hanging), as do
     * submissions rejected at overflow / after failure. {@link #causeCode()} carries the stable code
     * (for example {@code QUEUE_FULL}, {@code QUEUE_FULL_DURING_RESYNC}, {@code RESYNC_IN_PROGRESS},
     * {@code AUTO_RESYNC_FAILED}, {@code AUTO_RESYNC_TIMEOUT}); {@link #getMessage()} starts with it.
     */
    public static final class RuntimeFailureException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String causeCode;

        public RuntimeFailureException(String causeCode, String detail) {
            this(causeCode, detail, null);
        }

        public RuntimeFailureException(String causeCode, String detail, Throwable cause) {
            super(causeCode == null ? String.valueOf(detail)
                    : (detail == null || detail.isEmpty() ? causeCode : causeCode + ": " + detail), cause);
            this.causeCode = causeCode;
        }

        public String causeCode() {
            return causeCode;
        }
    }

    /**
     * Read-only context handed to a {@link RecoveryBaselineSource}. {@code epoch} is the epoch of
     * the baseline being replaced (the source normally returns {@code epoch + 1}); {@code
     * fenceRevision} is the latest no-delta revision the rebuilt baseline must publish at.
     */
    public record RecoveryRequest(long epoch, long fenceRevision, String policyVersion, long overloadCount) {
    }

    /**
     * A complete rebuilt baseline returned by a {@link RecoveryBaselineSource}. {@code epoch <= 0}
     * lets the runtime choose {@code request.epoch() + 1}; a null/blank policy keeps the current
     * policy; an optional {@code warning} is exposed through {@link #recoveryWarning()}.
     */
    public record RecoveryBaseline(SealEngine engine, long epoch, String policyVersion, String warning) {
        public RecoveryBaseline(SealEngine engine, long epoch, String policyVersion) {
            this(engine, epoch, policyVersion, null);
        }
    }

    /**
     * Injectable source of a complete baseline for automatic recovery after an overflow fence. It is
     * invoked on a dedicated recovery thread with no runtime lock held; implementations must not
     * block indefinitely (the runtime enforces {@linkplain #setAutoRecoveryTimeoutMillis a timeout})
     * and should not call {@link #resync} synchronously.
     */
    @FunctionalInterface
    public interface RecoveryBaselineSource {
        RecoveryBaseline build(RecoveryRequest request) throws Exception;
    }

    private record Apply(List<EngineChange> changes, long revision, long generation,
                         CompletableFuture<SealEngine.BatchResult> future) {
    }

    private record PendingResync(SealEngine newEngine, long newEpoch, String newPolicyVersion,
                                 CompletableFuture<Long> future) {
    }

    public record PublishedState(long revision, long epoch, String policyVersion, SealEngine engine,
                                 long publishedAtNanos) {
    }

    private final Object lock = new Object();
    private final ArrayBlockingQueue<Apply> queue;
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
    private volatile String lastRecoveryWarning;
    /** Last fence generation (overflow or explicit resync). Auto recovery does not bump it. */
    private long generation;
    /** Revision at which the next installed baseline (explicit or automatic) must be published. */
    private long fenceRevision;
    /** Stable cause code for Apply commands invalidated by the latest fence. */
    private String fenceCause = "FENCED";
    private volatile long totalBatches;
    private volatile long totalOverloads;
    private volatile long totalResyncs;
    private volatile long totalAutoResyncs;
    private volatile long totalRecoveryFailures;
    private long totalApplyNanos;
    private volatile long lastApplyNanos;
    private volatile long lastBatchAtMillis;
    /** Reference-counted worker pause (D-08): internal pauses never clear a user pause. */
    private volatile int pauseDepth;
    /** Kept as a boolean field for compatibility with diagnostics / probes reflecting on it. */
    private volatile boolean paused;
    /** Guarded by {@link #lock}. */
    private RecoveryBaselineSource recoverySource;
    /** Guarded by {@link #lock}. */
    private long autoRecoveryTimeoutMs = DEFAULT_AUTO_RECOVERY_TIMEOUT_MS;
    /** Guarded by {@link #lock}. */
    private boolean autoRecoveryRequested;
    /** Guarded by {@link #lock}. */
    private boolean autoRecoveryInFlight;
    /** Guarded by {@link #lock}; bumped whenever an in-flight auto rebuild must be ignored. */
    private long recoveryAttempt;
    /** Guarded by {@link #lock}; an explicit {@link #resync} waiting for the worker to install it. */
    private PendingResync pendingResync;
    private volatile Thread recoveryBuilderThread;

    public StarbeamRuntime(SealEngine initialEngine, long epoch, String policyVersion, int queueCapacity) {
        this(initialEngine, epoch, policyVersion, queueCapacity, 0L, null, DEFAULT_AUTO_RECOVERY_TIMEOUT_MS);
    }

    /**
     * @param initialRevision revision already represented by the baseline (e.g. warm-loaded .sbm
     *                        metadata revision); accepted/applied start at this value.
     */
    public StarbeamRuntime(SealEngine initialEngine, long epoch, String policyVersion, int queueCapacity,
                           long initialRevision) {
        this(initialEngine, epoch, policyVersion, queueCapacity, initialRevision, null,
                DEFAULT_AUTO_RECOVERY_TIMEOUT_MS);
    }

    /** Convenience overload: installs a recovery baseline source with the default timeout. */
    public StarbeamRuntime(SealEngine initialEngine, long epoch, String policyVersion, int queueCapacity,
                           long initialRevision, RecoveryBaselineSource recoverySource) {
        this(initialEngine, epoch, policyVersion, queueCapacity, initialRevision, recoverySource,
                DEFAULT_AUTO_RECOVERY_TIMEOUT_MS);
    }

    /**
     * Full constructor. {@code recoverySource} may be null: automatic recovery then rebuilds from a
     * deep copy of the current map (and exposes a warning). {@code autoRecoveryTimeoutMs <= 0} uses
     * {@link #DEFAULT_AUTO_RECOVERY_TIMEOUT_MS}.
     */
    public StarbeamRuntime(SealEngine initialEngine, long epoch, String policyVersion, int queueCapacity,
                           long initialRevision, RecoveryBaselineSource recoverySource,
                           long autoRecoveryTimeoutMs) {
        if (initialEngine == null) {
            throw new IllegalArgumentException("initialEngine");
        }
        this.engine = initialEngine;
        this.epoch = epoch;
        this.policyVersion = policyVersion == null ? "-" : policyVersion;
        this.queueCapacity = Math.max(1, queueCapacity);
        this.queue = new ArrayBlockingQueue<>((int) this.queueCapacity);
        this.recoverySource = recoverySource;
        this.autoRecoveryTimeoutMs = autoRecoveryTimeoutMs > 0
                ? autoRecoveryTimeoutMs : DEFAULT_AUTO_RECOVERY_TIMEOUT_MS;
        this.worker = new Thread(this::workerLoop, "Starbeam-Worker-" + epoch);
        this.worker.setDaemon(true);
        synchronized (lock) {
            // A complete baseline is supplied at construction: RUNNING from the first query.
            this.acceptedRevision = Math.max(0, initialRevision);
            this.appliedRevision = Math.max(0, initialRevision);
            this.fenceRevision = this.appliedRevision;
            this.published = new PublishedState(this.appliedRevision, this.epoch, this.policyVersion,
                    initialEngine, System.nanoTime());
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

    /**
     * Warning attached to the most recent successful automatic recovery, or null. The built-in
     * fallback (no {@link RecoveryBaselineSource} injected, rebuilt from a deep copy of the current
     * map) always records an explicit warning here; an injected source may return its own.
     */
    public String recoveryWarning() {
        return lastRecoveryWarning;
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

    /** Successful automatic recovery installs (subset of {@link #totalResyncs()}). */
    public long totalAutoResyncs() {
        return totalAutoResyncs;
    }

    /** Automatic rebuilds that ended in FAILED (exception or timeout); never retried automatically. */
    public long totalRecoveryFailures() {
        return totalRecoveryFailures;
    }

    /** True while a user/internal pause is active. */
    public boolean isWorkerPaused() {
        return paused;
    }

    /** Number of outstanding {@link #pauseWorker()} calls without a matching resume. */
    public int workerPauseDepth() {
        synchronized (lock) {
            return pauseDepth;
        }
    }

    /**
     * Replaces the automatic-recovery baseline source (null = use the deep-copy fallback). Takes
     * effect for fences after this call.
     */
    public void setRecoveryBaselineSource(RecoveryBaselineSource source) {
        synchronized (lock) {
            this.recoverySource = source;
        }
    }

    /** Sets the automatic rebuild budget in milliseconds (default {@value #DEFAULT_AUTO_RECOVERY_TIMEOUT_MS}). */
    public void setAutoRecoveryTimeoutMillis(long timeoutMs) {
        synchronized (lock) {
            this.autoRecoveryTimeoutMs = Math.max(1L, timeoutMs);
        }
    }

    /** Reference-counted pause: while depth &gt; 0 the worker does not start new APPLY commands. */
    public void pauseWorker() {
        synchronized (lock) {
            pauseDepth++;
            paused = true;
        }
    }

    /** Balances one {@link #pauseWorker()}; the worker stays paused until the depth reaches zero. */
    public void resumeWorker() {
        synchronized (lock) {
            if (pauseDepth > 0) {
                pauseDepth--;
            }
            paused = pauseDepth > 0;
            lock.notifyAll();
        }
    }

    /** Waits until automatic/explicit resync leaves RESYNCING (RUNNING) or the timeout expires. */
    public boolean awaitResynced(long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        synchronized (lock) {
            while (status == Status.RESYNCING && !closed) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                try {
                    lock.wait(Math.min(50L, Math.max(1L, remaining / 1_000_000L)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return status == Status.RUNNING;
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
        SubmitResult result;
        List<Apply> dropped = null;
        RuntimeFailureException failure = null;
        synchronized (lock) {
            if (closed || status == Status.CLOSED) {
                result = new SubmitResult(SubmitStatus.REJECTED, appliedRevision, "ENGINE_CLOSED", future);
                failure = new RuntimeFailureException("ENGINE_CLOSED", "runtime is closed");
            } else if (status == Status.FAILED) {
                result = new SubmitResult(SubmitStatus.REJECTED, appliedRevision, "ENGINE_FAILED", future);
                failure = new RuntimeFailureException("ENGINE_FAILED", "runtime is FAILED: " + lastFailure);
            } else if (status != Status.RUNNING && status != Status.RESYNCING) {
                result = new SubmitResult(SubmitStatus.OVERLOADED, acceptedRevision, "BASELINE_NOT_READY", future);
                failure = new RuntimeFailureException("BASELINE_NOT_READY", "baseline not ready (status=" + status + ")");
            } else {
                boolean resyncing = status == Status.RESYNCING;
                long rev = acceptedRevision + 1;
                Apply cmd = new Apply(changes, rev, generation, future);
                if (queue.offer(cmd)) {
                    acceptedRevision = rev;
                    lock.notifyAll();
                    return new SubmitResult(SubmitStatus.ACCEPTED, rev, null, future);
                }
                // Queue full: fence revision with no delta, enter RESYNCING, fail discarded work.
                totalOverloads++;
                generation++;
                acceptedRevision = rev;
                fenceRevision = rev;
                status = Status.RESYNCING;
                fenceCause = "QUEUE_FULL";
                String cause = resyncing ? "QUEUE_FULL_DURING_RESYNC" : "QUEUE_FULL";
                failure = new RuntimeFailureException("QUEUE_FULL", "queue capacity " + queueCapacity
                        + " exceeded" + (resyncing ? " during resync" : "")
                        + "; fenced at revision " + rev + " (generation " + generation + ")");
                dropped = drainQueueLocked();
                if (pendingResync == null && !autoRecoveryInFlight) {
                    // If an automatic rebuild is already running it publishes at the newest fence
                    // revision; otherwise request one (the worker defers it while user-paused).
                    autoRecoveryRequested = true;
                }
                result = new SubmitResult(SubmitStatus.OVERLOADED, rev, cause, future);
                lock.notifyAll();
            }
        }
        // Complete futures outside the state lock: user callbacks may call back into the runtime.
        completeExceptionally(future, failure);
        if (dropped != null) {
            for (Apply a : dropped) {
                completeExceptionally(a.future(), failure);
            }
        }
        return result;
    }

    /**
     * Replaces the whole domain baseline (initial recovery/resync/policy/epoch switch). During the
     * rebuild queries are PENDING; the new engine is installed by the worker and published at a
     * revision &gt;= the current fence. Queued work is fenced (its futures fail with {@code
     * RESYNC_IN_PROGRESS}); batches submitted while this explicit resync is in progress are accepted
     * into the bounded queue and applied after the new baseline. This control request is processed
     * even while the worker is paused. Must not be called from the runtime worker or recovery
     * thread.
     */
    public long resync(SealEngine newEngine, long newEpoch, String newPolicyVersion, long timeoutMs) {
        if (newEngine == null) {
            throw new IllegalArgumentException("newEngine");
        }
        Thread current = Thread.currentThread();
        if (current == worker || current == recoveryBuilderThread) {
            throw new IllegalStateException("resync() must not be called synchronously from the runtime worker"
                    + " or recovery thread");
        }
        CompletableFuture<Long> future = new CompletableFuture<>();
        PendingResync req = new PendingResync(newEngine, newEpoch,
                newPolicyVersion == null ? "-" : newPolicyVersion, future);
        PendingResync superseded;
        List<Apply> dropped;
        long targetRev;
        synchronized (lock) {
            if (closed || status == Status.CLOSED) {
                return -1;
            }
            generation++;
            // While RESYNCING acceptedRevision is already the last fence revision; otherwise start a
            // fresh no-delta revision for the replacement baseline.
            targetRev = status == Status.RESYNCING ? acceptedRevision : acceptedRevision + 1;
            acceptedRevision = targetRev;
            fenceRevision = targetRev;
            fenceCause = "RESYNC_IN_PROGRESS";
            status = Status.RESYNCING;
            superseded = pendingResync;
            pendingResync = req;
            // A new explicit resync supersedes any in-flight automatic rebuild.
            recoveryAttempt++;
            autoRecoveryRequested = false;
            autoRecoveryInFlight = false;
            dropped = drainQueueLocked();
            lock.notifyAll();
        }
        if (superseded != null) {
            superseded.future().completeExceptionally(new RuntimeFailureException("RESYNC_SUPERSEDED",
                    "resync request was superseded by a newer resync"));
        }
        for (Apply a : dropped) {
            completeExceptionally(a.future(), new RuntimeFailureException("RESYNC_IN_PROGRESS",
                    "Apply command at revision " + a.revision()
                            + " was fenced by explicit resync at revision " + targetRev));
        }
        try {
            Long r = future.get(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
            return r == null ? -1 : r;
        } catch (TimeoutException e) {
            List<Apply> timedOutDropped = List.of();
            synchronized (lock) {
                if (pendingResync == req) {
                    // The worker never picked the request up: withdraw it and record an explicit
                    // terminal state instead of leaving RESYNCING silently.
                    pendingResync = null;
                    if (status == Status.RESYNCING) {
                        lastFailure = "RESYNC_TIMEOUT: explicit resync did not start within " + timeoutMs
                                + "ms (targetRevision=" + targetRev + ")";
                        status = Status.FAILED;
                        generation++;
                        fenceCause = "ENGINE_FAILED";
                        autoRecoveryRequested = false;
                        autoRecoveryInFlight = false;
                    }
                    timedOutDropped = drainQueueLocked();
                    lock.notifyAll();
                } else if (status == Status.RESYNCING && lastFailure == null) {
                    // Already picked up by the worker but not complete inside the caller's budget.
                    lastFailure = "RESYNC_TIMEOUT: explicit resync did not complete within " + timeoutMs
                            + "ms (targetRevision=" + targetRev + ")";
                }
            }
            RuntimeFailureException ex = new RuntimeFailureException("RESYNC_TIMEOUT",
                    "explicit resync did not complete within " + timeoutMs + "ms (targetRevision=" + targetRev + ")");
            for (Apply a : timedOutDropped) {
                completeExceptionally(a.future(), ex);
            }
            return -2;
        } catch (ExecutionException e) {
            return -3;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -4;
        }
    }

    public void fail(String reason) {
        PendingResync pending;
        List<Apply> dropped;
        synchronized (lock) {
            if (status == Status.CLOSED) {
                return;
            }
            lastFailure = reason;
            status = Status.FAILED;
            generation++;
            fenceCause = "ENGINE_FAILED";
            recoveryAttempt++;
            autoRecoveryRequested = false;
            autoRecoveryInFlight = false;
            pending = pendingResync;
            pendingResync = null;
            dropped = drainQueueLocked();
            lock.notifyAll();
        }
        RuntimeFailureException ex = new RuntimeFailureException("ENGINE_FAILED", "runtime failed: " + reason);
        if (pending != null) {
            pending.future().completeExceptionally(ex);
        }
        for (Apply a : dropped) {
            completeExceptionally(a.future(), ex);
        }
    }

    private List<Apply> drainQueueLocked() {
        List<Apply> out = new ArrayList<>();
        queue.drainTo(out);
        return out;
    }

    private static void completeExceptionally(CompletableFuture<?> future, Throwable failure) {
        if (future != null) {
            future.completeExceptionally(failure);
        }
    }

    // ------------------------------------------------------------------
    // worker
    // ------------------------------------------------------------------
    private void workerLoop() {
        while (true) {
            PendingResync explicit = null;
            boolean doAuto = false;
            Apply apply = null;

            synchronized (lock) {
                while (true) {
                    if (closed) {
                        return;
                    }
                    if (pendingResync != null) {
                        // Leave it in the field until installed so a newer resync can supersede it.
                        explicit = pendingResync;
                        break;
                    }
                    if (status == Status.RESYNCING) {
                        // Explicit control requests win above. Automatic rebuilds run even while
                        // user-paused EXCEPT deferred: a user pause freezes rebuild start too, so an
                        // overflow while paused stays deterministically RESYNCING until resume.
                        if (autoRecoveryRequested && !autoRecoveryInFlight && !paused) {
                            autoRecoveryRequested = false;
                            autoRecoveryInFlight = true;
                            doAuto = true;
                            break;
                        }
                        try {
                            lock.wait(20L);
                        } catch (InterruptedException e) {
                            if (closed) {
                                return;
                            }
                        }
                        continue;
                    }
                    if (status == Status.RUNNING) {
                        if (!queue.isEmpty()) {
                            apply = queue.poll();
                            break;
                        }
                        try {
                            lock.wait(20L);
                        } catch (InterruptedException e) {
                            if (closed) {
                                return;
                            }
                        }
                        continue;
                    }
                    // FAILED / STARTING / REBUILDING: wait for explicit resync, fail() or close().
                    try {
                        lock.wait(50L);
                    } catch (InterruptedException e) {
                        if (closed) {
                            return;
                        }
                    }
                }
            }

            if (explicit != null) {
                installPendingResync(explicit);
                continue;
            }
            if (apply != null) {
                processApply(apply);
                continue;
            }
            if (doAuto) {
                runAutoRecovery();
            }
        }
    }

    private void installPendingResync(PendingResync req) {
        long rev = -1L;
        Throwable failure = null;
        List<Apply> dropped = null;
        synchronized (lock) {
            if (closed || pendingResync != req || status != Status.RESYNCING) {
                // Superseded by a newer request / fail() / close(): nothing to install.
                return;
            }
            pendingResync = null;
            try {
                SealEngine ne = req.newEngine();
                if (ne == null) {
                    throw new IllegalStateException("resync engine is null");
                }
                long targetRev = fenceRevision;
                engine = ne;
                epoch = req.newEpoch();
                policyVersion = req.newPolicyVersion();
                acceptedRevision = Math.max(acceptedRevision, targetRev);
                appliedRevision = targetRev;
                published = new PublishedState(targetRev, epoch, policyVersion, ne, System.nanoTime());
                lastFailure = null;
                lastRecoveryWarning = null;
                totalResyncs++;
                fenceCause = "FENCED";
                status = Status.RUNNING;
                rev = targetRev;
                lock.notifyAll();
            } catch (Throwable t) {
                failure = t;
                lastFailure = "RESYNC_FAILED: " + t;
                status = Status.FAILED;
                generation++;
                fenceCause = "ENGINE_FAILED";
                autoRecoveryRequested = false;
                autoRecoveryInFlight = false;
                dropped = drainQueueLocked();
                lock.notifyAll();
            }
        }
        if (failure == null) {
            req.future().complete(rev);
        } else {
            req.future().completeExceptionally(failure);
            RuntimeFailureException ex = new RuntimeFailureException("RESYNC_FAILED",
                    "explicit resync could not install the baseline: " + failure, failure);
            if (dropped != null) {
                for (Apply a : dropped) {
                    completeExceptionally(a.future(), ex);
                }
            }
        }
    }

    /**
     * Executes one automatic full-baseline rebuild. The baseline is constructed on a dedicated
     * daemon thread with no runtime lock held; this worker waits (bounded by the configured
     * timeout) and installs/fails under the lock. Any explicit resync/fail/close supersedes the
     * attempt and its late result is ignored. Never calls {@link #resync} synchronously.
     */
    private void runAutoRecovery() {
        final long attemptId;
        final RecoveryRequest request;
        final RecoveryBaselineSource source;
        final long timeoutMs;
        synchronized (lock) {
            attemptId = ++recoveryAttempt;
            request = new RecoveryRequest(epoch, fenceRevision, policyVersion, totalOverloads);
            source = recoverySource;
            timeoutMs = autoRecoveryTimeoutMs;
        }

        CompletableFuture<RecoveryBaseline> build = new CompletableFuture<>();
        Thread builder = new Thread(() -> {
            try {
                RecoveryBaseline b = source != null ? source.build(request) : fallbackRecoveryBaseline(request);
                if (b == null || b.engine() == null) {
                    throw new IllegalStateException("recovery baseline source returned "
                            + (b == null ? "null" : "a null engine"));
                }
                build.complete(b);
            } catch (Throwable t) {
                build.completeExceptionally(t);
            }
        }, "Starbeam-Recovery-" + attemptId + "-" + request.epoch());
        builder.setDaemon(true);
        recoveryBuilderThread = builder;
        builder.start();

        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        RecoveryBaseline baseline = null;
        Throwable failure = null;
        boolean timedOut = false;
        boolean abandoned = false;
        try {
            while (true) {
                synchronized (lock) {
                    if (closed || status != Status.RESYNCING || pendingResync != null
                            || recoveryAttempt != attemptId) {
                        abandoned = true;
                        break;
                    }
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    timedOut = true;
                    break;
                }
                try {
                    baseline = build.get(Math.min(20L, Math.max(1L, remaining / 1_000_000L)),
                            TimeUnit.MILLISECONDS);
                    break;
                } catch (TimeoutException te) {
                    // Poll so an explicit resync / fail / close can supersede a long rebuild.
                } catch (ExecutionException ee) {
                    failure = ee.getCause() == null ? ee : ee.getCause();
                    break;
                } catch (InterruptedException ie) {
                    if (closed) {
                        abandoned = true;
                        break;
                    }
                    // Spurious interrupt: keep waiting for the builder; the loop re-checks state.
                }
            }
        } finally {
            recoveryBuilderThread = null;
            if (timedOut || failure != null || abandoned || closed) {
                build.cancel(true);
                builder.interrupt();
            }
        }

        if (abandoned) {
            synchronized (lock) {
                if (recoveryAttempt == attemptId) {
                    autoRecoveryInFlight = false;
                }
                lock.notifyAll();
            }
            return;
        }

        if (timedOut || failure != null) {
            final String detail = timedOut
                    ? "automatic baseline rebuild exceeded " + timeoutMs + "ms (fenceRevision="
                            + request.fenceRevision() + ", epoch=" + request.epoch() + ")"
                    : "automatic baseline rebuild failed: " + failure;
            final String failureCode = timedOut ? "AUTO_RESYNC_TIMEOUT" : "AUTO_RESYNC_FAILED";
            List<Apply> dropped;
            synchronized (lock) {
                if (closed || recoveryAttempt != attemptId || pendingResync != null
                        || status != Status.RESYNCING) {
                    if (recoveryAttempt == attemptId) {
                        autoRecoveryInFlight = false;
                    }
                    lock.notifyAll();
                    return;
                }
                autoRecoveryInFlight = false;
                totalRecoveryFailures++;
                lastFailure = failureCode + ": " + detail;
                status = Status.FAILED;
                generation++;
                fenceCause = "ENGINE_FAILED";
                autoRecoveryRequested = false;
                dropped = drainQueueLocked();
                lock.notifyAll();
            }
            RuntimeFailureException ex = new RuntimeFailureException(failureCode, detail, failure);
            for (Apply a : dropped) {
                completeExceptionally(a.future(), ex);
            }
            return;
        }

        // Successful build: install under the lock at the newest fence revision.
        synchronized (lock) {
            if (closed || recoveryAttempt != attemptId || pendingResync != null
                    || status != Status.RESYNCING) {
                if (recoveryAttempt == attemptId) {
                    autoRecoveryInFlight = false;
                }
                lock.notifyAll();
                return;
            }
            autoRecoveryInFlight = false;
            try {
                installRecoveryBaselineLocked(baseline, request);
            } catch (Throwable t) {
                totalRecoveryFailures++;
                lastFailure = "AUTO_RESYNC_FAILED: " + t;
                status = Status.FAILED;
                generation++;
                fenceCause = "ENGINE_FAILED";
                autoRecoveryRequested = false;
                List<Apply> dropped = drainQueueLocked();
                lock.notifyAll();
                RuntimeFailureException ex = new RuntimeFailureException("AUTO_RESYNC_FAILED",
                        "automatic baseline install failed: " + t, t);
                for (Apply a : dropped) {
                    completeExceptionally(a.future(), ex);
                }
            }
        }
    }

    private void installRecoveryBaselineLocked(RecoveryBaseline baseline, RecoveryRequest request) {
        SealEngine ne = baseline.engine();
        if (ne == null) {
            throw new IllegalStateException("recovery baseline has null engine");
        }
        long newEpoch = baseline.epoch() > 0 ? baseline.epoch() : Math.max(1L, request.epoch() + 1);
        String newPolicy = baseline.policyVersion() == null || baseline.policyVersion().isBlank()
                ? request.policyVersion() : baseline.policyVersion();
        long targetRev = fenceRevision;
        engine = ne;
        epoch = newEpoch;
        policyVersion = newPolicy;
        acceptedRevision = Math.max(acceptedRevision, targetRev);
        appliedRevision = targetRev;
        published = new PublishedState(targetRev, newEpoch, newPolicy, ne, System.nanoTime());
        lastFailure = null;
        lastRecoveryWarning = baseline.warning() == null || baseline.warning().isBlank()
                ? null : baseline.warning();
        totalResyncs++;
        totalAutoResyncs++;
        fenceCause = "FENCED";
        status = Status.RUNNING;
        lock.notifyAll();
    }

    /**
     * Built-in fallback used when no {@link RecoveryBaselineSource} was injected: deep-copies the
     * current map (pages + mixed bitmaps, then summaries) into a fresh {@link BinaryStarMap} and
     * builds a fresh {@link SealEngine} index from it. Deliberately does NOT run on the worker
     * thread (called from the recovery build thread) and never holds the runtime lock.
     */
    private RecoveryBaseline fallbackRecoveryBaseline(RecoveryRequest request) {
        SealEngine current = this.engine;
        BinaryStarMap src = current.map();
        byte[] states;
        long[][] mixed;
        synchronized (current) {
            states = src.copyPageStates();
            mixed = new long[src.pagesTotal()][];
            for (int i = 0; i < states.length; i++) {
                if (states[i] == BinaryStarMap.MIXED) {
                    long[] words = src.mixedWordsReadOnly(i);
                    if (words == null) {
                        throw new IllegalStateException("MIXED page " + i + " has no bitmap in current map");
                    }
                    mixed[i] = words.clone();
                }
            }
        }
        BinaryStarMap copy = new BinaryStarMap(src.sizeX(), src.sizeY(), src.sizeZ());
        copy.installPages(states, mixed);
        SealEngine fresh = new SealEngine(copy);
        fresh.rebuildIndexFromMap();
        String warning = "AUTO_RESYNC_FALLBACK: no recovery baseline source was injected; rebuilt a fresh engine "
                + "from a deep copy of the current in-memory map at revision " + request.fenceRevision()
                + " (epoch " + request.epoch() + "); edits queued or in flight when the fence tripped are not included";
        return new RecoveryBaseline(fresh, Math.max(1L, request.epoch() + 1), request.policyVersion(), warning);
    }

    private RuntimeFailureException staleApplyFailureLocked(Apply a, String phase) {
        String code = fenceCause == null ? "FENCED" : fenceCause;
        return new RuntimeFailureException(code, "Apply command at revision " + a.revision() + " " + phase
                + " (generation " + a.generation() + " is stale; current generation " + generation + ")");
    }

    private void processApply(Apply a) {
        boolean abort = false;
        RuntimeFailureException abortFailure = null;
        SealEngine eng = null;
        synchronized (lock) {
            while (paused && !closed && a.generation() == generation && status == Status.RUNNING) {
                try {
                    lock.wait(20L);
                } catch (InterruptedException e) {
                    if (closed) {
                        break;
                    }
                }
            }
            if (closed) {
                abort = true;
                abortFailure = new RuntimeFailureException("ENGINE_CLOSED",
                        "Apply command at revision " + a.revision() + " was discarded because the runtime closed");
            } else if (a.generation() != generation || status != Status.RUNNING) {
                abort = true;
                abortFailure = staleApplyFailureLocked(a, "was fenced before it could be applied");
            } else {
                eng = engine;
            }
        }
        if (abort) {
            completeExceptionally(a.future(), abortFailure);
            return;
        }
        long t = System.nanoTime();
        SealEngine.BatchResult br;
        try {
            synchronized (eng) {
                br = eng.applyChanges(a.changes());
            }
        } catch (Throwable ex) {
            failApply(a, ex);
            return;
        }
        long ns = System.nanoTime() - t;
        boolean committed = false;
        RuntimeFailureException rejected = null;
        synchronized (lock) {
            if (a.generation() == generation && status == Status.RUNNING) {
                appliedRevision = a.revision();
                published = new PublishedState(a.revision(), epoch, policyVersion, eng, System.nanoTime());
                totalBatches++;
                totalApplyNanos += ns;
                lastApplyNanos = ns;
                lastBatchAtMillis = System.currentTimeMillis();
                committed = true;
                lock.notifyAll();
            } else {
                rejected = staleApplyFailureLocked(a, "was fenced while being applied");
                lock.notifyAll();
            }
        }
        if (committed) {
            if (a.future() != null) {
                a.future().complete(br);
            }
        } else {
            completeExceptionally(a.future(), rejected);
        }
    }

    private void failApply(Apply a, Throwable ex) {
        List<Apply> dropped;
        synchronized (lock) {
            lastFailure = "APPLY_FAILED: " + ex;
            status = Status.FAILED;
            generation++;
            fenceCause = "ENGINE_FAILED";
            recoveryAttempt++;
            autoRecoveryRequested = false;
            autoRecoveryInFlight = false;
            dropped = drainQueueLocked();
            lock.notifyAll();
        }
        if (a.future() != null) {
            a.future().completeExceptionally(ex);
        }
        RuntimeFailureException fenced = new RuntimeFailureException("ENGINE_FAILED",
                "Apply command at revision " + a.revision() + " failed: " + ex, ex);
        for (Apply q : dropped) {
            completeExceptionally(q.future(), fenced);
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
        String warning = lastRecoveryWarning;
        String failure = lastFailure;
        return "status=" + status + " epoch=" + epoch + " policy=" + policyVersion
                + " accepted=" + acceptedRevision + " applied=" + appliedRevision
                + " queue=" + queue.size() + "/" + queueCapacity + " batches=" + totalBatches
                + " overloads=" + totalOverloads + " resyncs=" + totalResyncs
                + " autoResyncs=" + totalAutoResyncs + " recoveryFailures=" + totalRecoveryFailures
                + " paused=" + paused + "(depth=" + pauseDepth + ")"
                + " lastApplyMs=" + String.format(java.util.Locale.ROOT, "%.3f", lastApplyNanos / 1_000_000.0)
                + (failure == null ? "" : " lastFailure=" + failure)
                + (warning == null ? "" : " recoveryWarning=" + warning);
    }

    @Override
    public void close() {
        PendingResync pending;
        List<Apply> dropped;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            status = Status.CLOSED;
            generation++;
            fenceCause = "ENGINE_CLOSED";
            recoveryAttempt++;
            autoRecoveryRequested = false;
            autoRecoveryInFlight = false;
            pending = pendingResync;
            pendingResync = null;
            dropped = drainQueueLocked();
            lock.notifyAll();
        }
        RuntimeFailureException ex = new RuntimeFailureException("ENGINE_CLOSED", "runtime is closed");
        if (pending != null) {
            pending.future().completeExceptionally(ex);
        }
        for (Apply a : dropped) {
            completeExceptionally(a.future(), ex);
        }
        Thread builder = recoveryBuilderThread;
        if (builder != null) {
            builder.interrupt();
        }
        worker.interrupt();
        try {
            worker.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
