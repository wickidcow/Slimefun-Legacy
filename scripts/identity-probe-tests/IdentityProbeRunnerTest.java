package io.github.wickidcow.validation;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;

/** Pure control-flow harness: native item behavior is exercised separately by the real server fixture. */
public final class IdentityProbeRunnerTest {
    private IdentityProbeRunnerTest() {}

    @FunctionalInterface
    private interface CheckedAction {
        void run() throws Exception;
    }

    @FunctionalInterface
    private interface CheckedUnit {
        void run(int index) throws Exception;
    }

    private static final class Job {
        final Runnable callback;
        final AtomicBoolean cancelled = new AtomicBoolean();
        int deliveries;

        Job(Runnable callback) {
            this.callback = callback;
        }

        void deliver() {
            deliveries++;
            callback.run();
        }
    }

    private static final class FakeScheduler implements IdentityProbeRunner.Scheduler {
        final ArrayDeque<Job> queued = new ArrayDeque<>();
        final List<Job> history = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();
        int submissions;
        int cancellations;
        int maximumPending;
        int rejectSubmission = -1;
        int rejectAfterAccept = -1;
        boolean reentrant;
        boolean cancellationThrows;
        CheckedAction afterAccept = () -> {};

        @Override
        public IdentityProbeRunner.Cancellation schedule(long delayTicks, Runnable callback) throws Exception {
            submissions++;
            delays.add(delayTicks);
            check(delayTicks > 0, "Nonpositive continuation delay");
            if (submissions == rejectSubmission) throw new IOException("Injected scheduling rejection");
            Job job = new Job(callback);
            history.add(job);
            queued.add(job);
            maximumPending = Math.max(maximumPending, pending());
            afterAccept.run();
            if (reentrant) {
                queued.remove(job);
                job.deliver();
            }
            if (submissions == rejectAfterAccept) throw new IOException("Injected rejection after acceptance");
            return () -> {
                cancellations++;
                job.cancelled.set(true);
                if (cancellationThrows) throw new IllegalStateException("Injected cancellation failure");
            };
        }

        int pending() {
            return (int) queued.stream().filter(job -> !job.cancelled.get()).count();
        }

        Job first() {
            check(!queued.isEmpty(), "Expected a queued callback");
            return queued.getFirst();
        }

        void fireOne() {
            Job job = queued.removeFirst();
            if (!job.cancelled.get()) job.deliver();
        }

        void drain() {
            int callbacks = 0;
            while (!queued.isEmpty()) {
                check(++callbacks < 10_000, "Continuation failed to converge");
                fireOne();
            }
        }
    }

    private static final class Work implements IdentityProbeWork {
        final Fixture fixture;
        final int count;
        volatile int cursor;
        volatile int attempts;
        volatile int restorations;
        long duration = 3;
        int caughtFailureAt = -1;
        IntFunction<String> stages = index -> "registry";
        CheckedUnit body = index -> {};

        Work(Fixture fixture, int count) {
            this.fixture = fixture;
            this.count = count;
        }

        @Override
        public boolean hasNext() {
            return cursor < count;
        }

        @Override
        public String stage() {
            return hasNext() ? stages.apply(cursor) : "complete";
        }

        @Override
        public String itemId() {
            return hasNext() ? "ITEM_" + cursor : "";
        }

        @Override
        public void next(IdentityProbeTiming timing) throws Exception {
            check(hasNext(), "Work advanced beyond its final unit");
            int index = cursor;
            attempts++;
            try {
                try {
                    timing.measureVoid("native-operation", () -> {
                        fixture.clock.addAndGet(duration);
                        body.run(index);
                        if (index == caughtFailureAt) throw new IOException("Expected negative assertion control");
                    });
                } catch (IOException expected) {
                    if (index != caughtFailureAt) throw expected;
                }
                cursor++;
            } finally {
                // Represents the real policy/native unit's mandatory restoration before yielding.
                restorations++;
            }
        }
    }

    private static final class Fixture {
        final IdentityProbeRunner.Admission admission;
        final AtomicLong clock = new AtomicLong(1_000);
        final FakeScheduler scheduler = new FakeScheduler();
        final List<Throwable> failures = new CopyOnWriteArrayList<>();
        final List<String> diagnostics = new CopyOnWriteArrayList<>();
        final Work work;
        final IdentityProbeTiming timing;
        final IdentityProbeRunner runner;
        volatile int ownerChecks;
        volatile int preparations;
        volatile int preparedEvidence;
        volatile int publications;
        volatile int markerMoves;
        volatile int passSignals;
        int ownerFailureAt = -1;
        long loggingDuration;
        String failingDiagnostic = "";
        Path evidence;
        CheckedAction prepare = () -> {};
        CheckedAction beforeMove = () -> {};
        CheckedAction passLog = () -> {};

