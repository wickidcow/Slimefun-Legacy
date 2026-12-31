package io.github.thebusybiscuit.slimefun4.core.services.stability;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.PersistedItemStorageMaintenance;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.api.items.ItemState;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.core.config.CuriositiesConfig;
import io.github.thebusybiscuit.slimefun4.core.services.ExternalResourcePackService;
import io.github.thebusybiscuit.slimefun4.core.services.ResourcePackOwnershipMode;
import io.github.thebusybiscuit.slimefun4.core.services.scheduling.TaskHandle;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/** Explicit, restart-resumable installation/removal of the ID pack and known Legacy model overrides. */
public final class ResourcePackDoctorService {
    public static final String ID_PACK_URL =
            "https://github.com/wickidcow/SFL_RP_Official/releases/download/v4.1.0-id-preview.1/SlimefunLegacyRP.zip";
    public static final String ID_PACK_SHA1 = "0d667fe74db4a9456aa5a603d71921bfc5a0d6fe";
    private final Slimefun plugin;
    private final ItemDoctorService doctor;
    private final AtomicReference<ResourcePackPassProgress> activePass = new AtomicReference<>();
    private volatile List<String> lastPass = List.of();
    private final ItemDoctorReport numericPostLoadReport = new ItemDoctorReport(true);
    private final ItemDoctorReport numericOpens = new ItemDoctorReport(true);
    private final ItemDoctorReport numericPlayers = new ItemDoctorReport(true);
    private final ItemDoctorReport numericTiles = new ItemDoctorReport(true);
    private volatile ResourcePackModelExecutor deferredExecutor;
    private volatile Job job;
    private volatile boolean stopping;
    private Path refreshRestartRequired;
    private volatile Path incompatibleCheckpoint;
    private volatile String historicalSync;
    private volatile NumericPackRefreshPlan activeNumericPlan;
    private volatile NetworksDrawerSession.Registration drawerOwner;
    // The one-shot writer retires before the sterile definitions do. This identity grants no writes.
    private volatile Plugin networksMenuOwner;
    private volatile boolean drawersPending;
    private volatile boolean checkpointRead;
    private static final String CHECKPOINT_UNAVAILABLE =
            "Live upgrade repair OFF. Doctor could not read resource-pack-doctor.yml. "
                    + "Keep the file and backups, check the startup log and restart after correcting the problem.";
    private static final String NETWORKS_COVERAGE_UNAVAILABLE =
            "Networks is installed but its qualified drawer maintenance owner is unavailable for further work. "
                    + "Numeric repair is OFF. To verify private drawer stock, start a paired Networks build "
                    + "in maintenance mode before confirming or resuming.";

    ResourcePackDoctorService(Slimefun plugin, ItemDoctorService doctor) {
        this.plugin = plugin;
        this.doctor = doctor;
    }

