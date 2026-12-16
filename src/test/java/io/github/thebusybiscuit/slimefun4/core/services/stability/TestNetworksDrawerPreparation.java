package io.github.thebusybiscuit.slimefun4.core.services.stability;

import static io.github.thebusybiscuit.slimefun4.core.services.stability.NetworksDrawerPreparation.Disposition.*;
import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TestNetworksDrawerPreparation {
    private ItemDoctorReport scanned() {
        var report = new ItemDoctorReport(true);
        report.stackScanned();
        return report;
    }

    @Test
    void noCandidateDoesNotProveCanonicalOrPreserved() {
        var report = scanned();
        assertEquals(DEFERRED, NetworksDrawerPreparation.classifyInspection(report, false, true, false));
        report.itemModelConflictFound("A");
        assertEquals(DEFERRED, NetworksDrawerPreparation.classifyInspection(report, false, true, false));
        report.numericConflictPreserved();
        assertEquals(
                PRESERVED_NUMERIC_CONFLICT, NetworksDrawerPreparation.classifyInspection(report, false, true, false));
        report.itemModelReadinessDeferred("private owner");
        assertEquals(DEFERRED, NetworksDrawerPreparation.classifyInspection(report, false, true, false));
        report.failure();
        assertEquals(FAILED, NetworksDrawerPreparation.classifyInspection(report, false, true, false));
    }

    @Test
    void exactObservationAndUnchangedReadbackAreBothRequired() {
        var report = scanned();
        report.exactModelMatched();
        assertEquals(ALREADY_CANONICAL, NetworksDrawerPreparation.classifyInspection(report, false, true, false));
        assertEquals(FAILED, NetworksDrawerPreparation.classifyInspection(report, false, false, false));
        report.stackScanned();
        assertEquals(FAILED, NetworksDrawerPreparation.classifyInspection(report, false, true, false));
    }

    @Test
    void replacementRequiresConservationAndExactlyOneVerifiedRepair() {
        var report = scanned();
        report.itemModelCandidateFound("A");
        report.itemModelRepaired();
        assertEquals(REPLACEMENT, NetworksDrawerPreparation.classifyInspection(report, true, false, true));
        assertEquals(FAILED, NetworksDrawerPreparation.classifyInspection(report, true, false, false));
        assertEquals(FAILED, NetworksDrawerPreparation.classifyInspection(report, true, true, true));
        report.itemModelOwnerDeferred(false);
        assertEquals(DEFERRED, NetworksDrawerPreparation.classifyInspection(report, true, false, true));
    }

    @Test
    void noGrantCannotObtainClassificationOrReplacement() {
        var service = new ResourcePackDoctorService(null, null);
        var forged = new NetworksDrawerGrant("forged", () -> true, System::nanoTime);
        assertEquals(
                UNAUTHORIZED,
                service.classifyNetworksDrawerTemplate(forged, null).disposition());
        assertEquals(
                UNAUTHORIZED, service.classifyNetworksDrawerTemplate(null, null).disposition());
        assertNull(service.prepareNetworksDrawerTemplate(forged, null));
        assertThrows(IllegalArgumentException.class, () -> new NetworksDrawerPreparation(REPLACEMENT, null));
        service.shutdown();
        assertEquals(
                UNAUTHORIZED,
                service.classifyNetworksDrawerTemplate(forged, null).disposition());
    }
}