        Fixture(int count, int maximumUnits, long maximumNanos) {
            this(new IdentityProbeRunner.Admission(), count, maximumUnits, maximumNanos);
        }

        Fixture(IdentityProbeRunner.Admission admission, int count, int maximumUnits, long maximumNanos) {
            this.admission = admission;
            work = new Work(this, count);
            timing = new IdentityProbeTiming("identity", "harness-run", clock::get, message -> {
                diagnostics.add(message);
                clock.addAndGet(loggingDuration);
                if (!failingDiagnostic.isEmpty() && message.startsWith(failingDiagnostic)) {
                    throw new IllegalStateException("Injected diagnostic logging failure");
                }
            });
            runner = new IdentityProbeRunner(
                    work,
                    timing,
                    scheduler,
                    this::checkOwner,
                    new IdentityProbeRunner.Completion() {
                        @Override
                        public void prepare(IdentityProbeTiming measured) throws Exception {
                            preparations++;
                            check(!work.hasNext(), "Evidence prepared before every unit completed");
                            prepare.run();
                            if (evidence != null) measured.writeCompleted(evidence);
                            preparedEvidence++;
                        }

                        @Override
                        public void publish() throws Exception {
                            publications++;
                            check(
                                    runner.state() == IdentityProbeRunner.State.COMMITTED,
                                    "Publication occurred before commitment");
                            check(preparedEvidence == 1, "Publication occurred without completed evidence");
                            beforeMove.run();
                            markerMoves++;
                            passLog.run();
                            passSignals++;
                        }
                    },
                    failures::add,
                    maximumUnits,
                    maximumNanos);
        }

        private void checkOwner() {
            ownerChecks++;
            check(admission.isCurrent(runner), "Owner check accepted an inactive generation");
            if (ownerChecks == ownerFailureAt) throw new IllegalStateException("Injected owner validation failure");
        }

        boolean start() {
            return admission.start(runner, 20);
        }

        void succeed() {
            check(start(), "First invocation was rejected");
            scheduler.drain();
            checkSuccess();
        }

        void checkSuccess() {
            check(runner.state() == IdentityProbeRunner.State.SUCCEEDED, "Expected a successful terminal state");
            check(
                    work.cursor == work.count && work.attempts == work.count && work.restorations == work.count,
                    "Success omitted or repeated a unit/restoration");
            check(
                    preparations == 1
                            && preparedEvidence == 1
                            && publications == 1
                            && markerMoves == 1
                            && passSignals == 1,
                    "Terminal evidence and PASS were not produced exactly once");
            check(failures.isEmpty(), "Successful run had a failure signal");
            check(scheduler.pending() == 0 && scheduler.maximumPending <= 1, "Multiple continuations were pending");
            check(scheduler.delays.getFirst() == 20, "Initial delay changed");
            check(scheduler.delays.stream().skip(1).allMatch(delay -> delay == 1), "Continuation delay changed");
        }

        void checkFailed(IdentityProbeRunner.State expected) {
            check(runner.state() == expected, "Unexpected failure state: " + runner.state());
            check(failures.size() == 1, "Failure was missing or reported more than once");
            check(passSignals == 0, "Failed run published a PASS signal");
        }

        void checkFinalizationEnd(boolean successful) {
            check(
                    diagnostics.stream()
                            .anyMatch(message -> message.startsWith("IDENTITY_PROBE_FINALIZATION_END")
                                    && message.endsWith("successful=" + successful)),
                    "Missing finalization-end diagnostic");
        }
    }