    void register() {
        Bukkit.getPluginManager()
                .registerEvents((Listener) new ResourcePackDoctorListener(this.plugin, this), (Plugin) this.plugin);
        checkpointRead = false;
        historicalSync = null;
        try {
            drawersPending = drawerMarkerNotProvenAbsent(drawerMarker());
            Path state = this.stateFile();
            if (Files.notExists(state, LinkOption.NOFOLLOW_LINKS)) {
                checkpointRead = true;
                return;
            }
            if (!Files.isRegularFile(state, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Missing or unreadable regular Doctor checkpoint");
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(state.toFile());
            // A checkpoint authorizes writes on startup. Never coerce a schema or infer a missing phase.
            if (!Integer.valueOf(1).equals(yaml.get("schema"))) {
                throw new IOException("Unsupported Doctor operation state");
            }
            if (!(yaml.get("operation") instanceof String operation)
                    || (!operation.equals("install") && !operation.equals("uninstall") && !isNumeric(operation))) {
                throw new IOException("Invalid Doctor operation");
            }
            if (!(yaml.get("phase") instanceof String phase)
                    || !List.of("prepared", "awaiting-restart", "active").contains(phase)) {
                throw new IOException("Invalid Doctor operation phase");
            }
            if (!(yaml.get("backup") instanceof String backupName) || backupName.isBlank()) {
                throw new IOException("Invalid Doctor operation backup");
            }
            var ownership = yaml.getString("ownership");
            var mode = ResourcePackOwnershipMode.parse(ownership);
            if (ownership != null && !mode.configValue().equalsIgnoreCase(ownership)) {
                throw new IOException("Invalid Doctor operation ownership");
            }
            Path root = this.plugin
                    .getDataFolder()
                    .toPath()
                    .resolve("backups/resource-pack-doctor")
                    .toAbsolutePath();
            Path backup = root.resolve(backupName).normalize();
            if (!root.equals(backup.getParent())
                    || !backupName.equals(backup.getFileName().toString())
                    || !Files.isDirectory(backup, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Doctor operation backup is missing or outside its backup directory");
            }
            this.job = new Job(operation, mode, phase, new ResourcePackDoctorBackup(backup));
            Job pending = this.job;
            String fingerprint = isNumeric(operation) ? readNumericJournal(backup) : "";
            if (isNumeric(operation) && !NumericPackRefreshPlan.referencesCurrentMap(operation, fingerprint)) {
                incompatibleCheckpoint = backup;
                if (operation.equals("sync")
                        && phase.equals("active")
                        && NumericPackRefreshPlan.isHistoricalSync(fingerprint)) {
                    historicalSync = fingerprint;
                }
                // The checkpoint was readable. A new preview can supersede an obsolete model map.
                checkpointRead = true;
                this.plugin.getLogger().warning(checkpointAdvice(pending));
                return;
            }
            if (resumeOnStartup(operation, phase)) {
                Slimefun.getSchedulerService().runLater(() -> resumeAfterStartup(pending), 40L);
            } else {
                this.plugin
                        .getLogger()
                        .info("Numeric upgrade is idle. Live repair is OFF. Use /sf doctor rp status to review.");
            }
            checkpointRead = true;
        } catch (Exception | LinkageError failure) {
            this.plugin
                    .getLogger()
                    .log(Level.SEVERE, "Resource-pack Doctor could not resume; stored items were preserved.", failure);
        }
    }

    static boolean checkpointReferencesCurrentMap(Path backup, String operation) {
        return NumericPackRefreshPlan.referencesCurrentMap(operation, readNumericJournal(backup));
    }

    private static String readNumericJournal(Path backup) {
        Path file = backup.resolve("numeric-refresh.sha256");
        try {
            if (!Files.isDirectory(backup, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return "";
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(257);
                return bytes.length > 256 ? "" : new String(bytes, StandardCharsets.US_ASCII);
            }
        } catch (IOException | SecurityException | UnsupportedOperationException failure) {
            return "";
        }
    }

    private boolean requiresNewPreview(Job current) {
        return current != null
                && incompatibleCheckpoint != null
                && current.backup().directory().equals(incompatibleCheckpoint);
    }

    private String checkpointAdvice(Job current) {
        if (historicalSync != null && requiresNewPreview(current)) {
            return "Live upgrade repair OFF. The saved sync uses an earlier model map. "
                    + "Backups were preserved. This sync cannot resume. "
                    + "Check /sf doctor rp status before planning a new pass.";
        }
        return "Live upgrade repair OFF. The saved " + current.operation()
                + " checkpoint is missing or incompatible with this model map. Backups were preserved. "
                + "If older items still need updating, review /sf doctor rp " + current.operation()
                + " scan before confirming a new pass.";
    }

    private static boolean isNumeric(String operation) {
        return operation.equals("refresh") || operation.equals("sync");
    }

    private static NumericPackRefreshPlan numericPlan(String operation) throws IOException {
        var bundled = NumericPackRefreshPlan.load();
        return switch (operation) {
            case "refresh" -> bundled;
            case "sync" ->
                bundled.forConfiguredModels(Slimefun.getItemTextureService().snapshotConfiguredModels());
            default -> throw new IOException("Unknown numeric model operation.");
        };
    }

    // A prepared upgrade needs the restart barrier exactly once. An old "active"
    // refresh journal is a manual checkpoint, never consent to scan every boot.
    static boolean resumeOnStartup(String operation, String phase) {
        return switch (operation) {
            case "refresh" -> phase.equals("prepared") || phase.equals("awaiting-restart");
            case "install", "uninstall" -> true;
            default -> false;
        };
    }

    private synchronized void resumeAfterStartup(Job pending) {
        if (this.stopping || this.job != pending) {
            return;
        }
        if (!Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized()) {
            this.plugin
                    .getLogger()
                    .warning(
                            "Resource-pack Doctor is waiting for item registration. Use /sf doctor resource-pack resume.");
            return;
        }
        BeginResult result = this.resume(report -> this.plugin.getLogger().info(report.description()));
        this.plugin.getLogger().info("Resource-pack Doctor resume: " + result.message());
    }

    /** Read-only menu hint. Confirmation still rechecks admission before creating a checkpoint. */
    public synchronized NumericUpgradeAvailability numericUpgradeAvailability(String operation) {
        if (!isNumeric(operation)) {
            return new NumericUpgradeAvailability(false, "Unknown numeric resource-pack operation.");
        }
        BeginResult refusal = beginRefusal(operation);
        return new NumericUpgradeAvailability(refusal == null, refusal == null ? "" : refusal.message());
    }

    // Shared by the menu hint and begin while holding this service's monitor. No writes or grants.
    private BeginResult beginRefusal(String operation) {
        if (!checkpointRead) {
            return new BeginResult(false, CHECKPOINT_UNAVAILABLE, backupPath());
        }
        if (!operation.equals("install") && !operation.equals("uninstall") && !isNumeric(operation)) {
            return new BeginResult(false, "Unknown resource-pack operation.", null);
        }
        if (this.stopping || catchup != null || this.isSweepActive() || this.doctor.isServerRunActive()) {
            return new BeginResult(false, "A Doctor run is active or the server is stopping.", null);
        }
        if (!Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized()) {
            return new BeginResult(false, "Wait until Slimefun item registration has finished.", null);
        }
        if (operation.equals("sync")
                && this.job != null
                && !this.job.operation().equals("sync")
                && !this.job.phase().equals("active")) {
            return new BeginResult(false, "Finish the pending pack setup before syncing inventories.", backupPath());
        }
        if (hasPendingDrawerRecovery()) {
            return new BeginResult(
                    false,
                    "Networks drawer recovery pending. Preserve the backup and resume the same pass.",
                    backupPath());
        }
        // Before saving an authorization or changing item-models.yml, confirm
        // that installed Networks private drawers have a participating owner.
        if (isNumeric(operation) && networksDrawerCoverageUnavailable()) {
            return new BeginResult(false, NETWORKS_COVERAGE_UNAVAILABLE, backupPath());
        }
        return null;
    }

    public synchronized BeginResult begin(String operation, Consumer<SweepResult> completion) {
        BeginResult refusal = beginRefusal(operation);
        if (refusal != null) return refusal;
        Job previousJob = this.job;
        ResourcePackModelExecutor previousExecutor = this.deferredExecutor;
        boolean authorizationSaved = false;
        this.deferredExecutor = null;
        try {
            NumericPackRefreshPlan refresh = isNumeric(operation) ? numericPlan(operation) : null;
            CuriositiesConfig.getConfig();
            ResourcePackDoctorBackup backup =
                    ResourcePackDoctorBackup.create(this.plugin.getDataFolder().toPath(), operation);
            ResourcePackOwnershipMode current = new ExternalResourcePackService(this.plugin).getOwnershipMode();
            ResourcePackOwnershipMode target = refresh != null || current == ResourcePackOwnershipMode.EXTERNAL
                    ? current
                    : (operation.equals("install") ? ResourcePackOwnershipMode.LEGACY : ResourcePackOwnershipMode.NONE);
            if (refresh != null) {
                ResourcePackDoctorBackup.atomicWrite(
                        backup.directory().resolve("numeric-refresh.sha256"), refresh.fingerprint());
            }
            this.job = new Job(operation, target, "prepared", backup);
            this.saveState();
            authorizationSaved = true;
            return this.finishSetup(completion, true);
        } catch (IOException | LinkageError | RuntimeException failure) {
            if (!authorizationSaved) {
                this.job = previousJob;
                this.deferredExecutor = previousExecutor;
                // A resume would run the previous operation, possibly a different pack workflow.
                this.plugin.getLogger().log(Level.WARNING, "No new Doctor checkpoint was saved.", failure);
                String advice = operation.equals("sync")
                        ? "Sync could not start. Check the log and the enabled values in item-models.yml."
                        : "Pack setup could not start. Check the log.";
                return new BeginResult(false, advice + " No new checkpoint was saved.", null);
            }
            this.plugin
                    .getLogger()
                    .log(
                            Level.SEVERE,
                            "Resource-pack Doctor setup stopped; inspect its backup before resuming.",
                            failure);
            return new BeginResult(
                    false,
                    "Setup failed; no item cleanup started. Inspect the log and use resource-pack resume.",
                    this.backupPath());
        }
    }

    public synchronized BeginResult resume(Consumer<SweepResult> completion) {
        if (!checkpointRead) {
            return new BeginResult(false, CHECKPOINT_UNAVAILABLE, backupPath());
        }
        if (this.job == null) {
            return new BeginResult(false, "No saved resource-pack operation exists.", null);
        }
        if (requiresNewPreview(this.job)) {
            return new BeginResult(false, checkpointAdvice(this.job), backupPath());
        }
        if (this.stopping || catchup != null || this.isSweepActive() || this.doctor.isServerRunActive()) {
            return new BeginResult(false, "A Doctor run is active or the server is stopping.", this.backupPath());
        }
        if (!Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized()) {
            return new BeginResult(false, "Wait until Slimefun item registration has finished.", this.backupPath());
        }
        if (drawerOwner != null && isNumericStorageRefreshActive()) {
            return new BeginResult(false, "Use /sf doctor rp off before resuming Networks maintenance.", backupPath());
        }
        if (isNumeric(this.job.operation()) && networksDrawerCoverageUnavailable()) {
            return new BeginResult(false, NETWORKS_COVERAGE_UNAVAILABLE, backupPath());
        }
        try {
            if (hasPendingDrawerRecovery()) {
                drawersPending = true;
                var registration = drawerOwner;
                String operation = this.job.operation();
                if (!isNumeric(operation)
                        || !this.job.phase().equals("active")
                        || registration == null
                        || !NetworksDrawerSession.Registration.eligible(registration.owner())) {
                    return new BeginResult(
                            false,
                            "Networks drawer recovery requires the original numeric checkpoint and its owner.",
                            backupPath());
                }
                new NetworksDrawerSession(registration, numericPlan(operation), backupPath(), drawerMarker(), operation)
                        .requireRecovery();
            }
            return this.finishSetup(completion, false);
        } catch (IOException | LinkageError | RuntimeException failure) {
            this.deferredExecutor = null;
            this.plugin.getLogger().log(Level.SEVERE, "Resource-pack Doctor resume stopped safely.", failure);
            return new BeginResult(
                    false, "Resume failed; no new item cleanup started. Inspect the server log.", this.backupPath());
        }
    }

    private BeginResult finishSetup(Consumer<SweepResult> completion, boolean fresh) throws IOException {
        if (isNumeric(this.job.operation())) {
            return finishRefreshSetup(completion, fresh);
        }
        int mismatches;
        ExternalResourcePackService sender = new ExternalResourcePackService(this.plugin);
        CuriositiesConfig config = CuriositiesConfig.getConfig();
        if (this.job.phase().equals("prepared")) {
            if (!config.setDoctorResourcePack(
                    this.job.owner() == ResourcePackOwnershipMode.EXTERNAL
                            ? this.job.owner()
                            : ResourcePackOwnershipMode.NONE,
                    false,
                    sender.getEffectivePackUrl(),
                    this.configuredSha1())) {
                throw new IOException("Could not persist the disabled Legacy sender");
            }
            sender.refreshDelivery();
            Slimefun.getItemTextureService()
                    .removeHostedPackMappingsChecked(this.job.backup().directory());
            this.job = this.job.withPhase("awaiting-restart");
            this.saveState();
        }
        if ((mismatches = Slimefun.getItemTextureService().getHostedPackTemplateMismatchCount()) != 0) {
            this.deferredExecutor = null;
            return new BeginResult(
                    true,
                    "Mappings were reset. Stop normally and restart; cleanup resumes after restart (" + mismatches
                            + " old item template(s)).",
                    this.backupPath());
        }
        if (!this.job.phase().equals("active")) {
            boolean install = this.job.operation().equals("install");
            if (!config.setDoctorResourcePack(
                    this.job.owner(),
                    install && this.job.owner() == ResourcePackOwnershipMode.LEGACY,
                    install ? ID_PACK_URL : sender.getEffectivePackUrl(),
                    install ? ID_PACK_SHA1 : this.configuredSha1())) {
                throw new IOException("Could not persist the resource-pack sender settings");
            }
            this.job = this.job.withPhase("active");
            this.saveState();
            sender.refreshDelivery();
        }
        this.deferredExecutor = new ResourcePackModelExecutor(true, this.job.backup()::item);
        if (!this.startSweep(this.job.operation(), true, this.deferredExecutor, completion)) {
            return new BeginResult(
                    false,
                    "Setup is saved; cleanup is deferred. Use resource-pack resume when Doctor is idle.",
                    this.backupPath());
        }
        return new BeginResult(
                true,
                "Started " + this.job.operation() + " cleanup. Future join/load cleanup remains authorized.",
                this.backupPath());
    }

    private BeginResult finishRefreshSetup(Consumer<SweepResult> completion, boolean fresh) throws IOException {
        // Must precede mapping refresh, restart authorization and the first inventory write.
        // Neither a previously saved checkpoint nor a read-only preview is a drawer grant.
        if (networksDrawerCoverageUnavailable()) {
            return new BeginResult(false, NETWORKS_COVERAGE_UNAVAILABLE, backupPath());
        }
        NumericPackRefreshPlan plan = numericPlan(this.job.operation());
        Path directory = this.job.backup().directory();
        if (!plan.matchesJournal(Files.readString(directory.resolve("numeric-refresh.sha256")))) {
            throw new IOException("Numeric mappings changed. Review and confirm a new scan.");
        }
        // Sync uses the already registered templates and never writes item-models.yml.
        if (this.job.operation().equals("refresh") && this.job.phase().equals("prepared")) {
            int changed = Slimefun.getItemTextureService()
                    .refreshHostedPackMappingsChecked(directory, plan.targets(), plan.previous());
            this.refreshRestartRequired = directory;
            this.job = this.job.withPhase("awaiting-restart");
            this.saveState();
            return new BeginResult(
                    true,
                    "Prepared " + changed + " numeric model mappings. "
                            + "Stop normally and restart before item refresh. Pack delivery is unchanged.",
                    directory);
        }
        if (directory.equals(this.refreshRestartRequired)) {
            return new BeginResult(true, "Restart required before refreshing existing items.", directory);
        }
        if (!this.job.phase().equals("active")) {
            this.job = this.job.withPhase("active");
            this.saveState();
        }
        // Use a private executor for this pass. A sweep must not implicitly authorize
        // join, pickup, chunk, frame, or addon ticker work, even while it runs.
        ResourcePackModelExecutor pass = new ResourcePackModelExecutor(
                this.job.backup(),
                fresh ? ItemModelEnableExecutor.explicitPass(true, plan) : new ItemModelEnableExecutor(true, plan));
        if (!this.startSweep(this.job.operation(), true, pass, completion, plan)) {
            return new BeginResult(false, "Refresh checkpoint saved. Use /sf doctor rp resume when idle.", directory);
        }
        String message = this.job.operation().equals("sync")
                ? "One inventory sync started using the loaded item-models.yml. "
                : "One numeric upgrade pass started. ";
        return new BeginResult(true, message + liveStatus(), directory);
    }

    /** Check and perform confirmed legacy changes under this service's monitor. */
    public synchronized boolean isLegacyModelChangeBlocked() {
        Job current = this.job;
        return blocksLegacyChange(
                !checkpointRead
                        || catchup != null
                        || stopping
                        || isSweepActive()
                        || doctor.isServerRunActive()
                        || hasPendingDrawerRecovery(),
                isNumericStorageRefreshActive(),
                current == null ? null : current.phase());
    }

    static boolean blocksLegacyChange(boolean busy, boolean live, String phase) {
        // A completed, idle checkpoint allows future maintenance. A prepared migration still owns its map.
        return busy || live || (phase != null && !phase.equals("active"));
    }

    /** Menu hint only. Confirmation checks the current job again, including registration and fingerprint. */
    public synchronized boolean isLiveUpgradeReady() {
        return checkpointRead
                && hasLiveCheckpoint(this.job)
                && !stopping
                && !hasPendingDrawerRecovery()
                && !networksDrawerCoverageUnavailable()
                && catchup == null
                && !isSweepActive()
                && !doctor.isServerRunActive();
    }

    private boolean hasLiveCheckpoint(Job current) {
        return current != null
                && isNumeric(current.operation())
                && !requiresNewPreview(current)
                && current.phase().equals("active")
                && !current.backup().directory().equals(this.refreshRestartRequired);
    }

    /** Explicit upgrade window. Its authorization is never written to disk. */
    public synchronized BeginResult enableLiveRefresh() {
        if (!checkpointRead) {
            return new BeginResult(false, CHECKPOINT_UNAVAILABLE, backupPath());
        }
        Job current = this.job;
        if (this.stopping || catchup != null || this.isSweepActive() || this.doctor.isServerRunActive()) {
            return new BeginResult(
                    false, "Wait for the current pass to finish before enabling live repair.", backupPath());
        }
        if (requiresNewPreview(current)) {
            return new BeginResult(false, checkpointAdvice(current), backupPath());
        }
        if (hasPendingDrawerRecovery()) {
            return new BeginResult(
                    false, "Resolve Networks drawer recovery before enabling live repair.", backupPath());
        }
        if (networksDrawerCoverageUnavailable()) {
            return new BeginResult(false, NETWORKS_COVERAGE_UNAVAILABLE, backupPath());
        }
        if (!hasLiveCheckpoint(current)) {
            return new BeginResult(
                    false, "Finish an inventory sync or a pack refresh before live repair.", backupPath());
        }
        if (isNumericStorageRefreshActive()) {
            return new BeginResult(true, liveStatus(), backupPath());
        }
        if (!Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized()) {
            return new BeginResult(false, "Wait until Slimefun item registration has finished.", backupPath());
        }
        try {
            var plan = numericPlan(current.operation());
            Path directory = current.backup().directory();
            if (!plan.matchesJournal(Files.readString(directory.resolve("numeric-refresh.sha256")))) {
                return new BeginResult(false, "Numeric mappings changed. Review a new scan first.", directory);
            }
            var executor = new ResourcePackModelExecutor(current.backup(), new ItemModelEnableExecutor(true, plan));
            this.activeNumericPlan = plan;
            this.deferredExecutor = executor;
            return new BeginResult(true, liveStatus(), directory);
        } catch (IOException | RuntimeException | LinkageError failure) {
            this.plugin.getLogger().log(Level.WARNING, "Cannot authorize live upgrade repair.", failure);
            return new BeginResult(false, "Live repair remains off. Check the log and saved backup.", backupPath());
        }
    }

    public synchronized BeginResult disableLiveRefresh() {
        if (this.job != null && !isNumeric(this.job.operation())) {
            return new BeginResult(
                    false, "This switch controls numeric upgrades only. Pack delivery is unchanged.", backupPath());
        }
        this.deferredExecutor = null;
        this.activeNumericPlan = null;
        return new BeginResult(
                true,
                "Live upgrade repair OFF. Existing changes, backups and one-time passes are preserved.",
                backupPath());
    }

    private String liveStatus() {
        if (isNumericStorageRefreshActive()) return "Live upgrade repair ON until /sf doctor rp off or restart.";
        if (isSweepActive()) return "Live upgrade repair OFF. Wait for this pass to finish.";
        if (job == null || !job.phase().equals("active")) return "Live upgrade repair OFF.";
        return "Live upgrade repair OFF. Use /sf doctor rp live confirm only for deferred upgrade items.";
    }

    /**
     * Notification from the normal completed block loader. It may be called
     * by a storage worker: no inventory or world is touched until owner dispatch.
     * An inactive or replaced refresh cannot authorize this deferred work.
     */
    public void onBlockInventoryLoaded(SlimefunBlockData data) {
        var window = catchup();
        if (window != null) {
            if (data.getBlockMenu() != null) window.menu(data);
            return;
        }
        ResourcePackModelExecutor expected = packExecutor();
        if (expected == null || !expected.isNumericRefresh() || data.getBlockMenu() == null) return;
        Slimefun.getSchedulerService()
                .runAtLater(
                        data.getLocation(), () -> repairReadyNumericMenu(data, expected, numericPostLoadReport), 1L);
    }

    /** Shared by completed-load, inventory-open and chunk continuation on the owner region. */
    void repairReadyNumericMenu(SlimefunBlockData data, ResourcePackModelExecutor expected, ItemDoctorReport report) {
        repairReadyNumericMenu(data, expected, report, () -> expected == deferredExecutor());
    }

    void repairReadyNumericMenu(
            SlimefunBlockData data,
            ResourcePackModelExecutor expected,
            ItemDoctorReport report,
            BooleanSupplier authorized) {
        if (expected != deferredExecutor() || !expected.isNumericRefresh() || !authorized.getAsBoolean()) return;
        try {
            Location location = data.getLocation();
            var scheduler = Slimefun.getSchedulerService();
            if (location.getWorld() == null
                    || !scheduler.isOwnedByCurrentRegion(location)
                    || !location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)) return;
            var controller = Slimefun.getDatabaseManager().getBlockDataController();
            if (!data.isDataLoaded()
                    || data.isPendingRemove()
                    || controller.isInventoryMutationBlocked(location)
                    || controller.getBlockDataFromCache(location) != data) return;
            var menu = data.getBlockMenu();
            if (menu == null || expected != deferredExecutor()) return;

            // The common executor also checks the exact menu and owner policy.
            // Managed private groups are intentionally not modified here.
            var pending = NumericInventorySave.inspect(
                    report,
                    staged -> expected.inspectInventory(
                            menu.toInventory(), staged, "BLOCK_INVENTORY:" + data.getKey(), authorized),
                    authorized,
                    () -> controller.saveCurrentBlockInventoryAsync(data));
            if (pending != null) {
                pending.whenComplete((ignored, failure) -> {
                    if (failure != null) {
                        report.failure();
                        plugin.getLogger()
                                .log(Level.WARNING, "Could not persist deferred numeric menu refresh.", failure);
                    }
                });
            }
        } catch (RuntimeException | LinkageError failure) {
            report.failure();
            plugin.getLogger().log(Level.WARNING, "Deferred numeric menu refresh could not finish.", failure);
        }
    }

    private static final int[] IE2_TEXTURE_SLOTS = {13, 10, 16};
    private static final String IE2_STORAGE_CLASS =
            "net.guizhanss.infinityexpansion2.implementation.items.storage.StorageUnit";

    /** Cheap authorization check for owning storage tickers. No item reads or world access. */
    public boolean isNumericStorageRefreshActive() {
        Job current = this.job;
        return !this.stopping
                && current != null
                && isNumeric(current.operation())
                && current.phase().equals("active")
                && this.deferredExecutor != null
                && this.activeNumericPlan != null;
    }

    /**
     * Prepare one IE2 owner-scoped, metadata-only group. Input slots are
     * [encoded private template, physical input, physical output]; return
     * [canonical cache, encoded private template, physical input, physical output].
     * The owning ticker holds its transfer guard and publishes all changed slots
     * before replacing its cache. No balances, flags or slots are written here.
     *
     * <p>Null means no change or an unqualified group. The owner must not fall
     * back to an unconstrained repair. All before-images are durable before a
     * candidate is returned, even if the live output is occupied.
     */
    public synchronized ItemStack[] prepareIe2StorageTextureGroup(
            Location location, ItemStack[] before, ItemStack cached, int storedAmount) {
        if (!isNumericStorageRefreshActive()
                || location == null
                || location.getWorld() == null
                || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)
                || !location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                || before == null
                || before.length != IE2_TEXTURE_SLOTS.length
                || storedAmount <= 0
                || cached == null
                || cached.getAmount() != 1
                || cached.getType().isAir()) {
            return null;
        }
        Job current = this.job;
        NumericPackRefreshPlan plan = this.activeNumericPlan;
        try {
            var controller = Slimefun.getDatabaseManager().getBlockDataController();
            var data = controller.getBlockDataFromCache(location);
            if (data == null
                    || !data.isDataLoaded()
                    || data.isPendingRemove()
                    || controller.isInventoryMutationBlocked(location)
                    || !Integer.toString(storedAmount).equals(data.getData("stored_amount"))) {
                return null;
            }
            SlimefunItem owner = SlimefunItem.getById(data.getSfId());
            var menu = data.getBlockMenu();
            if (owner == null
                    || owner.getState() != ItemState.ENABLED
                    || !owner.getId().equals(data.getSfId())
                    || !IE2_STORAGE_CLASS.equals(owner.getClass().getName())
                    || menu == null
                    || menu.locked()
                    || menu.toInventory().getSize() <= IE2_TEXTURE_SLOTS[2]) {
                return null;
            }
            String voidExcess = data.getData("void_excess");
            // Match the actual menu slots, not merely the caller's encoded copy.
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], menu.getItemInSlot(IE2_TEXTURE_SLOTS[i]))) return null;
            }
            ItemStack encoded = before[0];
            if (encoded == null
                    || encoded.getAmount() != 1
                    || !encoded.hasItemMeta()
                    || encoded.getType() != cached.getType()) return null;
            ItemStack decoded = exactDetached(encoded);
            var meta = decoded.getItemMeta();
            Byte marker = meta.getPersistentDataContainer()
                    .get(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY, PersistentDataType.BYTE);
            if (marker == null) return null;
            meta.getPersistentDataContainer().remove(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY);
            if (!decoded.setItemMeta(meta) || !decoded.equals(cached)) return null;

