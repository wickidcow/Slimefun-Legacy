package io.github.thebusybiscuit.slimefun4.core.services.stability;

/** Read-only core startup observation, never authority to mutate or admit an owner database. */
public enum NetworksMaintenanceStatus {
    /** No pending core marker or automatic numeric restart checkpoint observed. */
    NO_PENDING_CHECKPOINT,
    /** Preserve the checkpoint and reconcile the owner receipt before admission. */
    PENDING,
    /** Core could not establish the observation safely. Do not infer absence. */
    UNAVAILABLE
}