    public static void main(String[] args) throws Exception {
        check(args.length >= 1, "Test case name required");
        switch (args[0]) {
            case "unit_cap" -> unitCap();
            case "elapsed_budget" -> elapsedBudget();
            case "stage_boundary" -> stageBoundary();
            case "initial_rejection" -> initialRejection();
            case "continuation_rejection" -> continuationRejection();
            case "finalization_rejection" -> finalizationRejection();
            case "rejection_after_acceptance" -> rejectionAfterAcceptance();
            case "reentrant_callback" -> reentrantCallback();
            case "assertion_failure" -> assertionFailure();
            case "entry_owner_failure" -> entryOwnerFailure();
            case "exit_owner_failure" -> exitOwnerFailure();
            case "final_owner_failure" -> finalOwnerFailure();
            case "cancel_before_callback" -> cancelBeforeCallback();
            case "cancel_during_unit" -> cancelDuringUnit();
            case "disable_during_unit" -> disableDuringUnit();
            case "disabled_admission" -> disabledAdmission();
            case "admission_disable_race" -> admissionDisableRace();
            case "cancel_handle_failure" -> cancelHandleFailure();
            case "duplicate_callback" -> duplicateCallback();
            case "duplicate_invocation" -> duplicateInvocation();
            case "stale_generation" -> staleGeneration();
            case "evidence_write_failure" -> evidenceWriteFailure();
            case "disable_during_prepare" -> disableDuringPrepare();
            case "disable_after_commit" -> disableAfterCommit();
            case "occupied_during_publication" -> occupiedDuringPublication();
            case "move_failure_after_commit" -> moveFailureAfterCommit();
            case "log_failure_after_move" -> logFailureAfterMove();
            case "finalization_diagnostic_failure" -> finalizationDiagnosticFailure();
            case "slice_diagnostic_failure" -> sliceDiagnosticFailure();
            case "timing_artifact" -> timingArtifact(Path.of(args[1]));
            default -> throw new IllegalArgumentException("Unknown test: " + args[0]);
        }
        System.out.println("IDENTITY_RUNNER_TEST_PASS " + args[0]);
    }

    private static void unitCap() {
        Fixture fixture = new Fixture(19, 8, 1_000_000);
        check(fixture.start(), "Invocation rejected");
        fixture.scheduler.fireOne();
        check(fixture.work.cursor == 8 && fixture.scheduler.pending() == 1, "Unit cap did not yield");
        check(fixture.passSignals == 0 && fixture.preparations == 0, "First slice completed the run early");
        fixture.scheduler.fireOne();
        check(fixture.work.cursor == 16 && fixture.scheduler.pending() == 1, "Second unit cap did not yield");
        fixture.scheduler.fireOne();
        check(
                fixture.work.cursor == 19 && fixture.runner.state() == IdentityProbeRunner.State.FINALIZING,
                "Final work callback did not defer final publication");
        check(fixture.passSignals == 0 && fixture.scheduler.pending() == 1, "Terminal PASS escaped the final callback");
        fixture.scheduler.fireOne();
        fixture.checkSuccess();
        check(fixture.ownerChecks == 8, "Ownership was not checked at every slice entry/exit and finalization");
        fixture.checkFinalizationEnd(true);
    }

    private static void elapsedBudget() {
        Fixture fixture = new Fixture(5, 8, 5);
        check(fixture.start(), "Invocation rejected");
        fixture.scheduler.fireOne();
        check(
                fixture.work.cursor == 2 && fixture.scheduler.pending() == 1,
                "Elapsed budget did not yield between indivisible units");
        fixture.scheduler.drain();
        fixture.checkSuccess();
        check(fixture.scheduler.submissions == 4, "Elapsed budget used an unexpected number of callbacks");
    }

    private static void stageBoundary() {
        Fixture fixture = new Fixture(3, 8, 1_000_000);
        fixture.work.stages = index -> index == 0 ? "policy" : "registry";
        check(fixture.start(), "Invocation rejected");
        fixture.scheduler.fireOne();
        check(fixture.work.cursor == 1, "Policy mutation/restoration did not yield before registry work");
        fixture.scheduler.drain();
        fixture.checkSuccess();
    }

    private static void initialRejection() {
        Fixture fixture = new Fixture(3, 1, 100);
        fixture.scheduler.rejectSubmission = 1;
        fixture.start();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(fixture.work.attempts == 0 && fixture.scheduler.pending() == 0, "Rejected submission ran work");
    }

    private static void continuationRejection() {
        Fixture fixture = new Fixture(3, 1, 100);
        fixture.scheduler.rejectSubmission = 2;
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(fixture.work.cursor == 1 && fixture.preparations == 0, "Rejection advanced an additional unit");
    }

    private static void finalizationRejection() {
        Fixture fixture = new Fixture(1, 8, 100);
        fixture.scheduler.rejectSubmission = 2;
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(fixture.work.cursor == 1 && fixture.preparations == 0, "Rejected finalization produced evidence");
    }

    private static void rejectionAfterAcceptance() {
        Fixture fixture = new Fixture(3, 1, 100);
        fixture.scheduler.rejectAfterAccept = 1;
        fixture.start();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        fixture.scheduler.drain();
        check(
                fixture.work.attempts == 0 && fixture.scheduler.submissions == 1,
                "Accepted stale callback advanced after submission threw");
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
    }

