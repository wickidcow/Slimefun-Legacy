package io.github.thebusybiscuit.slimefun4.core.machines;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.github.bakedlibs.dough.blocks.BlockPosition;
import io.github.thebusybiscuit.slimefun4.core.attributes.MachineProcessHolder;
import org.bukkit.Location;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class MachineProcessorCheckpointDetachTest {
    private Location location;
    private MachineProcessor<MachineOperation> processor;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        var server = MockBukkit.mock();
        location = new Location(server.addSimpleWorld("checkpoint-detach"), 10, 64, 10);
        processor = new MachineProcessor<>((MachineProcessHolder<MachineOperation>) mock(MachineProcessHolder.class));
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void checkpointDetachIsSilentAndDoesNotInvokeFinishOrCancelHooks() {
        var operation = mock(MachineOperation.class);
        assertTrue(processor.startOperation(location, operation));
        assertTrue(processor.detachCheckpointedOperation(location, operation));
        assertNull(processor.getOperation(location));
        assertFalse(processor.detachCheckpointedOperation(location, operation));
        verifyNoInteractions(operation);
    }

    @Test
    void detachUsesReferenceIdentityEvenForOperationsWithValueEquality() {
        var first = new EqualOperation();
        var replacement = new EqualOperation();
        assertEquals(first, replacement);
        assertTrue(processor.startOperation(location, replacement));
        assertFalse(processor.detachCheckpointedOperation(location, first));
        assertSame(replacement, processor.getOperation(location));
        assertTrue(processor.detachCheckpointedOperation(location, replacement));
        assertNull(processor.getOperation(location));
        assertEquals(0, first.cancellations);
        assertEquals(0, replacement.cancellations);
    }

    @Test
    void storageRetirementIsSilentAndIdempotent() {
        var position = new BlockPosition(location);
        var active = mock(MachineOperation.class);
        assertTrue(processor.startOperation(location, active));
        assertTrue(processor.discardRetiredOperation(position, active));
        assertFalse(processor.discardRetiredOperation(position, active));
        assertNull(processor.getOperation(location));
        verifyNoInteractions(active);
    }

    @Test
    void lateRetirementCannotRemoveAnEquivalentSuccessor() {
        var position = new BlockPosition(location);
        var old = new EqualOperation();
        var next = new EqualOperation();
        assertTrue(processor.startOperation(location, old));
        assertTrue(processor.endOperation(location));
        assertTrue(processor.startOperation(location, next));
        assertFalse(processor.discardRetiredOperation(position, old));
        assertSame(next, processor.getOperation(location));
        assertEquals(1, old.cancellations);
        assertEquals(0, next.cancellations);
    }

    @Test
    void legacyCancellationStillInvokesItsOriginalHookExactlyOnce() {
        var operation = new EqualOperation();
        assertTrue(processor.startOperation(location, operation));
        assertTrue(processor.endOperation(location));
        assertFalse(processor.endOperation(location));
        assertFalse(processor.detachCheckpointedOperation(location, operation));
        assertEquals(1, operation.cancellations);
    }

    private static final class EqualOperation implements MachineOperation {
        private int cancellations;

        @Override
        public void addProgress(int ticks) {}

        @Override
        public int getProgress() {
            return 1;
        }

        @Override
        public int getTotalTicks() {
            return 2;
        }

        @Override
        public void onCancel(BlockPosition position) {
            cancellations++;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof EqualOperation;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }
}