            ItemModelEnableExecutor models = new ItemModelEnableExecutor(true, plan);
            ItemStack canonical = prepareSingleModel(models, decoded);
            if (canonical == null) return null;
            ItemStack updatedEncoded = exactDetached(canonical);
            var updatedMeta = updatedEncoded.getItemMeta();
            updatedMeta
                    .getPersistentDataContainer()
                    .set(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY, PersistentDataType.BYTE, marker);
            if (!updatedEncoded.setItemMeta(updatedMeta) || !sameExceptFirstModel(encoded, updatedEncoded)) return null;

            // An unrelated pending input is not storage balance. Preserve it
            // exactly if its model cannot be independently authorized.
            ItemStack input = before[1];
            ItemStack output = before[2];
            ItemStack updatedInput = isEmptySlot(input) ? input : prepareSingleModel(models, input);
            if (updatedInput == null && !isEmptySlot(input)) updatedInput = exactDetached(input);
            ItemStack updatedOutput = isEmptySlot(output) ? output : prepareSingleModel(models, output);
            // An occupied output has already been debited. Never relabel an
            // unrelated output or use its amount as proof of the cached identity.
            // Also accept a verified prior partial texture-only migration.
            if (!isEmptySlot(output) && (updatedOutput == null || !updatedOutput.isSimilar(canonical))) {
                return null;
            }
            ItemStack[] after = {updatedEncoded, updatedInput, updatedOutput};
            Map<String, ItemStack> originals = new LinkedHashMap<>();
            String prefix = "BLOCK_INVENTORY:" + data.getKey() + ":";
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], after[i])) {
                    if (before[i] == null || after[i] == null || !sameExceptFirstModel(before[i], after[i])) {
                        return null;
                    }
                    originals.put(prefix + IE2_TEXTURE_SLOTS[i], exactDetached(before[i]));
                }
            }
            if (originals.isEmpty()) return null;
            current.backup().items(originals);
            // Journal writes can be slow. Recheck ownership and every actual
            // slot after journaling; the caller checks again before publication.
            if (this.job != current
                    || this.activeNumericPlan != plan
                    || !isNumericStorageRefreshActive()
                    || controller.getBlockDataFromCache(location) != data
                    || data.isPendingRemove()
                    || !data.isDataLoaded()
                    || controller.isInventoryMutationBlocked(location)
                    || !matchesIe2StorageSettings(data, menu, Integer.toString(storedAmount), voidExcess)) return null;
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], menu.getItemInSlot(IE2_TEXTURE_SLOTS[i]))) return null;
            }
            return new ItemStack[] {canonical, updatedEncoded, updatedInput, updatedOutput};
        } catch (IOException | RuntimeException | LinkageError failure) {
            this.plugin
                    .getLogger()
                    .log(Level.WARNING, "IE2 storage texture preparation preserved its original group.", failure);
            return null;
        }
    }

    /**
     * At zero reserve the physical input/output are independent of the nullable
     * private identity. Never infer a cache from the already-debited output.
     * Returns [cache, encoded template, input, output] or null. The addon owns
     * the transfer guard, conditional publication, dirty callback and rollback.
     */
    public synchronized ItemStack[] prepareIe2ZeroReserveTextureGroup(
            Location location, ItemStack[] before, @javax.annotation.Nullable ItemStack cached) {
        if (!isNumericStorageRefreshActive()
                || location == null
                || location.getWorld() == null
                || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)
                || !location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                || before == null
                || before.length != IE2_TEXTURE_SLOTS.length) {
            return null;
        }
        Job current = this.job;
        NumericPackRefreshPlan plan = this.activeNumericPlan;
        try {
            var controller = Slimefun.getDatabaseManager().getBlockDataController();
            var data = controller.getBlockDataFromCache(location);
            if (data == null
                    || !data.isDataLoaded()
                    || data.isPendingRemove()
                    || controller.isInventoryMutationBlocked(location)
                    || !"0".equals(data.getData("stored_amount"))) return null;
            SlimefunItem owner = SlimefunItem.getById(data.getSfId());
            var menu = data.getBlockMenu();
            if (owner == null
                    || owner.getState() != ItemState.ENABLED
                    || !owner.getId().equals(data.getSfId())
                    || !IE2_STORAGE_CLASS.equals(owner.getClass().getName())
                    || menu == null
                    || menu.locked()
                    || menu.toInventory().getSize() <= IE2_TEXTURE_SLOTS[2]) return null;
            String voidExcess = data.getData("void_excess");
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], menu.getItemInSlot(IE2_TEXTURE_SLOTS[i]))) return null;
            }
            ItemStack[] prepared = prepareIe2ZeroReserveSlots(before, cached, new ItemModelEnableExecutor(true, plan));
            if (prepared == null) return null;
            Map<String, ItemStack> originals = new LinkedHashMap<>();
            String prefix = "BLOCK_INVENTORY:" + data.getKey() + ":";
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], prepared[i + 1])) {
                    if (before[i] == null
                            || prepared[i + 1] == null
                            || !sameExceptFirstModel(before[i], prepared[i + 1])) return null;
                    originals.put(prefix + IE2_TEXTURE_SLOTS[i], exactDetached(before[i]));
                }
            }
            if (originals.isEmpty()) return null;
            current.backup().items(originals);
            if (this.job != current
                    || this.activeNumericPlan != plan
                    || !isNumericStorageRefreshActive()
                    || controller.getBlockDataFromCache(location) != data
                    || data.isPendingRemove()
                    || !data.isDataLoaded()
                    || controller.isInventoryMutationBlocked(location)
                    || !matchesIe2StorageSettings(data, menu, "0", voidExcess)) return null;
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], menu.getItemInSlot(IE2_TEXTURE_SLOTS[i]))) return null;
            }
            return prepared;
        } catch (IOException | RuntimeException | LinkageError failure) {
            this.plugin
                    .getLogger()
                    .log(Level.WARNING, "IE2 zero-reserve texture preparation preserved its original group.", failure);
            return null;
        }
    }

    /**
     * A journaled IE2 group must still belong to the same unlocked menu and ledger settings.
     * A matching amount alone does not prove the owner's void policy remained unchanged.
     */
    static boolean matchesIe2StorageSettings(
            SlimefunBlockData data, BlockMenu menu, String storedAmount, String voidExcess) {
        return data != null
                && menu != null
                && data.getBlockMenu() == menu
                && !menu.locked()
                && storedAmount.equals(data.getData("stored_amount"))
                && Objects.equals(voidExcess, data.getData("void_excess"));
    }

    /** Prepare detached slots; the public wrapper must establish owner and zero-ledger authority first. */
    static ItemStack[] prepareIe2ZeroReserveSlots(
            ItemStack[] before, ItemStack cached, ItemModelEnableExecutor models) {
        if (before == null
                || before.length != IE2_TEXTURE_SLOTS.length
                || (isEmptySlot(before[1]) && isEmptySlot(before[2]))) return null;
        if (cached != null && (cached.getType().isAir() || cached.getAmount() != 1)) return null;
        ItemStack encoded = before[0];
        ItemStack canonical = cached == null ? null : exactDetached(cached);
        ItemStack updatedEncoded = isEmptySlot(encoded) ? encoded : exactDetached(encoded);

        // A viewer may have cleared the private icon while the zero cache still
        // remembers an old identity. Preserve both unless the exact marker and
        // decoded template agree; never manufacture a private template.
        if (cached != null
                && !isEmptySlot(encoded)
                && encoded.getAmount() == 1
                && encoded.getType() != org.bukkit.Material.BARRIER
                && encoded.hasItemMeta()) {
            ItemStack decoded = exactDetached(encoded);
            var meta = decoded.getItemMeta();
            Byte marker = meta.getPersistentDataContainer()
                    .get(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY, PersistentDataType.BYTE);
            if (marker != null) {
                meta.getPersistentDataContainer().remove(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY);
                if (!decoded.setItemMeta(meta)) return null;
                if (decoded.equals(cached)) {
                    ItemStack candidate = prepareSingleModel(models, decoded);
                    if (candidate != null) {
                        ItemStack candidateEncoded = exactDetached(candidate);
                        var candidateMeta = candidateEncoded.getItemMeta();
                        candidateMeta
                                .getPersistentDataContainer()
                                .set(ItemModelEnableExecutor.IE2_STORAGE_DISPLAY, PersistentDataType.BYTE, marker);
                        if (!candidateEncoded.setItemMeta(candidateMeta)
                                || !sameExceptFirstModel(encoded, candidateEncoded)) return null;
                        canonical = candidate;
                        updatedEncoded = candidateEncoded;
                    }
                }
            }
        }

        ItemStack[] prepared = {canonical, updatedEncoded, null, null};
        for (int i = 1; i < before.length; i++) {
            ItemStack physical = before[i];
            if (isEmptySlot(physical)) {
                prepared[i + 1] = physical;
                continue;
            }
            if (physical.getAmount() <= 0) return null;
            // Each physical stack needs its own exact ID and model authority.
            // Unknown custom models are retained, not forced to match the cache.
            ItemStack candidate = prepareSingleModel(models, physical);
            prepared[i + 1] = candidate == null ? exactDetached(physical) : candidate;
        }
        return prepared;
    }

    private static final int[] FLUFFY_TEXTURE_SLOTS = {31, 19, 20, 24, 25};
    private static final String FLUFFY_BARREL_CLASS = "io.ncbpfluffybear.fluffymachines.items.Barrel";
    private static final String FLUFFY_MINI_CLASS = "io.ncbpfluffybear.fluffymachines.items.MiniBarrel";

    /**
     * Prepare the private keyed template and both physical input/output pairs
     * for a real Fluffy Barrel or MiniBarrel. The addon owns publication and
     * transfer exclusion. No balance, menu, flags or capacity is written here.
     *
     * <p>Selection and return order: template 31, inputs 19/20, outputs 24/25.
     * A zero reserve with already-debited output remains eligible. An absent
     * or invalid private identity is never reconstructed from a count.
     */
    public synchronized ItemStack[] prepareFluffyBarrelTextureGroup(
            Location location, ItemStack[] before, int storedAmount) {
        if (!isNumericStorageRefreshActive()
                || location == null
                || location.getWorld() == null
                || !Slimefun.getSchedulerService().isOwnedByCurrentRegion(location)
                || !location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                || before == null
                || before.length != FLUFFY_TEXTURE_SLOTS.length
                || storedAmount < 0) {
            return null;
        }
        Job current = this.job;
        NumericPackRefreshPlan plan = this.activeNumericPlan;
        try {
            var controller = Slimefun.getDatabaseManager().getBlockDataController();
            var data = controller.getBlockDataFromCache(location);
            if (data == null
                    || !data.isDataLoaded()
                    || data.isPendingRemove()
                    || controller.isInventoryMutationBlocked(location)
                    || !Integer.toString(storedAmount).equals(data.getData("stored"))) return null;
            SlimefunItem owner = SlimefunItem.getById(data.getSfId());
            var menu = data.getBlockMenu();
            if (owner == null
                    || owner.getState() != ItemState.ENABLED
                    || !owner.getId().equals(data.getSfId())
                    || !(FLUFFY_BARREL_CLASS.equals(owner.getClass().getName())
                            || FLUFFY_MINI_CLASS.equals(owner.getClass().getName()))
                    || menu == null
                    || menu.locked()
                    || menu.toInventory().getSize() <= FLUFFY_TEXTURE_SLOTS[0]) {
                return null;
            }
            String trash = data.getData("trash");
            String holo = data.getData("holo");
            String capacity = data.getData("max-size");
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], menu.getItemInSlot(FLUFFY_TEXTURE_SLOTS[i]))) return null;
            }
            ItemStack[] after = prepareFluffySlots(before, storedAmount, new ItemModelEnableExecutor(true, plan));
            if (after == null) return null;
            Map<String, ItemStack> originals = new LinkedHashMap<>();
            String prefix = "BLOCK_INVENTORY:" + data.getKey() + ":";
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], after[i])) {
                    if (before[i] == null || after[i] == null || !sameExceptFirstModel(before[i], after[i])) {
                        return null;
                    }
                    originals.put(prefix + FLUFFY_TEXTURE_SLOTS[i], exactDetached(before[i]));
                }
            }
            if (originals.isEmpty()) return null;
            current.backup().items(originals);
            if (this.job != current
                    || this.activeNumericPlan != plan
                    || !isNumericStorageRefreshActive()
                    || controller.getBlockDataFromCache(location) != data
                    || data.getBlockMenu() != menu
                    || data.isPendingRemove()
                    || !data.isDataLoaded()
                    || menu.locked()
                    || controller.isInventoryMutationBlocked(location)
                    || !Integer.toString(storedAmount).equals(data.getData("stored"))
                    || !Objects.equals(trash, data.getData("trash"))
                    || !Objects.equals(holo, data.getData("holo"))
                    || !Objects.equals(capacity, data.getData("max-size"))) return null;
            for (int i = 0; i < before.length; i++) {
                if (!sameStorageSlot(before[i], menu.getItemInSlot(FLUFFY_TEXTURE_SLOTS[i]))) return null;
            }
            return after;
        } catch (IOException | RuntimeException | LinkageError failure) {
            this.plugin
                    .getLogger()
                    .log(Level.WARNING, "Fluffy Barrel texture preparation preserved its original group.", failure);
            return null;
        }
    }

    /**
     * Detached preparation only. Never trust a template's identity merely
     * because the same material or display name appears in its outputs.
     */
    static ItemStack[] prepareFluffySlots(ItemStack[] before, int storedAmount, ItemModelEnableExecutor models) {
        if (before == null
                || before.length != FLUFFY_TEXTURE_SLOTS.length
                || storedAmount < 0
                || (storedAmount == 0 && isEmptySlot(before[3]) && isEmptySlot(before[4]))) return null;
        ItemStack encoded = before[0];
        if (isEmptySlot(encoded)
                || encoded.getType() == Material.BARRIER
                || encoded.getAmount() != 1
                || !encoded.hasItemMeta()) return null;
        ItemStack decoded = exactDetached(encoded);
        var meta = decoded.getItemMeta();
        Integer marker = meta.getPersistentDataContainer()
                .get(ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY, PersistentDataType.INTEGER);
        if (!Integer.valueOf(1).equals(marker)) return null;
        meta.getPersistentDataContainer().remove(ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY);
        if (!decoded.setItemMeta(meta)) return null;

        ItemStack canonical = prepareSingleModel(models, decoded);
        if (canonical == null) return null;
        ItemStack updatedEncoded = exactDetached(canonical);
        var updatedMeta = updatedEncoded.getItemMeta();
        updatedMeta
                .getPersistentDataContainer()
                .set(ItemModelEnableExecutor.FLUFFY_STORAGE_DISPLAY, PersistentDataType.INTEGER, marker);
        if (!updatedEncoded.setItemMeta(updatedMeta) || !sameExceptFirstModel(encoded, updatedEncoded)) return null;

        ItemStack[] after = before.clone();
        after[0] = updatedEncoded;
        for (int i = 1; i < after.length; i++) {
            ItemStack original = before[i];
            if (isEmptySlot(original)) continue;
            if (original.getAmount() <= 0) return null;
            ItemStack candidate = prepareSingleModel(models, original);
            if (i >= 3) {
                // Both buffers have already been debited from stored. Refuse
                // unknown artwork or unrelated identities; do not make
                // incompatible output appear to belong to the reserve.
                if (candidate == null || !candidate.isSimilar(canonical)) return null;
                after[i] = candidate;
            } else {
                // Pending input has independent ownership; preserve an
                // unknown or incompatible item rather than coerce its model.
                after[i] = candidate != null && candidate.isSimilar(canonical) ? candidate : exactDetached(original);
            }
        }
        return after;
    }

    private static boolean isEmptySlot(ItemStack item) {
        return item == null || item.getType().isAir();
    }

    private static boolean sameStorageSlot(ItemStack first, ItemStack second) {
        return isEmptySlot(first) && isEmptySlot(second) || Objects.equals(first, second);
    }

    private static ItemStack exactDetached(ItemStack source) {
        ItemStack copy = new ItemStack(source.getType(), source.getAmount());
        if (!copy.setItemMeta(source.getItemMeta()) || !copy.equals(source)) {
            throw new IllegalStateException("Storage metadata could not be copied exactly");
        }
        return copy;
    }

    private static ItemStack prepareSingleModel(ItemModelEnableExecutor models, ItemStack source) {
        ItemStack candidate = exactDetached(source);
        ItemDoctorReport report = new ItemDoctorReport(true);
        models.inspectItem(candidate, report);
        if (report.getFailures() != 0
                || report.getItemModelConflicts() != 0
                || !sameExceptFirstModel(source, candidate)) return null;
        return candidate;
    }

    // Prove every other model lane and all remaining item data are unchanged.
    // Comparing only the first float or a Slimefun ID would be insufficient.
    private static boolean sameExceptFirstModel(ItemStack original, ItemStack candidate) {
        if (original.equals(candidate)) return true;
        if (original.getType() != candidate.getType()
                || original.getAmount() != candidate.getAmount()
                || !original.hasItemMeta()
                || !candidate.hasItemMeta()) return false;
        var first = original.getItemMeta();
        var second = candidate.getItemMeta();
        var oldModel = first.getCustomModelDataComponent();
        var newModel = second.getCustomModelDataComponent();
        var oldFloats = oldModel.getFloats();
        var newFloats = newModel.getFloats();
        if (newFloats.isEmpty()
                || !Float.isFinite(newFloats.getFirst())
                || newFloats.getFirst() <= 0
                || (!oldFloats.isEmpty() && Objects.equals(oldFloats.getFirst(), newFloats.getFirst()))
                || !oldFloats
                        .subList(Math.min(1, oldFloats.size()), oldFloats.size())
                        .equals(newFloats.subList(1, newFloats.size()))
                || !oldModel.getFlags().equals(newModel.getFlags())
                || !oldModel.getStrings().equals(newModel.getStrings())
                || !oldModel.getColors().equals(newModel.getColors())) return false;
        first.setCustomModelDataComponent(null);
        second.setCustomModelDataComponent(null);
        ItemStack firstCopy = new ItemStack(original.getType(), original.getAmount());
        ItemStack secondCopy = new ItemStack(candidate.getType(), candidate.getAmount());
        return firstCopy.setItemMeta(first) && secondCopy.setItemMeta(second) && firstCopy.equals(secondCopy);
    }

    public boolean scan(String operation, Consumer<SweepResult> completion) {
        if (!Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized()) {
            return false;
        }
        if (!isNumeric(operation)) {
            String label = "install".equals(operation) || "uninstall".equals(operation) ? operation : "cleanup";
            return startSweep(label, false, new ResourcePackModelExecutor(false, (id, item) -> {}), completion);
        }
        try {
            NumericPackRefreshPlan plan = numericPlan(operation);
            return this.startSweep(
                    operation,
                    false,
                    new ResourcePackModelExecutor(
                            false, (id, item) -> {}, ItemModelEnableExecutor.explicitPass(false, plan)),
                    completion);
        } catch (IOException | RuntimeException failure) {
            this.plugin.getLogger().log(Level.WARNING, "Numeric pack scan unavailable", failure);
            return false;
        }
    }

    public boolean scan(Consumer<SweepResult> completion) {
        return scan("cleanup", completion);
    }

    private ServerItemUpdate pendingUpdate;
    private volatile UpdateCatchup catchup;
    private String lastCatchup;
    private long catchupGeneration;

    UpdateCatchup catchup() {
        return stopping ? null : catchup;
    }

    private synchronized void endCatchup() {
        catchupGeneration++;
        var current = catchup;
        catchup = null;
        if (current != null) {
            current.close();
            lastCatchup = current.status();
        }
    }

    private synchronized void startCatchup(ResourcePackModelExecutor executor, Consumer<String> send) {
        if (isLegacyModelChangeBlocked() || deferredExecutor() != null) {
            send.accept("Catch-up unavailable while another operation owns inventories.");
            return;
        }
        var scheduler = Slimefun.getSchedulerService();
        var window = new UpdateCatchup(
                this,
                scheduler,
                executor,
                () -> !scheduler.isFolia() && plugin.getServer().getAverageTickTime() >= 45.0);
        if (!window.start()) {
            send.accept("Catch-up scheduler unavailable.");
            return;
        }
        catchup = window;
        send.accept(
                "Catch-up ON for returning players and naturally loaded storage until /sf doctor update off or restart. Journal "
                        + executor.physicalBackup().directory());
    }

    // This is a dedicated owner pass. Never run the live traversal or arm a join/load executor.
    private void updateNetworks(boolean resume, Consumer<String> send) {
        var registration = drawerOwner;
        if (registration == null
                || !registration.supportsItemUpdates()
                || !NetworksDrawerSession.Registration.eligible(registration.owner())) {
            send.accept(
                    "No paired Networks drawer owner. Back up first, set database.doctor-maintenance-only to true and restart with both updated JARs on Paper.");
            return;
        }
        if (!Bukkit.getOnlinePlayers().isEmpty()) {
            send.accept("Keep all players offline during Networks maintenance.");
            return;
        }
        if (blocksLegacyChange(
                        !checkpointRead
                                || stopping
                                || catchup != null
                                || isSweepActive()
                                || doctor.isServerRunActive()
                                || deferredExecutor() != null,
                        isNumericStorageRefreshActive(),
                        job == null ? null : job.phase())
                || !Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized()) {
            send.accept(
                    "Networks update blocked. Wait for registration and check /sf doctor rp status for active work.");
            return;
        }
        if (hasPendingDrawerRecovery() != resume) {
            send.accept(
                    resume
                            ? "No Networks drawer checkpoint to resume."
                            : "Preserve all receipts. For an interrupted item update use /sf doctor update networks resume. For a pack pass check /sf doctor rp status.");
            return;
        }
        var configured = Slimefun.getItemTextureService().snapshotConfiguredModels();
        String builds =
                plugin.getPluginMeta().getVersion() + "/" + city.norain.slimefun4.utils.EnvUtil.getBuildCommitID() + "/"
                        + registration.owner().getPluginMeta().getVersion();
        Path directory = plugin.getDataFolder().toPath();
        Path pending = drawerMarker();
        var pass = new ResourcePackPassProgress("networks", true, System.nanoTime());
        pass.drawerStatus = "Preparing Networks drawer checkpoint.";
        var result = new SweepResult(pass.loaded, new ItemDoctorReport(true), 0, 0, 0, false);
        Consumer<SweepResult> completion = ignored -> send.accept(pass.drawerStatus);
        if (!activePass.compareAndSet(null, pass)) {
            send.accept("Doctor is busy. Wait for the active pass to finish.");
            return;
        }
        send.accept("Starting Networks drawer item update. Keep players offline and check /sf doctor update status.");
        scheduleStep(pass, task -> Slimefun.getSchedulerService().runAsync(task), () -> {
            try {
                var plan = NumericPackRefreshPlan.load().forConfiguredModels(configured);
                var items = new NetworksItemUpdate(directory, plan, builds);
                Path backup = items.checkpoint(directory, pending, resume);
                pass.drawers = new NetworksDrawerSession(registration, plan, backup, pending, items);
                if (!currentDrawerOwner(pass)) throw new IOException("Networks owner changed before maintenance");
                try {
                    if (resume) pass.drawers.armRecovery();
                    else pass.drawers.arm();
                } finally {
                    drawersPending = drawerMarkerNotProvenAbsent(pending);
                }
                pass.drawerStatus = "Waiting for Networks drawer verification. Checkpoint " + backup;
                scheduleStep(
                        pass,
                        task -> Slimefun.getSchedulerService().run(task),
                        () -> awaitDrawers(pass, result, completion));
            } catch (IOException | RuntimeException | LinkageError failure) {
                deferDrawers(pass, result, completion, failure);
            }
        });
    }

    public void serverUpdate(String[] args, Consumer<String> send) {
        serverUpdate(args, send, () -> {});
    }

    public synchronized void serverUpdate(String[] args, Consumer<String> send, Runnable previewNetworks) {
        if ((args.length == 3 || args.length == 4 && args[3].equalsIgnoreCase("resume"))
                && args[2].equalsIgnoreCase("networks")) {
            updateNetworks(args.length == 4, send);
            return;
        }
        if (args.length == 3 && args[2].equalsIgnoreCase("off")) {
            endCatchup();
            send.accept("Item catch-up OFF. Existing repairs and journals are preserved.");
            return;
        }
        if (args.length == 3 && args[2].equalsIgnoreCase("status")) {
            send.accept(catchup == null ? "Item catch-up OFF" : "Item catch-up ON. Stop with /sf doctor update off.");
            if (catchup != null) send.accept(catchup.status());
            else if (lastCatchup != null) send.accept(lastCatchup);
            var pass = activePass.get();
            (pass == null ? lastPass : pass.running(System.nanoTime())).forEach(send);
            send.accept(
                    "Automatic inventory updates exclude private drawers. For pack checkpoints use /sf doctor rp status.");
            if (drawerOwner != null && drawerOwner.supportsItemUpdates())
                send.accept(
                        "Networks maintenance owner ready. Use the server console for /sf doctor update networks [resume].");
            if (!checkpointRead) send.accept(CHECKPOINT_UNAVAILABLE);
            if (hasPendingDrawerRecovery())
                send.accept("Networks drawer recovery pending. Preserve the backup and receipts.");
            if (pendingUpdate != null) send.accept("Pending update review " + pendingUpdate.review());
            return;
        }
        boolean storage = (args.length == 5
                        && args[2].equalsIgnoreCase("confirm")
                        && args[4].equalsIgnoreCase("storage"))
                || (args.length == 4 && args[2].equalsIgnoreCase("auto") && args[3].equalsIgnoreCase("storage"));
        if (storage) args = java.util.Arrays.copyOf(args, args.length - 1);
        UpdateMode mode;
        if (args.length == 3 && args[2].equalsIgnoreCase("scan")) mode = UpdateMode.REVIEW;
        else if (args.length == 4 && args[2].equalsIgnoreCase("confirm")) mode = UpdateMode.APPROVED;
        else if (args.length == 3 && args[2].equalsIgnoreCase("auto")) mode = UpdateMode.AUTO;
        else if (args.length == 3 && args[2].equalsIgnoreCase("catchup")) mode = UpdateMode.CATCHUP;
        else if (args.length == 4 && args[2].equalsIgnoreCase("auto") && args[3].equalsIgnoreCase("catchup"))
            mode = UpdateMode.AUTO_CATCHUP;
        else {
            send.accept(
                    "Use /sf doctor update auto [storage], catchup, off, status, scan, confirm <code> [storage], quantum bulk [world] or networks [resume].");
            return;
        }
        beginUpdate(mode, storage, mode == UpdateMode.APPROVED ? args[3] : "", send, previewNetworks);
    }

    private enum UpdateMode {
        REVIEW,
        APPROVED,
        AUTO,
        CATCHUP,
        AUTO_CATCHUP,
        STACK_SCAN,
        STACK_REPAIR
    }

    /** General Doctor uses its own read-only preview or a journaled, one-time automatic pass. */
    @org.jetbrains.annotations.ApiStatus.Internal
    public synchronized void checkStackCompatibility(boolean repair, Consumer<String> send) {
        beginUpdate(repair ? UpdateMode.STACK_REPAIR : UpdateMode.STACK_SCAN, false, "", send, () -> {});
    }

    private void beginUpdate(
            UpdateMode mode, boolean storage, String code, Consumer<String> send, Runnable previewNetworks) {
        boolean general = mode == UpdateMode.STACK_SCAN || mode == UpdateMode.STACK_REPAIR;
        boolean repair = mode != UpdateMode.STACK_SCAN && mode != UpdateMode.REVIEW;
        boolean automatic = mode != UpdateMode.REVIEW && mode != UpdateMode.APPROVED;
        boolean later = mode == UpdateMode.CATCHUP;
        boolean combined = mode == UpdateMode.AUTO_CATCHUP;
        if (catchup != null) {
            send.accept("Catch-up is already active. Use /sf doctor update off before another pass.");
            return;
        }
        if ((combined || later) && networksMenuOwner != null) {
            send.accept("Start catch-up after restarting Networks in gameplay mode.");
            return;
        }
        if (isLegacyModelChangeBlocked()
                || deferredExecutor() != null
                || !Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized()) {
            send.accept("Update blocked. Check /sf doctor rp status for active work, recovery or live repair.");
            return;
        }
        Path directory = plugin.getDataFolder().toPath();
        try {
            var plan = general ? stackPlan() : numericPlan("sync");
            var update = automatic
                    ? ServerItemUpdate.automatic(directory)
                    : repair ? pendingUpdate : new ServerItemUpdate(directory.resolve("doctor-updates"));
            if (mode == UpdateMode.APPROVED && (update == null || !update.authorize(code))) {
                send.accept(
                        "No matching approved preview. Check the code and review file or run /sf doctor update scan.");
                return;
            }
            if (!general || repair) pendingUpdate = null;
            var models = general
                    ? ItemModelEnableExecutor.stackPass(repair, plan, update)
                    : new ItemModelEnableExecutor(repair, plan, update);
            var journal = repair ? ResourcePackDoctorBackup.create(directory, "server-update") : null;
            var executor = repair
                    ? new ResourcePackModelExecutor(journal, models)
                    : new ResourcePackModelExecutor(false, (id, item) -> {}, models);
            if (storage || mode == UpdateMode.REVIEW) executor.includeStorageTemplates();
            if (later) {
                startCatchup(executor, send);
                return;
            }
            long requested = catchupGeneration;
            if (!startSweep(general ? "stack" : "update", repair, executor, result -> {
                finishUpdate(update, result, repair, general, send);
                if (combined) {
                    synchronized (this) {
                        if (requested == catchupGeneration
                                && !result.storageBusy()
                                && result.loaded().getFailures() == 0
                                && result.persisted().getFailures() == 0) {
                            startCatchup(executor, send);
                        } else send.accept("Catch-up remains off after cancellation or an incomplete pass.");
                    }
                }
            })) {
                send.accept("Update could not start. Scan again when Doctor is idle.");
                return;
            }
            if (combined)
                send.accept(
                        "Catch-up requested after the sweep. Use /sf doctor update off to cancel pending catch-up.");
            send.accept("Started item update "
                    + (repair ? "repair. Journal " + journal.directory() : "preview. No items will be written."));
            if (mode == UpdateMode.REVIEW) previewNetworks.run();
            send.accept(
                    "Offline players, unloaded vanilla storage and shops are excluded. Networks has its own report and authorization.");
            if (storage || mode == UpdateMode.REVIEW)
                send.accept(
                        "Loaded barrel and drawer templates require an idle, supported owner. Portable storage and BetterChests IE caches are never rewritten.");
        } catch (IOException | RuntimeException failure) {
            plugin.getLogger().log(Level.WARNING, "Unable to prepare item update", failure);
            send.accept("Could not prepare update. Check the server log and scan again.");
        }
    }

    private static NumericPackRefreshPlan stackPlan() throws IOException {
        var models = Slimefun.getItemTextureService().snapshotConfiguredModels();
        // A server with all mappings disabled can still check lore. No bundled target is enabled.
        return models.isEmpty()
                ? new NumericPackRefreshPlan(java.util.Map.of(), java.util.Map.of(), "presentation-only")
                : NumericPackRefreshPlan.load().forConfiguredModels(models);
    }

    private synchronized void finishUpdate(
            ServerItemUpdate update, SweepResult result, boolean repair, boolean general, Consumer<String> send) {
        var live = result.loaded();
        var saved = result.persisted();
        live.storageSummary().forEach(send);
        long failures = live.getFailures() + saved.getFailures();
        long candidates = live.getItemModelCandidates() + saved.getItemModelCandidates();
        send.accept("Item update " + (repair ? "repair" : "preview") + " | scanned "
                + (live.getScannedStacks() + saved.getScannedStacks()) + " | candidates " + candidates + " | updated "
                + (live.getItemModelRepairs() + saved.getItemModelRepairs()) + " | protected "
                + (live.getItemModelConflicts() + saved.getItemModelConflicts()) + " | failures " + failures);
        send.accept("Deferred encounters "
                + (live.getItemModelReadinessDeferrals() + saved.getItemModelReadinessDeferrals()) + " | deferred rows "
                + result.deferredRows() + " | cold cached rows " + result.coldCachedRows() + " | storage busy "
                + result.storageBusy());
        send.accept("Menu placeholders skipped " + (live.menuPlaceholders() + saved.menuPlaceholders())
                + " | live/backpack updates " + live.getItemModelRepairs() + " | saved stack updates "
                + saved.getItemModelRepairs() + " | rows saved " + result.rewrittenRows());
        if (plugin.getServer().getPluginManager().getPlugin("Networks") != null) {
            send.accept("Private Networks drawer templates are excluded from these totals. "
                    + "Use /sf doctor update status for separate offline maintenance.");
        }
        ServerItemUpdate.protectedCounts(live, saved).entrySet().stream()
                .sorted(java.util.Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(10)
                .forEach(entry -> send.accept("Protected " + entry.getKey() + " x " + entry.getValue()));
        if (general) {
            if (failures != 0 || result.storageBusy()) {
                send.accept(
                        "Stack check incomplete. Resolve the errors or busy storage and run /sf doctor scan again.");
            } else if (repair) {
                send.accept(
                        "Stack repair finished. Protected and deferred items were skipped. Check /sf doctor status for pending writes.");
            } else {
                send.accept(
                        "Stack scan finished. No changes. Back up first and pause automation before /sf doctor repair confirm.");
            }
        } else if (repair && failures == 0 && !result.storageBusy()) {
            send.accept(
                    "One-time update finished. Protected and deferred storage was skipped. Check /sf doctor update status for catch-up.");
        } else if (failures != 0 || result.storageBusy()) {
            send.accept("Run /sf doctor update scan again to verify coverage after resolving any errors.");
        } else if (candidates > 0) {
            try {
                String code = update.publish();
                pendingUpdate = update;
                send.accept("Review " + update.review()
                        + ". Only YES lines apply. Verify renamed items and lore individually.");
                send.accept("After a full backup, during maintenance run /sf doctor update confirm " + code
                        + " within 30 minutes.");
                if (live.storage.hasCandidates())
                    send.accept(
                            "To include eligible loaded Fluffy barrels and BetterChests drawers, append storage to that confirmation in the local console. Otherwise those templates stay unchanged.");
            } catch (IOException failure) {
                plugin.getLogger().log(Level.WARNING, "Item update review unavailable", failure);
                send.accept("Review could not be saved. No update authorized.");
            }
        }
    }

    private synchronized boolean startSweep(
            String operation, boolean repair, ResourcePackModelExecutor executor, Consumer<SweepResult> completion) {
        return startSweep(operation, repair, executor, completion, null);
    }

    private synchronized boolean startSweep(
            String operation,
            boolean repair,
            ResourcePackModelExecutor executor,
            Consumer<SweepResult> completion,
            NumericPackRefreshPlan plan) {
        if (executor == null || catchup != null || this.stopping || isSweepActive()) return false;
        // Recheck after setup: addon disable/unregister must never silently
        // turn a confirmed numeric pass into a partial, successful core-only pass.
        if (repair && isNumeric(operation) && executor.isNumericRefresh() && networksDrawerCoverageUnavailable()) {
            plugin.getLogger().warning(NETWORKS_COVERAGE_UNAVAILABLE);
            return false;
        }
        var pass = new ResourcePackPassProgress(operation, repair, System.nanoTime());
        // Only finishRefreshSetup supplies the checked plan, after any required restart.
        // A preview can run beside a saved checkpoint. Never infer a grant from that checkpoint.
        if (plan != null && repair && executor.isNumericRefresh() && isNumeric(operation)) {
            var registration = drawerOwner;
            if (registration != null) {
                pass.drawers = new NetworksDrawerSession(registration, plan, backupPath(), drawerMarker(), operation);
            } else if (drawersPending) {
                pass.drawerStatus = "Networks drawer recovery pending. Restore the matching owner before resume.";
                pass.loaded.failure();
            }
        }
        if (!activePass.compareAndSet(null, pass)) return false;
        boolean started = false;
        try {
            started = this.doctor.startResourcePackRun(
                    executor, pass, loaded -> scanPersisted(executor, pass, completion, 0));
            return started;
        } finally {
            if (!started) activePass.compareAndSet(pass, null);
        }
    }

    private boolean finishPass(ResourcePackPassProgress pass, List<String> summary) {
        synchronized (pass) {
            if (activePass.get() != pass) return false;
            lastPass = summary;
            return activePass.compareAndSet(pass, null);
        }
    }

    // Claim each handoff once. A rejected submission cannot leave status stuck or
    // let a late callback start an old database task after the next pass begins.
    private void scheduleStep(ResourcePackPassProgress pass, Function<Runnable, TaskHandle> scheduler, Runnable work) {
        var claimed = new AtomicBoolean();
        try {
            TaskHandle handle = scheduler.apply(() -> {
                if (claimed.compareAndSet(false, true) && activePass.get() == pass) work.run();
            });
            if (!handle.isCancelled()) return;
        } catch (RuntimeException | LinkageError failure) {
            plugin.getLogger().log(Level.WARNING, "Doctor pass scheduling failed.", failure);
        }
        if (claimed.compareAndSet(false, true) && finishPass(pass, pass.interrupted(System.nanoTime()))) {
            plugin.getLogger().warning("Doctor pass interrupted. Check /sf doctor rp status before retrying.");
        }
    }

    private void scanPersisted(
            ResourcePackModelExecutor executor,
            ResourcePackPassProgress pass,
            Consumer<SweepResult> completion,
            int attempt) {
        var database = pass.beginDatabase(attempt);
        var loaded = pass.loaded;
        boolean repair = loaded.isRepairMode();
        scheduleStep(pass, task -> Slimefun.getSchedulerService().runAsync(task), () -> {
            ItemDoctorReport persisted = database.report;
            long scanned = 0L;
            long rewritten = 0L;
            long deferred = 0L;
            long pendingNumericRows = 0L;
            long numericRowFailures = 0L;
            long coldCachedRows = 0L;
            long coldCachedOwners = 0L;
            boolean busy = false;
            try {
                if (this.stopping) {
                    throw new IOException("Server is stopping");
                }
                PersistedItemStorageMaintenance maintenance = new PersistedItemStorageMaintenance(
                        Slimefun.getDatabaseManager().getBlockDataController());
                boolean numeric = executor.isNumericRefresh();
                // Keep install/uninstall's historical unbound snapshot contract.
                // Numeric refresh needs parent identity captured under the same gates as its rows.
                List<PersistedItemStorageMaintenance.OwnedItemRecord> records;
                if (numeric) {
                    var snapshot = maintenance.snapshotOwned();
                    busy = !snapshot.available();
                    records = snapshot.records();
                    coldCachedRows = snapshot.coldCachedRows();
                    coldCachedOwners = snapshot.coldCachedOwners();
                } else {
                    var snapshot = maintenance.snapshot();
                    busy = !snapshot.available();
                    records = snapshot.records().stream()
                            .map(row -> new PersistedItemStorageMaintenance.OwnedItemRecord(row, null))
                            .toList();
                }
                if (!busy) {
                    database.total = records.size();
                    var requests = new ArrayList<PersistedItemStorageMaintenance.RewriteRequest>();
                    var ownedRequests = new ArrayList<PersistedItemStorageMaintenance.OwnedRewriteRequest>();
                    var preparedReports = new LinkedHashMap<String, PreparedRepairCounts>();
                    for (PersistedItemStorageMaintenance.OwnedItemRecord owned : records) {
                        var record = owned.record();
                        database.visited = ++scanned;
                        if (this.stopping) {
                            throw new IOException("Server is stopping");
                        }
                        if (numeric && !NumericRefreshInventoryOwners.allowsOwner(owned.ownerSlimefunId(), persisted)) {
                            ++deferred;
                            continue;
                        }
                        ItemStack item;
                        if (numeric) {
                            var decoded = attemptNumericRow(record::deserializeItem);
                            if (decoded.failure() != null) {
                                persisted.failure();
                                ++deferred;
                                if (++numericRowFailures <= 8) {
                                    logNumericRowFailure(record.identity(), decoded.failure());
                                }
                                continue;
                            }
                            item = decoded.value();
                        } else {
                            item = record.deserializeItem();
                        }
                        if (item == null) {
                            if (record.storedValue().isBinary()
                                    && record.storedValue().binaryCopy().length == 0) continue;
                            persisted.failure();
                            ++deferred;
                            continue;
                        }
                        if (numeric) {
                            // The inspected item is a detached database-row image.
                            // Retain observations now; count repairs only after a
                            // verified owner-bound write receipt identifies this row.
                            ItemDoctorReport staged = new ItemDoctorReport(repair);
                            boolean changed;
                            try {
                                changed = executor.inspectItem(item, staged, record.identity());
                            } finally {
                                persisted.mergeItemModels(staged, false);
                            }
                            if (staged.getFailures() != 0L) {
                                ++deferred;
                                continue;
                            }
                            if (!changed || !repair) continue;
                            ++pendingNumericRows;
                            if (preparedReports.putIfAbsent(
                                            record.identity(),
                                            new PreparedRepairCounts(
                                                    staged.getItemModelRepairs(), staged.getRepairedStacks()))
                                    != null) {
                                throw new IOException("Duplicate prepared persisted inventory row");
                            }
                        } else if (!executor.inspectItem(item, persisted, record.identity()) || !repair) {
                            continue;
                        }
                        PersistedItemStorageMaintenance.StoredItemValue replacement;
                        if (numeric) {
                            var encoded = attemptNumericRow(() -> {
                                var value = PersistedItemStorageMaintenance.StoredItemValue.current(item);
                                if (!ResourcePackModelExecutor.sameNumericSlot(item, value.deserialize())) {
                                    throw new IOException("Rewritten numeric database item failed round-trip");
                                }
                                return value;
                            });
                            if (encoded.failure() != null) {
                                persisted.failure();
                                // Already included in pendingNumericRows. Do not double-count deferrals.
                                if (++numericRowFailures <= 8) {
                                    logNumericRowFailure(record.identity(), encoded.failure());
                                }
                                continue;
                            }
                            replacement = encoded.value();
                        } else {
                            replacement = PersistedItemStorageMaintenance.StoredItemValue.current(item);
                            if (!item.equals((Object) replacement.deserialize())) {
                                throw new IOException("Rewritten database item failed round-trip");
                            }
                        }
                        // Journal errors remain fatal for the batch, never a row-local skip.
                        var journal = executor.physicalBackup();
                        if (journal == null) journal = this.job.backup();
                        journal.row(record.identity(), record.storedValue());
                        if (numeric) {
                            ownedRequests.add(
                                    new PersistedItemStorageMaintenance.OwnedRewriteRequest(owned, replacement));
                        } else {
                            requests.add(new PersistedItemStorageMaintenance.RewriteRequest(record, replacement));
                        }
                    }
                    if (repair && (!requests.isEmpty() || !ownedRequests.isEmpty())) {
                        database.saving = true;
                        PersistedItemStorageMaintenance.RewriteSummary result;
                        if (numeric) {
                            var receipt = maintenance.rewriteOwnedWithReceipt(ownedRequests);
                            result = receipt.summary();
                            accountVerifiedPersistedRepairs(persisted, preparedReports, receipt.verifiedIdentities());
                        } else {
                            result = maintenance.rewrite(requests);
                            deferred += (long) (result.stale() + result.loaded() + result.missing());
                        }
                        rewritten = result.rewritten();
                        busy = result.busy();
                        if (result.failures() != 0 || !result.rollbackComplete()) {
                            persisted.failure();
                        }
                    }
                }
            } catch (IOException | LinkageError | RuntimeException failure) {
                persisted.failure();
                this.plugin
                        .getLogger()
                        .log(
                                Level.WARNING,
                                "Resource-pack Doctor preserved unprocessed storage; use resume to retry.",
                                failure);
            }
            if (busy && attempt < 3 && !this.stopping) {
                database.retrying = true;
                scheduleStep(
                        pass,
                        task -> Slimefun.getSchedulerService().runLater(task, 20L),
                        () -> scanPersisted(executor, pass, completion, attempt + 1));
                return;
            }
            if (busy) {
                persisted.failure();
                if (pendingNumericRows == 0L) ++deferred;
            }
            // Includes stale, loaded, missing, busy and failed prepared numeric
            // rows exactly once. No candidate is a durable repair merely because
            // its detached serialization succeeded.
            deferred += pendingNumericRows - (executor.isNumericRefresh() ? rewritten : 0L);
            SweepResult result = new SweepResult(
                    loaded, persisted, scanned, rewritten, deferred, busy, coldCachedRows, coldCachedOwners);
            var session = pass.drawers;
            if (session == null || stopping || busy || loaded.getFailures() != 0 || persisted.getFailures() != 0) {
                if (session != null) pass.drawerStatus = "Networks drawers deferred after an incomplete pass.";
                completeSweep(pass, result, completion);
                return;
            }
            try {
                // The pass remains active through the owner's second connection and receipt retirement.
                if (!currentDrawerOwner(pass)) throw new IOException("Networks owner changed before maintenance");
                try {
                    session.arm();
                } finally {
                    drawersPending = !Files.notExists(drawerMarker(), LinkOption.NOFOLLOW_LINKS);
                }
                pass.drawerStatus = "Waiting for Networks drawer verification.";
                scheduleStep(
                        pass,
                        task -> Slimefun.getSchedulerService().run(task),
                        () -> awaitDrawers(pass, result, completion));
            } catch (IOException | RuntimeException | LinkageError failure) {
                deferDrawers(pass, result, completion, failure);
            }
        });
    }

    private Path drawerMarker() {
        return plugin.getDataFolder().toPath().resolve("networks-drawers.pending");
    }

    /**
     * A registered Slimefun item template does not prove that Networks' private SQL
     * stock was visited. Installed Networks requires its exact cooperating owner
     * before any confirmed numeric upgrade, even when the addon is disabled.
     * This is checked only on operator/startup paths, never during item ticks.
     */
    private boolean networksDrawerCoverageUnavailable() {
        var plugins = Bukkit.getPluginManager();
        Plugin networks = plugins == null ? null : plugins.getPlugin("Networks");
        return requiresNetworksDrawerCoverage(networks, drawerOwner);
    }

    static boolean requiresNetworksDrawerCoverage(Plugin installed, NetworksDrawerSession.Registration registration) {
        return installed != null
                && "Networks".equals(installed.getName())
                && (registration == null
                        || registration.owner() != installed
                        || !NetworksDrawerSession.Registration.eligible(installed));
    }

    // Only operator and startup paths use this check. Never add filesystem probes to item or ticker hot paths.
    private boolean hasPendingDrawerRecovery() {
        return drawersPending || drawerMarkerNotProvenAbsent(drawerMarker());
    }

    static boolean drawerMarkerNotProvenAbsent(Path marker) {
        try {
            return !Files.notExists(marker, LinkOption.NOFOLLOW_LINKS);
        } catch (SecurityException failure) {
            return true;
        }
    }

    /** Startup hint only. Keep unresolved receipts sealed. This never authorizes a database operation. */
    public synchronized boolean isNetworksMaintenancePending(Plugin owner) {
        if (stopping || !NetworksDrawerSession.Registration.eligible(owner)) return false;
        return hasPendingDrawerRecovery()
                || (job != null
                        && !requiresNewPreview(job)
                        && job.operation().equals("refresh")
                        && job.phase().equals("awaiting-restart")
                        && !job.backup().directory().equals(refreshRestartRequired));
    }

    /**
     * Read-only startup observation for the optional Networks owner. Unlike the legacy boolean hint,
     * unavailable authority or unreadable state cannot be mistaken for an absent checkpoint.
     * NO_PENDING_CHECKPOINT is not a grant, an admission decision or proof of completed migration.
     * The owner must still reconcile its own receipts, lifecycle and exclusive database lease.
     * Call on the primary thread on Paper, or the global tick thread on Folia. Folia
     * observation does not enable drawer registration, grants or migration on Folia.
     */
    public synchronized NetworksMaintenanceStatus getNetworksMaintenanceStatus(Plugin owner) {
        try {
            if (stopping || !NetworksDrawerSession.Registration.observationEligible(owner)) {
                return NetworksMaintenanceStatus.UNAVAILABLE;
            }
            if (hasPendingDrawerRecovery()) {
                return NetworksMaintenanceStatus.PENDING;
            }
            if (!checkpointRead || isSweepActive() || doctor.isServerRunActive() || isNumericStorageRefreshActive()) {
                return NetworksMaintenanceStatus.UNAVAILABLE;
            }
            var current = job;
            if (current != null && isNumeric(current.operation())) {
                if (current.phase().equals("prepared")
                        || current.backup().directory().equals(refreshRestartRequired)) {
                    return NetworksMaintenanceStatus.UNAVAILABLE;
                }
                // An idle sync never resumes at startup. Only the previously recognized, unchanged
                // journal can coexist with ordinary startup. The old sync still cannot authorize repair.
                if (requiresNewPreview(current)) {
                    String saved = historicalSync;
                    if (saved == null
                            || !current.operation().equals("sync")
                            || !current.phase().equals("active")
                            || !saved.equals(readNumericJournal(current.backup().directory()))) {
                        return NetworksMaintenanceStatus.UNAVAILABLE;
                    }
                    if (hasPendingDrawerRecovery()) return NetworksMaintenanceStatus.PENDING;
                }
                if (current.operation().equals("refresh") && current.phase().equals("awaiting-restart")) {
                    return NetworksMaintenanceStatus.PENDING;
                }
            }
            return NetworksDrawerSession.Registration.observationEligible(owner)
                    ? NetworksMaintenanceStatus.NO_PENDING_CHECKPOINT
                    : NetworksMaintenanceStatus.UNAVAILABLE;
        } catch (RuntimeException | LinkageError failure) {
            return NetworksMaintenanceStatus.UNAVAILABLE;
        }
    }

    /** Register before starting a sweep. The callback must schedule rather than block on database work. */
    public synchronized boolean registerNetworksDrawerMaintenance(
            Plugin owner, Consumer<NetworksDrawerGrant> callback) {
        return registerDrawerOwner(owner, callback, false);
    }

    /** Opt into explicit item updates as well as the existing numeric-only grants. */
    public synchronized boolean registerNetworksItemUpdateMaintenance(
            Plugin owner, Consumer<NetworksDrawerGrant> callback) {
        return registerDrawerOwner(owner, callback, true);
    }

    private boolean registerDrawerOwner(Plugin owner, Consumer<NetworksDrawerGrant> callback, boolean itemUpdates) {
        if (stopping
                || isSweepActive()
                || drawerOwner != null
                || callback == null
                || !NetworksDrawerSession.Registration.eligible(owner)
                || callback.getClass().getClassLoader() != owner.getClass().getClassLoader()) return false;
        drawerOwner = new NetworksDrawerSession.Registration(owner, callback, itemUpdates);
        networksMenuOwner = owner;
        return true;
    }

    synchronized void unregisterNetworksDrawerMaintenance(Plugin owner) {
        if (drawerOwner != null && drawerOwner.owner() == owner) drawerOwner = null;
        if (networksMenuOwner == owner) networksMenuOwner = null;
    }

    /** Read-only identity check for storage workers. Never rediscover plugins or issue grants here. */
    public boolean isNetworksMaintenanceDefinition(SlimefunItem item) {
        var owner = networksMenuOwner;
        return owner != null
                && !stopping
                && item != null
                && item.getClass().getClassLoader() == owner.getClass().getClassLoader()
                && item.getState() == ItemState.ENABLED
                && item.getAddon() == owner
                && item.isHidden()
                && !item.isTicking()
                && "networks:networks_doctor_maintenance_only"
                        .equals(item.getItemGroup().getKey().toString());
    }

    private boolean currentDrawerOwner(ResourcePackPassProgress pass) {
        return !stopping
                && activePass.get() == pass
                && pass.drawers != null
                && drawerOwner == pass.drawers.registration;
    }

    /** Compatibility entry point: only a verified replacement is returned. */
    public ItemStack prepareNetworksDrawerTemplate(NetworksDrawerGrant grant, ItemStack before) {
        return classifyNetworksDrawerTemplate(grant, before).replacement();
    }

    /**
     * Classify one detached template on the owning server thread. No SQL, cache or ledger writes.
     * Recheck the same live grant after preparation; results cannot outlive authorization.
     * A preserved conflict is not proof of matcher compatibility or full migration.
     */
    public NetworksDrawerPreparation classifyNetworksDrawerTemplate(NetworksDrawerGrant grant, ItemStack before) {
        var pass = activePass.get();
        if (grant == null
                || pass == null
                || !currentDrawerOwner(pass)
                || grant != pass.drawers.grant
                || !grant.getAsBoolean()
                || !NetworksDrawerSession.Registration.eligible(pass.drawers.registration.owner())) {
            return NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.UNAUTHORIZED);
        }
        var result = pass.drawers.items == null
                ? classifyDrawerTemplate(pass.drawers.plan, before)
                : pass.drawers.items.classify(before, pass.drawers.plan, this);
        return grant.getAsBoolean()
                        && currentDrawerOwner(pass)
                        && NetworksDrawerSession.Registration.eligible(pass.drawers.registration.owner())
                ? result
                : NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.UNAUTHORIZED);
    }

    static ItemStack drawerCandidate(NumericPackRefreshPlan plan, ItemStack before) {
        return classifyDrawerTemplate(plan, before).replacement();
    }

    static NetworksDrawerPreparation classifyDrawerTemplate(NumericPackRefreshPlan plan, ItemStack before) {
        try {
            if (isEmptySlot(before) || before.getAmount() <= 0) {
                return NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.DEFERRED);
            }
            var meta = before.getItemMeta();
            if (meta instanceof org.bukkit.inventory.meta.BlockStateMeta
                    || meta instanceof org.bukkit.inventory.meta.BundleMeta) {
                return NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.DEFERRED);
            }
            String id = Slimefun.getItemDataService().getItemData(before).orElse(null);
            if (id == null) {
                // Only absence of all PDC can establish a non-target here. Malformed IDs,
                // guide identities and unknown private owner keys must remain deferred.
                return NetworksDrawerPreparation.withoutReplacement(
                        meta != null && meta.getPersistentDataContainer().isEmpty()
                                ? NetworksDrawerPreparation.Disposition.NOT_TARGET
                                : NetworksDrawerPreparation.Disposition.DEFERRED);
            }
            var definition = SlimefunItem.getById(id);
            if (definition == null || definition.getState() != ItemState.ENABLED || !id.equals(definition.getId())) {
                return NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.DEFERRED);
            }
            if (!before.hasItemMeta()) {
                return NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.DEFERRED);
            }
            ItemStack after = before.clone();
            if (before == after || !ResourcePackModelExecutor.sameNumericSlot(before, after)) {
                return NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.FAILED);
            }
            var report = new ItemDoctorReport(true);
            var models = new ItemModelEnableExecutor(true, plan);
            boolean changed = models.inspectItem(after, report);
            boolean unchanged = ResourcePackModelExecutor.sameNumericSlot(before, after);
            boolean verified = changed && !unchanged && sameExceptFirstModel(before, after);
            var disposition = NetworksDrawerPreparation.classifyInspection(report, changed, unchanged, verified);
            return new NetworksDrawerPreparation(
                    disposition, disposition == NetworksDrawerPreparation.Disposition.REPLACEMENT ? after : null);
        } catch (RuntimeException | LinkageError failure) {
            return NetworksDrawerPreparation.withoutReplacement(NetworksDrawerPreparation.Disposition.FAILED);
        }
    }

    private void awaitDrawers(ResourcePackPassProgress pass, SweepResult result, Consumer<SweepResult> completion) {
        var session = pass.drawers;
        var grant = session.grant;
        try {
            requireDrawerOwner(pass);
            if (grant != null && grant.getAsBoolean() && !grant.renewalDue()) {
                scheduleStep(
                        pass,
                        task -> Slimefun.getSchedulerService().runLater(task, 5L),
                        () -> awaitDrawers(pass, result, completion));
                return;
            }
            // A worker can complete while a renewal is due. Read terminal success last.
            if (grant != null && !grant.renewalDue() && !grant.verified()) {
                throw new IOException("Networks drawer grant expired or closed");
            }
            // Pause the poll chain for dispatch, renewal or completion. Keep journal I/O and YAML off the tick.
            scheduleStep(pass, task -> Slimefun.getSchedulerService().runAsync(task), () -> {
                try {
                    session.requireArmed();
                    var bundled = NumericPackRefreshPlan.load();
                    scheduleStep(pass, task -> Slimefun.getSchedulerService().run(task), () -> {
                        try {
                            requireDrawerOwner(pass);
                            requireDrawerPolicy(session, bundled);
                            if (session.grant != grant) throw new IOException("Networks drawer grant changed");
                            if (grant == null) {
                                session.dispatch(() -> currentDrawerOwner(pass));
                            } else if (grant.verified()) {
                                retireDrawers(pass, result, completion);
                                return;
                            } else if (!grant.renewAfterValidation() && !grant.verified()) {
                                throw new IOException("Networks drawer grant expired during renewal");
                            }
                            awaitDrawers(pass, result, completion);
                        } catch (IOException | RuntimeException | LinkageError failure) {
                            deferDrawers(pass, result, completion, failure);
                        }
                    });
                } catch (IOException | RuntimeException | LinkageError failure) {
                    deferDrawers(pass, result, completion, failure);
                }
            });
        } catch (IOException | RuntimeException | LinkageError failure) {
            deferDrawers(pass, result, completion, failure);
        }
    }

    private void requireDrawerOwner(ResourcePackPassProgress pass) throws IOException {
        if (!currentDrawerOwner(pass)
                || !NetworksDrawerSession.Registration.eligible(pass.drawers.registration.owner())
                || (pass.drawers.items != null
                        && (!pass.drawers.registration.supportsItemUpdates()
                                || !Bukkit.getOnlinePlayers().isEmpty()))
                || !Slimefun.getRegistryRuntimeService().getSnapshot().isInitialRegistrationFinalized()) {
            throw new IOException("Networks drawer owner or registry unavailable");
        }
    }

    private void requireDrawerPolicy(NetworksDrawerSession session, NumericPackRefreshPlan bundled) throws IOException {
        if (session.items != null) {
            if (!session.plan.equals(
                    bundled.forConfiguredModels(Slimefun.getItemTextureService().snapshotConfiguredModels())))
                throw new IOException("Networks drawer item update policy changed");
            return;
        }
        var current = job;
        if (current == null
                || !current.phase().equals("active")
                || !session.directory.equals(current.backup().directory())
                || !isNumeric(current.operation())) {
            throw new IOException("Networks drawer operation changed");
        }
        var policy = current.operation().equals("sync")
                ? bundled.forConfiguredModels(Slimefun.getItemTextureService().snapshotConfiguredModels())
                : bundled;
        if (!session.plan.equals(policy)) throw new IOException("Networks drawer policy changed");
    }

    private void retireDrawers(ResourcePackPassProgress pass, SweepResult result, Consumer<SweepResult> completion) {
        scheduleStep(pass, task -> Slimefun.getSchedulerService().runAsync(task), () -> {
            try {
                if (!currentDrawerOwner(pass)) throw new IOException("Networks owner changed before verification");
                pass.drawers.retire();
                // Publish retirement only after successful marker I/O, and serialize the final
                // owner release with shutdown and unregister. Do not hold the monitor during I/O.
                if (!publishDrawerRetirement(pass)) {
                    // Unregister or shutdown won after deletion. Keep the original recovery signal
                    // for this process and the next startup, without granting any further writes.
                    pass.drawers.ensurePending();
                    throw new IOException("Networks owner changed during retirement");
                }
                pass.drawerStatus = "Networks owner reported verified drawer maintenance. "
                        + "Check the final Networks verification in the log before restarting for gameplay. "
                        + "If it is missing, keep gameplay off and preserve the backup and receipts.";
                completeSweep(pass, result, completion);
            } catch (IOException | RuntimeException | LinkageError failure) {
                deferDrawers(pass, result, completion, failure);
            }
        });
    }

    private synchronized boolean publishDrawerRetirement(ResourcePackPassProgress pass) {
        if (!currentDrawerOwner(pass)) return false;
        // Never reuse a pre-hydration callback once the owner may have admitted gameplay.
        drawerOwner = null;
        drawersPending = false;
        pass.drawers.grant.acknowledgeRetirement();
        return true;
    }

    private void deferDrawers(
            ResourcePackPassProgress pass, SweepResult result, Consumer<SweepResult> completion, Throwable failure) {
        var grant = pass.drawers == null ? null : pass.drawers.grant;
        if (grant != null) grant.close();
        result.persisted().failure();
        pass.drawerStatus =
                "Networks drawers unverified. Preserve all backups and receipts. Check the log before retrying.";
        plugin.getLogger().log(Level.WARNING, pass.drawerStatus, failure);
        completeSweep(pass, result, completion);
    }

    private void completeSweep(ResourcePackPassProgress pass, SweepResult result, Consumer<SweepResult> completion) {
        result.persisted().markComplete();
        scheduleStep(pass, task -> Slimefun.getSchedulerService().run(task), () -> {
            if (finishPass(pass, pass.finished(result, System.nanoTime()))) completion.accept(result);
        });
    }

    private void logNumericRowFailure(String identity, Throwable failure) {
        this.plugin
                .getLogger()
                .log(
                        Level.WARNING,
                        "Numeric texture refresh preserved unreadable or unencodable row " + identity,
                        failure);
    }

    // Only detached codec work is isolated. Journal, write and receipt errors
    // must still stop the batch. A successful null decode is an empty row,
    // not a codec exception; the caller checks the saved representation.
    @FunctionalInterface
    interface NumericRowOperation<T> {
        T run() throws IOException;
    }

    record NumericRowResult<T>(T value, Throwable failure) {}

    static <T> NumericRowResult<T> attemptNumericRow(NumericRowOperation<T> operation) {
        try {
            return new NumericRowResult<>(operation.run(), null);
        } catch (IOException | RuntimeException | LinkageError failure) {
            return new NumericRowResult<>(null, failure);
        }
    }

    record PreparedRepairCounts(long models, long stacks) {}

    static void accountVerifiedPersistedRepairs(
            ItemDoctorReport report, Map<String, PreparedRepairCounts> prepared, java.util.Set<String> verified) {
        if (!prepared.keySet().containsAll(verified)) {
            throw new IllegalStateException("Persisted write receipt contains an unknown row");
        }
        long models = 0L;
        long stacks = 0L;
        for (String identity : verified) {
            PreparedRepairCounts counts = prepared.get(identity);
            models = Math.addExact(models, counts.models());
            stacks = Math.addExact(stacks, counts.stacks());
        }
        report.recordVerifiedItemModelRepairs(models, stacks);
    }

    ItemDoctorReport numericOpenReport() {
        return numericOpens;
    }

    ItemDoctorReport numericPlayerReport() {
        var window = catchup();
        return window == null ? numericPlayers : window.players;
    }

    ItemDoctorReport numericTileReport() {
        return numericTiles;
    }

    private String numericOpenStatus() {
        return " Live top inventories since startup (events): managed "
                + numericOpens.getItemModelManagedOwnerDeferrals() + ", unresolved "
                + numericOpens.getItemModelUnresolvedOwnerDeferrals() + ", not ready "
                + numericOpens.getItemModelReadinessDeferrals() + ", failures " + numericOpens.getFailures() + "."
                + " Live player slots since startup (events): repaired " + numericPlayers.getItemModelRepairs()
                + ", not ready " + numericPlayers.getItemModelReadinessDeferrals()
                + ", failures " + numericPlayers.getFailures() + "."
                + " Live physical chunks since startup (events): repaired " + numericTiles.getItemModelRepairs()
                + ", not ready " + numericTiles.getItemModelReadinessDeferrals()
                + ", failures " + numericTiles.getFailures() + ".";
    }

    public String status() {
        return String.join(" ", statusLines());
    }

    /** Keep the active preview or repair separate from the saved authorization and session totals. */
    public List<String> statusLines() {
        var lines = new ArrayList<String>();
        var pass = activePass.get();
        lines.addAll(pass == null ? lastPass : pass.running(System.nanoTime()));
        if (!checkpointRead) {
            lines.add(CHECKPOINT_UNAVAILABLE);
            return List.copyOf(lines);
        }
        boolean pending = hasPendingDrawerRecovery();
        boolean unavailable = networksDrawerCoverageUnavailable();
        if (pending) {
            lines.add("Networks drawer verification pending. Keep the current backup and receipts.");
        }
        if (unavailable) {
            lines.add(NETWORKS_COVERAGE_UNAVAILABLE);
        }
        Job current = this.job;
        if (current == null) {
            lines.add("Live upgrade repair OFF. No saved resource-pack operation.");
        } else if (requiresNewPreview(current)) {
            lines.add(checkpointAdvice(current));
        } else if (isNumeric(current.operation())) {
            String phase = current.phase().equals("active") ? "checkpoint ready" : current.phase();
            // The one-use drawer owner retires on success. Its absence blocks further work,
            // including live repair, without invalidating the previous pass.
            String live = (pending || unavailable) && !isNumericStorageRefreshActive()
                    ? "Live upgrade repair OFF."
                    : liveStatus();
            lines.add("Saved " + current.operation() + ": " + phase + ". " + live);
            lines.add(numericOpenStatus().strip());
        } else {
            lines.add("Saved " + current.operation() + ": " + current.phase()
                    + (this.deferredExecutor == null ? " (join/load cleanup paused)" : " (join/load cleanup active)"));
        }
        return List.copyOf(lines);
    }

    public Path backupPath() {
        return this.job == null ? null : this.job.backup().directory();
    }

    public boolean isSweepActive() {
        return activePass.get() != null;
    }

    ResourcePackModelExecutor deferredExecutor() {
        var window = catchup();
        return window == null ? packExecutor() : window.executor;
    }

    private ResourcePackModelExecutor packExecutor() {
        return this.stopping ? null : this.deferredExecutor;
    }

    synchronized void shutdown() {
        this.stopping = true;
        endCatchup();
        this.drawerOwner = null;
        this.networksMenuOwner = null;
        this.deferredExecutor = null;
        this.activeNumericPlan = null;
    }

    private String configuredSha1() {
        String value = CuriositiesConfig.getConfig().getString("resource-pack.sha1");
        return value == null ? "" : value;
    }

    private Path stateFile() {
        return this.plugin.getDataFolder().toPath().resolve("resource-pack-doctor.yml");
    }

    private void saveState() throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema", (Object) 1);
        yaml.set("operation", (Object) this.job.operation());
        yaml.set("ownership", (Object) this.job.owner().configValue());
        yaml.set("phase", (Object) this.job.phase());
        yaml.set("backup", (Object) this.job.backup().directory().getFileName().toString());
        ResourcePackDoctorBackup.atomicWrite(this.stateFile(), yaml.saveToString());
    }

    private record Job(
            String operation, ResourcePackOwnershipMode owner, String phase, ResourcePackDoctorBackup backup) {
        Job withPhase(String phase) {
            return new Job(this.operation, this.owner, phase, this.backup);
        }
    }

    public record NumericUpgradeAvailability(boolean available, String reason) {}

    public record BeginResult(boolean accepted, String message, Path backup) {}

    public record SweepResult(
            ItemDoctorReport loaded,
            ItemDoctorReport persisted,
            long persistedRows,
            long rewrittenRows,
            long deferredRows,
            boolean storageBusy,
            long coldCachedRows,
            long coldCachedOwners) {
        public SweepResult(
                ItemDoctorReport loaded,
                ItemDoctorReport persisted,
                long persistedRows,
                long rewrittenRows,
                long deferredRows,
                boolean storageBusy) {
            this(loaded, persisted, persistedRows, rewrittenRows, deferredRows, storageBusy, 0L, 0L);
        }

        public String description() {
            return "Resource-pack Doctor pass: " + this.loaded.getScannedStacks() + " live/backpack stacks scanned, "
                    + this.loaded.getItemModelRepairs() + " model overrides updated; " + this.persistedRows
                    + " unloaded inventory rows scanned, " + this.rewrittenRows + " rows saved, " + this.deferredRows
                    + " rows deferred; " + this.loaded.getItemModelReadinessDeferrals()
                    + " live targets deferred for readiness; "
                    + this.coldCachedRows + " saved rows across " + this.coldCachedOwners
                    + " cold cached owners protected; "
                    + (this.loaded.getFailures() + this.persisted.getFailures()) + " failures.";
        }
    }
}