    private static void reentrantCallback() {
        Fixture fixture = new Fixture(3, 1, 100);
        fixture.scheduler.reentrant = true;
        fixture.start();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(
                fixture.work.attempts == 0 && fixture.scheduler.cancellations == 1,
                "Reentrant delayed callback executed work or escaped cancellation on handle attachment");
    }

    private static void assertionFailure() {
        Fixture fixture = new Fixture(4, 8, 100);
        fixture.work.body = index -> {
            if (index == 1) throw new AssertionError("Injected native assertion failure");
        };
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(
                fixture.work.cursor == 1 && fixture.work.attempts == 2 && fixture.work.restorations == 2,
                "Failed unit was consumed, repeated, or not restored");
        check(fixture.scheduler.submissions == 1 && fixture.preparations == 0, "Assertion failure continued");
    }

    private static void entryOwnerFailure() {
        Fixture fixture = new Fixture(2, 1, 100);
        fixture.ownerFailureAt = 1;
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(fixture.work.attempts == 0, "Ownership failure executed an item unit");
        check(
                fixture.diagnostics.getFirst().startsWith("IDENTITY_PROBE_SLICE_BEGIN"),
                "Callback entry was not recorded before owner validation");
    }

    private static void exitOwnerFailure() {
        Fixture fixture = new Fixture(2, 1, 100);
        fixture.ownerFailureAt = 2;
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(fixture.work.cursor == 1 && fixture.scheduler.submissions == 1, "Lost ownership scheduled another slice");
    }

    private static void finalOwnerFailure() {
        Fixture fixture = new Fixture(1, 8, 100);
        fixture.ownerFailureAt = 4;
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(fixture.preparedEvidence == 1 && fixture.publications == 0, "Final owner failure published evidence");
        fixture.checkFinalizationEnd(false);
    }

