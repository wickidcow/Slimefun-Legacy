package com.xzavier0722.mc.plugin.slimefun4.storage.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class StorageIntegrityScannerTest {

    @Test
    void findsOnlySecondaryOwnersWithoutRootRecords() {
        Set<String> roots = Set.of("world;1:64:1", "world;2:64:2");
        Set<String> owners = Set.of("world;1:64:1", "world;3:64:3", "world;4:64:4");

        assertEquals(Set.of("world;3:64:3", "world;4:64:4"), StorageIntegrityScanner.findOrphans(owners, roots));
    }

    @Test
    void leavesInputSetsUnchanged() {
        Set<String> roots = Set.of("a", "b");
        Set<String> owners = Set.of("a", "c");

        StorageIntegrityScanner.findOrphans(owners, roots);

        assertEquals(Set.of("a", "b"), roots);
        assertEquals(Set.of("a", "c"), owners);
    }

    @Test
    void samplesAreSortedAndBounded() {
        Set<String> owners = Set.of("k", "j", "i", "h", "g", "f", "e", "d", "c", "b", "a");

        assertEquals(
                StorageIntegrityScanner.SAMPLE_LIMIT,
                StorageIntegrityScanner.sample(owners).size());
        assertEquals("a", StorageIntegrityScanner.sample(owners).get(0));
        assertEquals("j", StorageIntegrityScanner.sample(owners).get(9));
    }

    @Test
    void cleanOwnershipProducesNoCandidates() {
        assertTrue(StorageIntegrityScanner.findOrphans(Set.of("one", "two"), Set.of("one", "two", "three"))
                .isEmpty());
    }

    @Test
    void repairHoldsWritesThenReadsThroughTheFinalDelayedSavingCheck() throws ReflectiveOperationException {
        var controller = new GateProbe();
        var result = controller.attempt();

        assertEquals(StorageIntegrityRepairExecution.Status.DELAYED_SAVING_ENABLED, result.getStatus());
        assertEquals(List.of("write", "read", "check", "release read", "release write"), controller.events);
        assertNull(result.getBackupPath());
    }

    @Test
    void busyWriteGatePreventsReadAdmission() throws ReflectiveOperationException {
        var controller = new GateProbe();
        controller.writesIdle = false;
        var result = controller.attempt();

        assertEquals(StorageIntegrityRepairExecution.Status.STORAGE_BUSY, result.getStatus());
        assertTrue(result.getDetail().contains("database write"));
        assertEquals(List.of("write"), controller.events);
        assertNull(result.getBackupPath());
    }

    @Test
    void busyReadGateReleasesWritesWithoutEnteringRepair() throws ReflectiveOperationException {
        var controller = new GateProbe();
        controller.readsIdle = false;
        var result = controller.attempt();

        assertEquals(StorageIntegrityRepairExecution.Status.STORAGE_BUSY, result.getStatus());
        assertTrue(result.getDetail().contains("database read"));
        assertEquals(List.of("write", "read", "release write"), controller.events);
        assertNull(result.getBackupPath());
    }

    private static final class GateProbe extends BlockDataController {
        final List<String> events = new ArrayList<>();
        boolean writesIdle = true;
        boolean readsIdle = true;

        StorageIntegrityRepairExecution attempt() throws ReflectiveOperationException {
            // Keep the destructive entry point private. Every path stops before backend access.
            var method = StorageIntegrityScanner.class.getDeclaredMethod(
                    "attemptRepairWithBarriers",
                    BlockDataController.class,
                    StorageIntegrityRepairPlan.class,
                    String.class,
                    Path.class);
            method.setAccessible(true);
            var plan = new StorageIntegrityRepairPlan(1, 1, 1, Set.of(), Set.of(), Set.of(), Set.of("fixture"));
            return (StorageIntegrityRepairExecution) method.invoke(null, this, plan, plan.getFingerprint(), null);
        }

        @Override
        protected boolean runIfAllWriteWorkIdle(Runnable action) {
            events.add("write");
            if (!writesIdle) {
                return false;
            }
            try {
                return super.runIfAllWriteWorkIdle(action);
            } finally {
                events.add("release write");
            }
        }

        @Override
        protected boolean runIfReadExecutorIdle(Runnable action) {
            events.add("read");
            if (!readsIdle) {
                return false;
            }
            try {
                action.run();
                return true;
            } finally {
                events.add("release read");
            }
        }

        @Override
        public boolean isDelayedSavingEnabled() {
            events.add("check");
            return true;
        }
    }
}