    private static void cancelBeforeCallback() {
        Fixture fixture = new Fixture(3, 8, 100);
        fixture.start();
        Job stale = fixture.scheduler.first();
        fixture.runner.cancel("Injected cancellation");
        stale.deliver();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.CANCELLED);
        check(fixture.work.attempts == 0 && stale.cancelled.get(), "Cancelled callback still mutated a unit");
    }

    private static void cancelDuringUnit() {
        Fixture fixture = new Fixture(3, 8, 100);
        fixture.work.body = index -> fixture.runner.cancel("Injected cancellation during a native unit");
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.CANCELLED);
        check(
                fixture.work.cursor == 1 && fixture.work.restorations == 1 && fixture.work.attempts == 1,
                "Cancellation interrupted restoration or started another unit");
        check(fixture.scheduler.submissions == 1 && fixture.preparations == 0, "Cancellation scheduled more work");
    }

    private static void disableDuringUnit() throws Exception {
        Fixture fixture = new Fixture(3, 8, 100);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        fixture.work.body = index -> {
            entered.countDown();
            await(release, "Slow unit was not released");
        };
        fixture.start();
        Thread callback = background(fixture.scheduler::fireOne, "identity-active-unit");
        Thread disable = new Thread(fixture.admission::disable, "identity-disable");
        disable.setDaemon(true);
        try {
            await(entered, "Native unit did not enter");
            disable.start();
            join(disable, "Disable waited for a native unit");
            fixture.checkFailed(IdentityProbeRunner.State.CANCELLED);
            check(fixture.work.restorations == 0, "Slow unit unexpectedly returned before release");
        } finally {
            release.countDown();
            join(callback, "Cancelled unit did not finish restoration");
        }
        fixture.scheduler.drain();
        check(
                fixture.work.cursor == 1 && fixture.work.restorations == 1 && fixture.work.attempts == 1,
                "Disable interrupted restoration or executed another native unit");
        check(fixture.preparations == 0 && fixture.scheduler.submissions == 1, "Disable continued work");
    }

    private static void disabledAdmission() {
        Fixture fixture = new Fixture(1, 8, 100);
        fixture.admission.disable();
        check(!fixture.start(), "Disabled admission accepted a new invocation");
        fixture.checkFailed(IdentityProbeRunner.State.CANCELLED);
        check(fixture.scheduler.submissions == 0 && fixture.work.attempts == 0, "Disabled gate scheduled work");
    }

    private static void admissionDisableRace() throws Exception {
        Fixture fixture = new Fixture(3, 8, 100);
        CountDownLatch accepted = new CountDownLatch(1);
        CountDownLatch returnHandle = new CountDownLatch(1);
        fixture.scheduler.afterAccept = () -> {
            accepted.countDown();
            await(returnHandle, "Scheduling handle was not released");
        };
        Thread invocation = background(fixture::start, "identity-admission");
        try {
            await(accepted, "Invocation did not install a generation and enter submission");
            fixture.admission.disable();
            fixture.checkFailed(IdentityProbeRunner.State.CANCELLED);
            check(!fixture.admission.isCurrent(fixture.runner), "Disabled generation remained admitted");
        } finally {
            returnHandle.countDown();
            join(invocation, "Admission did not finish after cancellation");
        }
        check(
                fixture.scheduler.cancellations == 1
                        && fixture.scheduler.first().cancelled.get(),
                "Cancellation before handle attachment did not cancel the returned handle");
        fixture.scheduler.first().deliver();
        fixture.scheduler.drain();
        check(
                fixture.work.attempts == 0 && fixture.scheduler.submissions == 1,
                "Admission/disable race ran stale work");
        Fixture next = new Fixture(fixture.admission, 1, 8, 100);
        check(!next.start(), "Disable was not permanent for later admission");
        next.checkFailed(IdentityProbeRunner.State.CANCELLED);
    }

    private static void cancelHandleFailure() {
        Fixture fixture = new Fixture(2, 8, 100);
        fixture.scheduler.cancellationThrows = true;
        fixture.start();
        fixture.admission.disable();
        fixture.checkFailed(IdentityProbeRunner.State.CANCELLED);
        check(fixture.failures.getFirst().getSuppressed().length == 1, "Cancellation failure lost its primary cause");
        fixture.scheduler.first().deliver();
        fixture.scheduler.drain();
        check(fixture.work.attempts == 0, "Throwing cancellation allowed stale work");
    }

    private static void duplicateCallback() {
        Fixture fixture = new Fixture(2, 1, 100);
        fixture.start();
        Job duplicate = fixture.scheduler.first();
        fixture.scheduler.fireOne();
        duplicate.deliver();
        check(fixture.work.cursor == 1 && fixture.scheduler.pending() == 1, "Duplicate callback consumed a unit");
        fixture.scheduler.drain();
        for (Job job : fixture.scheduler.history) job.deliver();
        fixture.checkSuccess();
    }

    private static void duplicateInvocation() {
        var admission = new IdentityProbeRunner.Admission();
        Fixture first = new Fixture(admission, 3, 1, 100);
        Fixture second = new Fixture(admission, 1, 8, 100);
        first.start();
        Job stale = first.scheduler.first();
        check(!second.start(), "Overlapping invocation was admitted");
        first.checkFailed(IdentityProbeRunner.State.CANCELLED);
        second.checkFailed(IdentityProbeRunner.State.CANCELLED);
        stale.deliver();
        first.scheduler.drain();
        check(
                first.work.attempts == 0 && second.work.attempts == 0 && second.scheduler.submissions == 0,
                "Overlapping invocation mutated work");
    }

    private static void staleGeneration() {
        var admission = new IdentityProbeRunner.Admission();
        Fixture first = new Fixture(admission, 1, 8, 100);
        first.succeed();
        Fixture second = new Fixture(admission, 2, 1, 100);
        check(second.start(), "Completed generation blocked a distinct later invocation");
        for (Job stale : first.scheduler.history) stale.deliver();
        check(second.work.attempts == 0 && second.scheduler.pending() == 1, "Old generation advanced new work");
        first.checkSuccess();
        second.scheduler.drain();
        second.checkSuccess();
    }

    private static void evidenceWriteFailure() throws Exception {
        Path folder = Files.createTempDirectory("identity-evidence-failure-");
        Path evidence = folder.resolve("identity-timings.json");
        try {
            Files.writeString(evidence, "preexisting evidence\n");
            Fixture fixture = new Fixture(1, 8, 100);
            fixture.evidence = evidence;
            fixture.start();
            fixture.scheduler.drain();
            fixture.checkFailed(IdentityProbeRunner.State.FAILED);
            check(
                    Files.readString(evidence).equals("preexisting evidence\n"),
                    "Evidence write replaced a stale artifact");
            check(fixture.preparedEvidence == 0 && fixture.markerMoves == 0, "Failed evidence write published PASS");
            fixture.checkFinalizationEnd(false);
        } finally {
            Files.deleteIfExists(evidence);
            Files.delete(folder);
        }
    }

    private static void disableDuringPrepare() {
        Fixture fixture = new Fixture(1, 8, 100);
        fixture.prepare = fixture.admission::disable;
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.CANCELLED);
        check(
                fixture.preparedEvidence == 1 && fixture.publications == 0 && fixture.markerMoves == 0,
                "Cancellation during evidence preparation reached commitment");
        fixture.checkFinalizationEnd(false);
    }

    private static void disableAfterCommit() {
        Fixture fixture = new Fixture(1, 8, 100);
        fixture.beforeMove = () -> {
            check(fixture.runner.state() == IdentityProbeRunner.State.COMMITTED, "Expected completion commitment");
            fixture.admission.disable();
            check(
                    fixture.runner.state() == IdentityProbeRunner.State.COMMITTED,
                    "Disable ordered after commitment revoked already completed work");
        };
        fixture.succeed();
        check(!fixture.admission.isCurrent(fixture.runner), "Disable did not close admission after commitment");
        check(
                fixture.scheduler.submissions == 2 && fixture.work.attempts == 1,
                "Postcommit disable scheduled additional native work");
    }

    private static void occupiedDuringPublication() {
        var admission = new IdentityProbeRunner.Admission();
        Fixture first = new Fixture(admission, 1, 8, 100);
        Fixture second = new Fixture(admission, 1, 8, 100);
        first.beforeMove = () -> {
            check(!second.start(), "Invocation admitted while committed marker publication was pending");
            check(
                    first.runner.state() == IdentityProbeRunner.State.COMMITTED,
                    "Rejected overlapping invocation revoked prior commitment");
        };
        first.succeed();
        second.checkFailed(IdentityProbeRunner.State.CANCELLED);
        check(second.scheduler.submissions == 0 && second.work.attempts == 0, "Occupied invocation ran work");
    }

    private static void moveFailureAfterCommit() {
        Fixture fixture = new Fixture(1, 8, 100);
        fixture.beforeMove = () -> {
            fixture.admission.disable();
            throw new AtomicMoveNotSupportedException("pending", "marker", "Injected publication failure");
        };
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(
                fixture.preparedEvidence == 1 && fixture.publications == 1 && fixture.markerMoves == 0,
                "Move failure after commitment was accepted");
        fixture.checkFinalizationEnd(false);
    }

    private static void logFailureAfterMove() {
        Fixture fixture = new Fixture(1, 8, 100);
        fixture.passLog = () -> {
            fixture.admission.disable();
            throw new IllegalStateException("Injected PASS logger failure after marker move");
        };
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(fixture.markerMoves == 1, "PASS logger failure was not exercised after marker publication");
        fixture.checkFinalizationEnd(false);
    }

    private static void finalizationDiagnosticFailure() {
        Fixture fixture = new Fixture(1, 8, 100);
        fixture.failingDiagnostic = "IDENTITY_PROBE_FINALIZATION_END";
        fixture.start();
        fixture.scheduler.drain();
        check(
                fixture.runner.state() == IdentityProbeRunner.State.FAILED && fixture.failures.size() == 1,
                "Final diagnostic failure was hidden by a successful terminal state");
        check(
                fixture.markerMoves == 1 && fixture.passSignals == 1,
                "Control did not exercise diagnostic failure after publication and PASS logging");
        check(fixture.scheduler.pending() == 0, "Diagnostic failure left a continuation");
    }

    private static void sliceDiagnosticFailure() {
        Fixture fixture = new Fixture(2, 1, 100);
        fixture.failingDiagnostic = "IDENTITY_PROBE_SLICE_END";
        fixture.start();
        fixture.scheduler.drain();
        fixture.checkFailed(IdentityProbeRunner.State.FAILED);
        check(
                fixture.work.cursor == 1 && fixture.preparations == 0 && fixture.scheduler.submissions == 1,
                "Failed callback evidence was ignored");
    }

    private static void timingArtifact(Path target) {
        Fixture fixture = new Fixture(5, 2, 1_000_000);
        fixture.evidence = target;
        fixture.loggingDuration = 2;
        fixture.work.caughtFailureAt = 1;
        fixture.work.stages = index -> "quoted\"\\\tstage\nline";
        fixture.succeed();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void await(CountDownLatch latch, String message) throws InterruptedException {
        check(latch.await(5, TimeUnit.SECONDS), message);
    }

    private static Thread background(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void join(Thread thread, String message) throws InterruptedException {
        thread.join(2_000);
        check(!thread.isAlive(), message);
    }
}
