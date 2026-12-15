package io.github.thebusybiscuit.slimefun4.core.guide.options;

import io.github.thebusybiscuit.slimefun4.api.runtime.MachineRuntimeSnapshot;
import io.github.thebusybiscuit.slimefun4.api.storage.StorageRuntimeSnapshot;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuide;
import io.github.thebusybiscuit.slimefun4.core.guide.SlimefunGuideMode;
import io.github.thebusybiscuit.slimefun4.core.services.ExternalResourcePackService;
import io.github.thebusybiscuit.slimefun4.core.services.stability.ItemDoctorReport;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import io.github.thebusybiscuit.slimefun4.utils.ChestMenuUtils;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/** Administrative Slimefun Doctor controls exposed from the Guide settings menu. */
final class DoctorGuideMenu {

    private static final int PLAYER_PAGE_SIZE = 45;
    private static final String DOCTOR_WIKI_URL =
            "https://github.com/wickidcow/Slimefun-Legacy/wiki/Slimefun-Doctor-Commands";

    private DoctorGuideMenu() {}

    private static boolean requireRecoveryAccess(@Nonnull Player player) {
        if (player.hasPermission("slimefun.command.doctor")) {
            return true;
        }

        player.sendMessage(Component.text(
                "The Slimefun Recovery Center is restricted to server operators/admins.", NamedTextColor.RED));
        return false;
    }

    static void open(@Nonnull Player player, @Nullable ItemStack guide) {
        if (!requireRecoveryAccess(player)) {
            return;
        }

        ItemStack returnGuide = guide == null ? SlimefunGuide.getItem(SlimefunGuideMode.SURVIVAL_MODE) : guide.clone();
        ExternalResourcePackService packService = new ExternalResourcePackService(Slimefun.instance());
        var textures = Slimefun.getItemTextureService();
        boolean packAttention = packService.hasOwnershipContradiction()
                || (packService.isDeliveryEnabled()
                        && (!packService.isConfiguredUrlValid() || !packService.isConfiguredSha1Valid()));
        DoctorGuideAssistant.Recommendation recommendation = DoctorGuideAssistant.recommend();

        ChestMenu menu = new ChestMenu("&6&lSlimefun Recovery Center");
        menu.setSize(45);
        menu.setEmptySlotsClickable(false);
        fill(menu, 45);

        menu.addItem(
                4,
                menuItem(
                        recommendation.issueCount() > 0 ? Material.COMPASS : Material.RECOVERY_COMPASS,
                        recommendation.issueCount() > 0
                                ? "&e&lRecommended Recovery: " + recommendation.title()
                                : "&a&lRecovery Assistant: " + recommendation.title(),
                        "",
                        "&7" + recommendation.detail(),
                        "",
                        recommendation.issueCount() > 0
                                ? "&7Affected/attention count: &e" + recommendation.issueCount()
                                : "&aNo immediate repair lane is required.",
                        "",
                        "&eClick to open the recommended safe next step"));
        menu.addMenuClickHandler(4, (clickedPlayer, slot, item, action) -> {
            routeRecommendation(clickedPlayer, returnGuide, recommendation);
            return false;
        });

        menu.addItem(
                10,
                menuItem(
                        packAttention ? Material.REDSTONE : Material.PAINTING,
                        "&6Resource Pack & Item Textures",
                        "",
                        "&7Manage Legacy pack delivery and item textures",
                        "&7without mixing sender controls with item repairs.",
                        "",
                        "&7Ownership: &e" + packService.getOwnershipMode(),
                        "&7Sender: " + (packService.isDeliveryEnabled() ? "&aEnabled" : "&7Disabled"),
                        "&7Preflight: " + (packAttention ? "&cNeeds review" : "&aNo obvious contradiction"),
                        "&7Bundled mappings active: &e" + textures.getHostedPackEnabledMappingCount(),
                        "&7Mappings available: &e" + textures.getHostedPackEnableCandidateCount(),
                        "",
                        "&eClick to open resource-pack recovery"));
        menu.addMenuClickHandler(10, (clickedPlayer, slot, item, action) -> {
            openResourcePackRecovery(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                12,
                menuItem(
                        Material.PLAYER_HEAD,
                        "&6Player & Item Repair",
                        "",
                        "&7Inspect or repair one item/player instead of",
                        "&7starting a server-wide Doctor repair.",
                        "",
                        "&7Includes hand inspection, hand repair,",
                        "&7inventory inspection and online-player repair.",
                        "&eClick to open"));
        menu.addMenuClickHandler(12, (clickedPlayer, slot, item, action) -> {
            openPlayerItemRepair(clickedPlayer, returnGuide);
            return false;
        });

        long dependencyProblems = DoctorGuideAssistant.dependencyProblemCount();
        long addonCompatibilityProblems = DoctorGuideAssistant.addonCompatibilityAttentionCount();
        long addonFailures = DoctorGuideAssistant.addonRuntimeFailureCount();
        menu.addItem(
                14,
                menuItem(
                        dependencyProblems > 0 || addonCompatibilityProblems > 0 || addonFailures > 0
                                ? Material.REDSTONE_BLOCK
                                : Material.EMERALD_BLOCK,
                        "&dAddon & Dependency Health",
                        "",
                        "&7Required dependency problems: "
                                + (dependencyProblems == 0 ? "&a0" : "&c" + dependencyProblems),
                        "&7Compatibility attention: "
                                + (addonCompatibilityProblems == 0 ? "&a0" : "&e" + addonCompatibilityProblems),
                        "&7Active addon callback records: " + (addonFailures == 0 ? "&a0" : "&e" + addonFailures),
                        "",
                        "&7Compatibility, dependency, addon Doctor,",
                        "&7registry and cross-fork API diagnostics.",
                        "&eClick to inspect"));
        menu.addMenuClickHandler(14, (clickedPlayer, slot, item, action) -> {
            openAddonDependencyHealth(clickedPlayer, returnGuide);
            return false;
        });

        MachineRuntimeSnapshot machines = Slimefun.getMachineRuntimeService().getSnapshot();
        StorageRuntimeSnapshot storage = Slimefun.getStorageRuntimeService().getSnapshot();
        boolean runtimeAttention = machines.getActiveMachineFailures() > 0
                || machines.getPausedMachineCircuits() > 0
                || storage.getPendingWrites() > 0
                || Slimefun.getExternalIntegrationService().getActiveFailureCount() > 0;
        menu.addItem(
                16,
                menuItem(
                        runtimeAttention ? Material.REDSTONE_TORCH : Material.LEVER,
                        runtimeAttention ? "&cRuntime Recovery - Attention" : "&aRuntime & Storage Health",
                        "",
                        "&7Machine failures: &e" + machines.getActiveMachineFailures(),
                        "&7Paused circuits: &e" + machines.getPausedMachineCircuits(),
                        "&7Pending writes: &e" + storage.getPendingWrites(),
                        "&7External failures: &e"
                                + Slimefun.getExternalIntegrationService().getActiveFailureCount(),
                        "",
                        "&eClick for diagnostics and guarded retries"));
        menu.addMenuClickHandler(16, (clickedPlayer, slot, item, action) -> {
            openRuntimeRecovery(clickedPlayer, returnGuide);
            return false;
        });

        addOtherDoctorFixesButton(menu, returnGuide);

        menu.addItem(
                20,
                menuItem(
                        Material.COMPASS,
                        "&3Advanced System Health",
                        "",
                        "&7Detailed health dashboard for:",
                        "&7items, storage, machines, addons, proxy,",
                        "&7resource packs, performance and upgrades.",
                        "",
                        "&eClick to open"));
        menu.addMenuClickHandler(20, (clickedPlayer, slot, item, action) -> {
            DoctorOperationsCenterMenu.open(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                24,
                menuItem(
                        Material.PAPER,
                        "&fSupport & Diagnostics Summary",
                        "",
                        "&7One compact view for issue reports:",
                        "&7version, storage, machines, pack/model state,",
                        "&7dependencies, integrations and last Doctor scan.",
                        "",
                        "&eClick to open"));
        menu.addMenuClickHandler(24, (clickedPlayer, slot, item, action) -> {
            openSupportSummary(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                28,
                menuItem(
                        Material.WRITTEN_BOOK,
                        "&bSlimefun Doctor Wiki",
                        "",
                        "&7Complete OP/admin command reference for:",
                        "&7Doctor scans, repairs, resource-pack recovery,",
                        "&7storage integrity, migrations, runtime, proxy,",
                        "&7addon/dependency health and performance.",
                        "",
                        "&8Closes this menu and posts a clickable link in chat.",
                        "&eClick to open the wiki link"));
        menu.addMenuClickHandler(28, (clickedPlayer, slot, item, action) -> {
            clickedPlayer.closeInventory();
            sendDoctorWikiLink(clickedPlayer);
            return false;
        });

        menu.addItem(
                30,
                menuItem(
                        Material.BOOK,
                        "&fRecovery Safety Guide",
                        "",
                        "&aGreen/read-only actions &7inspect only.",
                        "&eYellow actions &7route to a specialist lane.",
                        "&cConfirmed actions &7can change stored items/settings.",
                        "&8Read-only command buttons may close the menu so",
                        "&8you can review their chat output before continuing.",
                        "",
                        "&8Legacy pack delivery and model mappings are independent.",
                        "&8Custom/non-matching model values stay protected."));
        menu.addItem(
                32,
                menuItem(
                        Material.CLOCK,
                        "&bRefresh Recovery Center",
                        "",
                        "&7Refresh live health counts and recommendations.",
                        "&eClick to refresh"));
        menu.addMenuClickHandler(32, (clickedPlayer, slot, item, action) -> {
            open(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                36, menuItem(Material.ARROW, "&fBack to Guide Settings", "", "&7Return to Slimefun Guide settings."));
        menu.addMenuClickHandler(36, (clickedPlayer, slot, item, action) -> {
            SlimefunGuideSettings.openSettings(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                40,
                menuItem(
                        Material.REDSTONE,
                        "&fLive Recovery Overview",
                        "",
                        "&7Legacy sender: " + (packService.isDeliveryEnabled() ? "&aEnabled" : "&7Disabled"),
                        "&7Bundled mappings active: &e" + textures.getHostedPackEnabledMappingCount(),
                        "&7Mappings available: &e" + textures.getHostedPackEnableCandidateCount(),
                        "&7Custom mappings preserved: &e" + textures.getHostedPackCustomMappingCount(),
                        "&7Previous clean shutdown: " + (storage.wasPreviousShutdownClean() ? "&aYes" : "&eNo"),
                        "&7Pending writes: &e" + storage.getPendingWrites()));

        menu.open(player);
    }

    private static void sendDoctorWikiLink(@Nonnull Player player) {
        Component open = Component.text("Slimefun Doctor Wiki: ", NamedTextColor.GOLD)
                .append(Component.text("Click here to open the full command reference", NamedTextColor.AQUA)
                        .clickEvent(ClickEvent.openUrl(DOCTOR_WIKI_URL)));
        Component url = Component.text(DOCTOR_WIKI_URL, NamedTextColor.DARK_GRAY)
                .clickEvent(ClickEvent.openUrl(DOCTOR_WIKI_URL));
        player.sendMessage(open);
        player.sendMessage(url);
    }

    private static void routeRecommendation(
            @Nonnull Player player,
            @Nonnull ItemStack returnGuide,
            @Nonnull DoctorGuideAssistant.Recommendation recommendation) {
        switch (recommendation.action()) {
            case RUN_SCAN -> runCommand(player, "slimefun doctor scan");
            case SHOW_STATUS -> runCommand(player, "slimefun doctor status");
            case UPGRADE_PACK_ITEMS, REVIEW_ITEM_MODELS -> openPackUpgradeFlow(player, returnGuide);
            case PACK_PREFLIGHT -> openResourcePackPreflight(player, returnGuide);
            case PROXY_HEALTH -> DoctorOperationsCenterMenu.openProxyCenter(player, returnGuide);
            case PERFORMANCE_HEALTH -> DoctorOperationsCenterMenu.openPerformanceCenter(player, returnGuide);
            case STORAGE_HEALTH -> DoctorOperationsCenterMenu.openStorageCenter(player, returnGuide);
            case REPAIR_PRESENTATION -> openGeneralRepairConfirmation(player, returnGuide);
            case SCHEMA_MIGRATION -> runCommand(player, "slimefun doctor migrations schemas scan");
            case LEGACY_MIGRATION -> runCommand(player, "slimefun doctor migrations plan");
            case RUNTIME_HEALTH -> openRuntimeRecovery(player, returnGuide);
            case DEPENDENCY_HEALTH -> openAddonDependencyHealth(player, returnGuide);
            case INTEGRATION_HEALTH -> runCommand(player, "slimefun doctor integrations");
            case SUPPORT_SUMMARY, NONE -> openSupportSummary(player, returnGuide);
        }
    }

    static void openResourcePackRecovery(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        if (!requireRecoveryAccess(player)) {
            return;
        }
        ExternalResourcePackService service = new ExternalResourcePackService(Slimefun.instance());
        var textures = Slimefun.getItemTextureService();
        boolean attention = service.hasOwnershipContradiction()
                || (service.isDeliveryEnabled()
                        && (!service.isConfiguredUrlValid() || !service.isConfiguredSha1Valid()));

        ChestMenu menu = subMenu("&6&lResource Pack & Item Textures", 36);

        menu.addItem(
                4,
                menuItem(
                        attention ? Material.REDSTONE : Material.MAP,
                        attention ? "&cCurrent Resource-Pack State - Review" : "&aCurrent Resource-Pack State",
                        "",
                        "&7Ownership: &e" + service.getOwnershipMode(),
                        "&7Legacy sender: " + (service.isDeliveryEnabled() ? "&aEnabled" : "&7Disabled"),
                        "&7Ownership contradiction: " + (service.hasOwnershipContradiction() ? "&cYes" : "&aNo"),
                        "&7Configured URL: "
                                + (service.isDeliveryEnabled()
                                        ? (service.isConfiguredUrlValid() ? "&aValid" : "&cInvalid")
                                        : "&7Not required while Legacy sender is off"),
                        "&7Bundled mappings active: &e" + textures.getHostedPackEnabledMappingCount(),
                        "&7Mappings available: &e" + textures.getHostedPackEnableCandidateCount(),
                        "&7Removal candidates: &e" + textures.getHostedPackRemovalCandidateCount(),
                        "&7Custom mappings preserved: &e" + textures.getHostedPackCustomMappingCount(),
                        "",
                        "&8Pack delivery and item-model mappings are separate."));

        addEnablePackButton(menu, service, returnGuide);
        addUpgradeItemsButton(menu, returnGuide);
        addDisablePackButton(menu, service, returnGuide);
        addRemoveModelsButton(menu, returnGuide);

        menu.addItem(
                20,
                menuItem(
                        Material.COMPARATOR,
                        "&eResource Pack Item Texture Repairs",
                        "",
                        "&cCleanup only for IDs you set to zero.",
                        "&7Removes matching old bundled model numbers.",
                        "&7To update textures, use Upgrade Items.",
                        "",
                        "&aScan is read-only.",
                        "&cRepair changes eligible stored items and requires review.",
                        "&eClick to open"));
        menu.addMenuClickHandler(20, (clickedPlayer, slot, item, action) -> {
            openItemTextureRepairs(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                22,
                menuItem(
                        Material.SPYGLASS,
                        "&bResource Pack Preflight",
                        "",
                        "&7Inspect ownership, sender state, URL/SHA-1,",
                        "&7external pack managers and mapping counts.",
                        "&aRead-only except the personal test-pack action.",
                        "&eClick to inspect"));
        menu.addMenuClickHandler(22, (clickedPlayer, slot, item, action) -> {
            openResourcePackPreflight(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                24,
                menuItem(
                        Material.BOOK,
                        "&fWhat each action changes",
                        "",
                        "&aEnable/Disable Sender",
                        "&7Changes Legacy delivery and reconciles ownership.",
                        "&8Item-model mappings are never changed.",
                        "&6Upgrade Items",
                        "&7Sync to your YAML or adopt the official models.",
                        "&dRemove Item Models",
                        "&7Removes only exact Legacy bundled mappings.",
                        "&eTexture Repairs",
                        "&7Remove stale models on disabled IDs only.",
                        "",
                        "&8None of these unregister Slimefun items or machines."));

        addBack(menu, 27, "&fBack to Recovery Center", () -> open(player, returnGuide));
        menu.open(player);
    }

    private static void openItemTextureRepairs(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        if (!requireRecoveryAccess(player)) return;
        ChestMenu menu = subMenu("&e&lDisabled Model Cleanup", 27);

        // The last traversal can be a sync, refresh or schema pass. Never present it as a cleanup audit.
        menu.addItem(
                4,
                menuItem(
                        Material.PAPER,
                        "&fRemove Old Model Numbers",
                        "",
                        "&7Only for IDs intentionally configured as zero.",
                        "&7Run the cleanup scan below before repairing.",
                        "&7See chat for results from that specific scan.",
                        "&eFor new textures, go back to Upgrade Items."));

        menu.addItem(
                10,
                menuItem(
                        Material.SPYGLASS,
                        "&aPreview Disabled Model Cleanup",
                        "",
                        "&7Runs:",
                        "&f/sf doctor item-models scan",
                        "",
                        "&7Finds eligible stale exact Legacy model data.",
                        "&aRead-only. No items are changed.",
                        "&8Review chat output, then reopen this menu to continue.",
                        "&eClick to scan"));
        menu.addMenuClickHandler(10, (clickedPlayer, slot, item, action) -> {
            runCommand(clickedPlayer, "slimefun doctor item-models scan");
            return false;
        });

        menu.addItem(
                12,
                menuItem(
                        Material.ANVIL,
                        "&eRemove Matching Old Models",
                        "",
                        "&7Runs the guarded stored-item texture repair.",
                        "&7Only exact eligible bundled model data is changed.",
                        "&8Custom/non-matching model data is preserved.",
                        "",
                        "&cReview a scan and make a full backup first.",
                        "&eClick for confirmation"));
        menu.addMenuClickHandler(12, (clickedPlayer, slot, item, action) -> {
            openTextureRepairConfirmation(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                14,
                menuItem(
                        Material.KNOWLEDGE_BOOK,
                        "&fWhen should I use this?",
                        "",
                        "&7Use after intentionally changing/removing Legacy",
                        "&7item-model mappings when old stored items still",
                        "&7carry the former bundled texture metadata.",
                        "",
                        "&cDo not use this as a generic item reset.",
                        "&8Slimefun identity, lore and unrelated metadata",
                        "&8are outside this repair lane."));

        addBack(
                menu,
                18,
                "&fBack to Resource Pack & Item Textures",
                () -> openResourcePackRecovery(player, returnGuide));
        menu.open(player);
    }

    private static void addEnablePackButton(
            @Nonnull ChestMenu menu, @Nonnull ExternalResourcePackService service, @Nonnull ItemStack returnGuide) {
        boolean enabled = service.isDeliveryEnabled();
        boolean rawSenderEnabled = service.isSenderFlagEnabled();
        boolean senderConflict = rawSenderEnabled && !enabled && service.hasOwnershipContradiction();
        boolean configured = service.isConfiguredUrlValid() && service.isConfiguredSha1Valid();
        menu.addItem(
                10,
                menuItem(
                        enabled
                                ? Material.LIME_DYE
                                : senderConflict
                                        ? Material.YELLOW_DYE
                                        : configured ? Material.GREEN_DYE : Material.REDSTONE,
                        enabled
                                ? "&aResource Pack Sender Enabled"
                                : senderConflict
                                        ? "&eLegacy Sender Flag Conflict"
                                        : configured ? "&aEnable Legacy Pack Sender" : "&cLegacy Pack Sender Not Ready",
                        "",
                        enabled
                                ? "&7Slimefun Legacy is currently sending its configured pack."
                                : senderConflict
                                        ? "&7The raw sender flag is ON but current ownership suppresses delivery."
                                        : configured
                                                ? "&7Turns Slimefun Legacy's pack sender ON."
                                                : "&7Fix the configured pack before enabling Legacy delivery.",
                        enabled || !configured || senderConflict
                                ? ""
                                : "&7Eligible online players receive the configured pack.",
                        enabled || !configured || senderConflict
                                ? ""
                                : "&7Ownership is reconciled to LEGACY when needed.",
                        !configured ? "&7URL valid: " + (service.isConfiguredUrlValid() ? "&aYes" : "&cNo") : "",
                        !configured ? "&7SHA-1 valid: " + (service.isConfiguredSha1Valid() ? "&aYes" : "&cNo") : "",
                        "",
                        "&8This does not add or change item-model mappings.",
                        enabled
                                ? "&8Already enabled."
                                : senderConflict
                                        ? "&eClick to review ownership conflict"
                                        : configured
                                                ? "&eClick to review and enable"
                                                : "&eClick to open Resource Pack Preflight"));
        if (!enabled) {
            menu.addMenuClickHandler(10, (player, slot, item, action) -> {
                if (senderConflict || !configured) {
                    openResourcePackPreflight(player, returnGuide);
                } else {
                    openEnablePackSenderConfirmation(player, returnGuide);
                }
                return false;
            });
        }
    }

    private static void openEnablePackSenderConfirmation(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        ExternalResourcePackService service = new ExternalResourcePackService(Slimefun.instance());
        var ownership = service.getOwnershipMode();
        String resultingOwnership =
                switch (ownership) {
                    case EXTERNAL, NONE -> "LEGACY";
                    case AUTO, LEGACY -> ownership.name();
                };
        ChestMenu menu = confirmationMenu("&a&lEnable Legacy Pack Sender");

        menu.addItem(
                11,
                menuItem(
                        Material.LIME_CONCRETE,
                        "&aConfirm Enable Sender",
                        "",
                        "&7Persists Legacy resource-pack delivery as ON.",
                        "&7Eligible online players may receive the configured",
                        "&7Legacy pack immediately.",
                        "",
                        "&7Current ownership: &e" + ownership.name(),
                        "&7After confirm: &a" + resultingOwnership + " / sender ON",
                        "&8EXTERNAL/NONE is reconciled to LEGACY.",
                        "",
                        "&8This does not change item-model mappings.",
                        "&8Use pack upgrade/repair tools separately.",
                        "&eClick to confirm"));
        menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
            if (!service.setDeliveryEnabled(true)) {
                clickedPlayer.sendMessage(Component.text(
                        "Could not save resource-pack.enabled in configSFLAddons.yml.", NamedTextColor.RED));
                return false;
            }
            clickedPlayer.sendMessage(
                    Component.text("Slimefun Legacy resource-pack delivery is enabled.", NamedTextColor.GREEN));
            openResourcePackRecovery(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(15, menuItem(Material.BARRIER, "&cCancel", "", "&7Leave sender state unchanged."));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            openResourcePackRecovery(clickedPlayer, returnGuide);
            return false;
        });
        menu.open(player);
    }

    private static void openDisablePackSenderConfirmation(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        ExternalResourcePackService service = new ExternalResourcePackService(Slimefun.instance());
        var ownership = service.getOwnershipMode();
        boolean effectiveDelivery = service.isDeliveryEnabled();
        String resultingOwnership =
                switch (ownership) {
                    case LEGACY -> "AUTO";
                    case AUTO, EXTERNAL, NONE -> ownership.name();
                };
        ChestMenu menu = confirmationMenu(
                effectiveDelivery ? "&c&lDisable Legacy Pack Sender" : "&e&lClear Sender Flag Conflict");

        menu.addItem(
                11,
                menuItem(
                        effectiveDelivery ? Material.RED_CONCRETE : Material.YELLOW_CONCRETE,
                        effectiveDelivery ? "&cConfirm Disable Sender" : "&eConfirm Clear Sender Flag",
                        "",
                        effectiveDelivery
                                ? "&7Persists Legacy resource-pack delivery as OFF."
                                : "&7Clears the stale raw sender flag while delivery remains OFF.",
                        effectiveDelivery
                                ? "&7Legacy's own pack UUID is removed from online"
                                : "&7No effective Legacy delivery is currently active.",
                        effectiveDelivery ? "&7players where supported by the client API." : "",
                        "",
                        "&7Current ownership: &e" + ownership.name(),
                        "&7After confirm: &7" + resultingOwnership + " / sender OFF",
                        "&8LEGACY ownership is reconciled back to AUTO.",
                        "",
                        "&8Item-model mappings are left unchanged.",
                        "&8Combined/external pack setups can keep using them.",
                        "&eClick to confirm"));
        menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
            if (!service.setDeliveryEnabled(false)) {
                clickedPlayer.sendMessage(Component.text(
                        "Could not save resource-pack.enabled in configSFLAddons.yml.", NamedTextColor.RED));
                return false;
            }
            clickedPlayer.sendMessage(
                    Component.text("Slimefun Legacy resource-pack delivery is disabled.", NamedTextColor.YELLOW));
            clickedPlayer.sendMessage(Component.text(
                    "Item-model mappings were left unchanged for custom/combined resource-pack compatibility.",
                    NamedTextColor.GRAY));
            openResourcePackRecovery(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(15, menuItem(Material.BARRIER, "&cCancel", "", "&7Leave sender state unchanged."));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            openResourcePackRecovery(clickedPlayer, returnGuide);
            return false;
        });
        menu.open(player);
    }

    private static void addUpgradeItemsButton(@Nonnull ChestMenu menu, @Nonnull ItemStack returnGuide) {
        int candidates = Slimefun.getItemTextureService().getHostedPackEnableCandidateCount();
        menu.addItem(
                12,
                menuItem(
                        Material.SMITHING_TABLE,
                        "&6Upgrade Items for Resource Pack",
                        "",
                        "&7Sync stored items to your loaded YAML or",
                        "&7adopt official models with a refresh.",
                        "&7Check progress and manage live repair.",
                        "",
                        "&7Disabled bundled mappings: &e" + candidates,
                        "&cBack up the server and databases first.",
                        "&eClick to review the two upgrade paths"));
        menu.addMenuClickHandler(12, (player, slot, item, action) -> {
            openPackUpgradeFlow(player, returnGuide);
            return false;
        });
    }

    private static void addDisablePackButton(
            @Nonnull ChestMenu menu, @Nonnull ExternalResourcePackService service, @Nonnull ItemStack returnGuide) {
        boolean enabled = service.isDeliveryEnabled();
        boolean rawSenderEnabled = service.isSenderFlagEnabled();
        boolean suppressedConflict = rawSenderEnabled && !enabled;
        menu.addItem(
                14,
                menuItem(
                        suppressedConflict ? Material.YELLOW_DYE : Material.RED_DYE,
                        enabled
                                ? "&cDisable Legacy Pack Sender"
                                : suppressedConflict
                                        ? "&eResolve Sender Flag Conflict"
                                        : "&7Legacy Pack Sender Disabled",
                        "",
                        enabled
                                ? "&7Turns Slimefun Legacy's pack sender OFF."
                                : suppressedConflict
                                        ? "&7Effective delivery is already OFF, but the raw sender flag is still ON."
                                        : "&7Slimefun Legacy's sender flag and delivery are both OFF.",
                        rawSenderEnabled ? "&7Clears Legacy's raw sender flag." : "",
                        enabled ? "&7Removes only Legacy's pack UUID from online players." : "",
                        enabled ? "&7LEGACY ownership is reconciled back to AUTO." : "",
                        "",
                        "&aSafe with an external/combined pack sender.",
                        "&8This does NOT remove Slimefun item-model mappings.",
                        rawSenderEnabled ? "&eClick to review and set sender OFF" : "&8Already disabled."));
        if (rawSenderEnabled) {
            menu.addMenuClickHandler(14, (player, slot, item, action) -> {
                openDisablePackSenderConfirmation(player, returnGuide);
                return false;
            });
        }
    }

    private static void addRemoveModelsButton(@Nonnull ChestMenu menu, @Nonnull ItemStack returnGuide) {
        int mappingCandidates = Slimefun.getItemTextureService().getHostedPackRemovalCandidateCount();
        menu.addItem(
                16,
                menuItem(
                        Material.GRINDSTONE,
                        "&dRemove Resource-Pack Item Models",
                        "",
                        "&7Removes Legacy's exact bundled texture mappings.",
                        "&8Does NOT unregister Slimefun items or machines.",
                        "&7Use only when you intentionally want Legacy's",
                        "&7exact bundled model mappings removed.",
                        "",
                        "&7Exact bundled mappings to remove: &e" + mappingCandidates,
                        "&aDo NOT use just because Legacy's sender is OFF.",
                        "&8External/combined packs may still need these mappings.",
                        "&8Custom/non-matching model values are preserved.",
                        "&cServer-wide recovery. Full backup first.",
                        "&eClick to review audit/remove steps"));
        menu.addMenuClickHandler(16, (player, slot, item, action) -> {
            openRemoveModelsFlow(player, returnGuide);
            return false;
        });
    }

    private static void openPackUpgradeFlow(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        if (!requireRecoveryAccess(player)) return;
        var service = Slimefun.getItemDoctorService();
        var pack = service.getResourcePackDoctor();
        boolean busy = pack.isSweepActive() || service.isServerRunActive();
        boolean live = pack.isNumericStorageRefreshActive();
        boolean liveReady = pack.isLiveUpgradeReady();
        var sync = pack.numericUpgradeAvailability("sync");
        var refresh = pack.numericUpgradeAvailability("refresh");
        Path backup = pack.backupPath();
        ChestMenu menu = subMenu("&6&lUpgrade Items for Resource Pack", 36);
        menu.addItem(
                4,
                menuItem(
                        Material.BOOK,
                        "&6Server-wide Texture Updates",
                        "",
                        "&cBack up the server and databases first.",
                        "&7Compare a new item with an older copy.",
                        "&7Skip repair if both already look right.",
                        "&7Choose one preview and review the results.",
                        "&7Confirm only during maintenance.",
                        "",
                        busy ? "&eDoctor running. Check progress below." : "&aNo pass running.",
                        live ? "&aLive repair is on." : "&7Live repair is off."));

        addCommandButton(
                menu,
                10,
                Material.SPYGLASS,
                "&bPreview Sync",
                "slimefun doctor rp sync scan",
                "&7New items look right but old ones do not?",
                "&7Check stored items against item-models.yml.",
                "&7Restart first if you edited the file.",
                "&aRead-only. Intentional zeros stay disabled.");
        addPackAction(
                menu, 12, Material.ANVIL, DoctorPackAction.SYNC, returnGuide, backup, sync.available(), sync.reason());
        addCommandButton(
                menu,
                14,
                Material.MAP,
                "&6Preview Refresh",
                "slimefun doctor rp refresh scan",
                "&7Only for adopting the official numeric pack.",
                "&7Review conflicts and disabled mappings.",
                "&aRead-only. No mappings or items change.");
        addPackAction(
                menu,
                16,
                Material.SMITHING_TABLE,
                DoctorPackAction.REFRESH,
                returnGuide,
                backup,
                refresh.available(),
                refresh.reason());
        addCommandButton(
                menu,
                20,
                Material.CLOCK,
                "&ePass Status and Backups",
                "slimefun doctor rp status",
                "&7Check progress, saved operation and live mode.",
                "&7A preview does not replace the saved repair.",
                "&7Deferrals count encounters, not unique items.");
        menu.addItem(
                22,
                menuItem(
                        Material.GLOW_ITEM_FRAME,
                        "&fWhen Players Return",
                        "",
                        live || liveReady
                                ? "&7Optional for returning players, containers"
                                : "&7Live repair is currently unavailable.",
                        live || liveReady
                                ? "&7and loaded item frames. Review status first."
                                : "&7Review Pass Status before more maintenance.",
                        "&7With Networks, keep live repair off and",
                        "&7start maintenance again for another pass.",
                        "&7Check shop listings and stock together.",
                        "&7Protected stock can remain deferred."));
        var toggle = live ? DoctorPackAction.OFF : DoctorPackAction.LIVE;
        addPackAction(
                menu,
                24,
                live ? Material.REDSTONE : Material.EMERALD,
                toggle,
                returnGuide,
                backup,
                live || liveReady,
                "Unavailable. Check pass status first.");
        addBack(
                menu,
                27,
                "&fBack to Resource Pack & Item Textures",
                () -> openResourcePackRecovery(player, returnGuide));
        menu.open(player);
    }

    private static void addPackAction(
            ChestMenu menu,
            int slot,
            Material icon,
            DoctorPackAction action,
            ItemStack guide,
            @Nullable Path backup,
            boolean available,
            String unavailableReason) {
        var lore = new ArrayList<String>(List.of("", action.effect, action.timing));
        if (available) {
            lore.add("&eClick for confirmation.");
        } else {
            // Keep the full command refusal readable in an inventory tooltip.
            var line = new StringBuilder();
            for (String word : unavailableReason.split(" ")) {
                if (!line.isEmpty() && line.length() + word.length() + 1 > 48) {
                    lore.add("&7" + line);
                    line.setLength(0);
                }
                if (!line.isEmpty()) line.append(' ');
                line.append(word);
            }
            if (!line.isEmpty()) lore.add("&7" + line);
        }
        menu.addItem(
                slot,
                menuItem(
                        available ? icon : Material.GRAY_DYE,
                        (available ? "&e" : "&7") + action.label,
                        lore.toArray(String[]::new)));
        if (available) {
            menu.addMenuClickHandler(slot, (player, clicked, item, click) -> {
                openPackConfirmation(player, guide, action, backup);
                return false;
            });
        }
    }

    private static void openPackConfirmation(
            Player player, ItemStack guide, DoctorPackAction action, @Nullable Path backup) {
        if (!requireRecoveryAccess(player)) return;
        ChestMenu menu = confirmationMenu("&6&l" + action.label);
        menu.addItem(
                11,
                menuItem(
                        Material.LIME_CONCRETE,
                        "&aConfirm " + action.label,
                        "",
                        "&f/" + action.command,
                        action.effect,
                        action.timing,
                        switch (action) {
                            case SYNC, REFRESH -> "&cReview your preview and full backup first.";
                            case LIVE -> "&eCheck the saved operation in RP Status first.";
                            case OFF -> "&7Completed changes remain in place.";
                        }));
        menu.addMenuClickHandler(11, (clickedPlayer, slot, item, click) -> {
            if (!requireRecoveryAccess(clickedPlayer)) return false;
            var service = Slimefun.getItemDoctorService();
            var pack = service.getResourcePackDoctor();
            // Keep the displayed checkpoint valid through synchronous command dispatch.
            synchronized (pack) {
                String operation = action.numericOperation();
                var availability = operation == null ? null : pack.numericUpgradeAvailability(operation);
                if (action.canConfirm(
                        backup,
                        pack.backupPath(),
                        pack.isSweepActive() || service.isServerRunActive(),
                        availability == null || availability.available(),
                        pack.isLiveUpgradeReady(),
                        pack.isNumericStorageRefreshActive())) {
                    runCommand(clickedPlayer, action.command);
                } else {
                    String reason = availability != null && !availability.available()
                            ? availability.reason()
                            : "Doctor state changed. Review status before confirming again.";
                    clickedPlayer.sendMessage(Component.text(reason, NamedTextColor.YELLOW));
                    runCommand(clickedPlayer, "slimefun doctor rp status");
                }
            }
            return false;
        });
        addBack(menu, 15, "&cCancel", () -> openPackUpgradeFlow(player, guide));
        menu.open(player);
    }

    private static void openRemoveModelsFlow(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        int candidates = Slimefun.getItemTextureService().getHostedPackRemovalCandidateCount();
        ChestMenu menu = subMenu("&d&lRemove Resource-Pack Item Models", 27);

        menu.addItem(
                10,
                menuItem(
                        Material.SPYGLASS,
                        "&a1. Audit Model Removal",
                        "",
                        "&7Runs:",
                        "&f/sf doctor item-models remove-resourcepack-texture-ids",
                        "",
                        "&7Reports exact Legacy bundled mappings eligible",
                        "&7for removal without changing anything.",
                        "&aRead-only. No mappings or items are changed.",
                        "&8Review chat output, then reopen this menu to continue.",
                        "&eClick to audit"));
        menu.addMenuClickHandler(10, (clickedPlayer, slot, item, action) -> {
            runCommand(clickedPlayer, "slimefun doctor item-models remove-resourcepack-texture-ids");
            return false;
        });

        menu.addItem(
                12,
                menuItem(
                        candidates > 0 ? Material.GRINDSTONE : Material.GRAY_DYE,
                        candidates > 0 ? "&d2. Remove Legacy Item Models" : "&7No Legacy Item Models to Remove",
                        "",
                        "&7Exact bundled mappings eligible: &e" + candidates,
                        "&8Does NOT unregister Slimefun items or machines.",
                        "",
                        candidates > 0
                                ? "&cReview the audit and make a full backup first."
                                : "&aNo exact bundled mapping removal is currently needed.",
                        candidates > 0 ? "&eClick for final confirmation" : "&8No removal action available."));
        if (candidates > 0) {
            menu.addMenuClickHandler(12, (clickedPlayer, slot, item, action) -> {
                openRemoveModelsConfirmation(clickedPlayer, returnGuide);
                return false;
            });
        }

        menu.addItem(
                14,
                menuItem(
                        Material.KNOWLEDGE_BOOK,
                        "&fWhat this changes",
                        "",
                        "&7Resets only exact Legacy bundled mapping values",
                        "&7back to 0 in the server-side item model map.",
                        "",
                        "&8Pack sender state is not the same as model state.",
                        "&8Do not remove mappings if a combined pack uses them.",
                        "&8Stored-item cleanup is a separate Texture Repair step."));

        addBack(
                menu,
                18,
                "&fBack to Resource Pack & Item Textures",
                () -> openResourcePackRecovery(player, returnGuide));
        menu.open(player);
    }

    static void openResourcePackPreflight(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        if (!requireRecoveryAccess(player)) {
            return;
        }

        ExternalResourcePackService service = new ExternalResourcePackService(Slimefun.instance());
        var textures = Slimefun.getItemTextureService();
        String managers = DoctorGuideAssistant.detectedPackManagers();
        boolean externalManager = !"None detected".equals(managers);

        ChestMenu menu = subMenu("&b&lResource Pack Preflight", 36);

        menu.addItem(
                10,
                menuItem(
                        service.isDeliveryEnabled() ? Material.LIME_DYE : Material.GRAY_DYE,
                        "&fLegacy Pack Sender",
                        "",
                        "&7Ownership mode: &e" + service.getOwnershipMode(),
                        "&7State: " + (service.isDeliveryEnabled() ? "&aEnabled" : "&7Disabled"),
                        "&7Raw sender flag: " + (service.isSenderFlagEnabled() ? "&aEnabled" : "&7Disabled"),
                        "&7Required: " + (service.isRequired() ? "&eYes" : "&aNo"),
                        "&7Ownership contradiction: " + (service.hasOwnershipContradiction() ? "&cYes" : "&aNo"),
                        "",
                        service.isDeliveryEnabled()
                                ? "&7Legacy is currently sending its configured pack."
                                : "&7Legacy is not currently sending a pack.",
                        "&8This state alone does not decide item-model cleanup."));

        menu.addItem(
                12,
                menuItem(
                        externalManager ? Material.CHEST : Material.ENDER_CHEST,
                        "&fExternal / Combined Pack Setup",
                        "",
                        "&7Known pack managers detected: &e" + managers,
                        "",
                        "&aSupported setup:",
                        "&7Keep Legacy sender OFF when another plugin/proxy",
                        "&7delivers your combined pack, while keeping Slimefun",
                        "&7model mappings ON if that pack contains the models.",
                        "",
                        "&8Detection is informational; proxies/server config",
                        "&8may deliver packs without a detected plugin."));

        menu.addItem(
                14,
                menuItem(
                        service.isConfiguredUrlValid() && service.isConfiguredSha1Valid()
                                ? Material.EMERALD
                                : Material.REDSTONE,
                        "&fConfigured Legacy Pack",
                        "",
                        "&7URL: " + (service.isConfiguredUrlValid() ? "&aValid" : "&cInvalid"),
                        "&7SHA-1: "
                                + (service.isConfiguredSha1Valid()
                                        ? (service.hasConfiguredSha1() ? "&aValid" : "&7Not set (optional)")
                                        : "&cInvalid"),
                        "&7Effective URL:",
                        "&8" + abbreviate(service.getEffectivePackUrl(), 46),
                        "",
                        "&7Legacy can also send your own hosted custom pack",
                        "&7if you point resource-pack.url at that combined ZIP."));

        menu.addItem(
                16,
                menuItem(
                        Material.COMPARATOR,
                        "&fSlimefun Item-Model Mapping State",
                        "",
                        "&7Bundled active: &e" + textures.getHostedPackEnabledMappingCount(),
                        "&7Bundled available (0): &e" + textures.getHostedPackEnableCandidateCount(),
                        "&7Custom/non-matching preserved: &e" + textures.getHostedPackCustomMappingCount(),
                        "&7Exact bundled removal candidates: &e" + textures.getHostedPackRemovalCandidateCount(),
                        "",
                        "&8Doctor cannot inspect the contents of another plugin's",
                        "&8pack. Keep mappings when your combined pack uses them."));

        menu.addItem(
                20,
                menuItem(
                        Material.COMPASS,
                        "&3Set Resource-Pack Ownership",
                        "",
                        "&7Choose AUTO, LEGACY, EXTERNAL or NONE.",
                        "&7Ownership controls delivery only; item-model",
                        "&7cleanup always remains a separate action.",
                        "&eClick to open"));
        menu.addMenuClickHandler(20, (clickedPlayer, slot, item, action) -> {
            DoctorOperationsCenterMenu.openPackOwnership(clickedPlayer, returnGuide);
            return false;
        });

        menu.addItem(
                22,
                menuItem(
                        Material.FIREWORK_ROCKET,
                        "&bTest Configured Legacy Pack on Me",
                        "",
                        "&7Sends the configured Legacy pack only to you.",
                        "&7Works even if global Legacy delivery is disabled.",
                        "",
                        "&8Does not enable the sender globally.",
                        "&8Does not change your saved opt-in preference.",
                        "&8Does not alter item-model mappings.",
                        "&eClick to test"));
        menu.addMenuClickHandler(22, (clickedPlayer, slot, item, action) -> {
            boolean sent = service.testForPlayer(clickedPlayer);
            clickedPlayer.sendMessage(
                    sent
                            ? Component.text(
                                    "Sent the configured Slimefun Legacy pack to you for testing.",
                                    NamedTextColor.GREEN)
                            : Component.text(
                                    "The configured Slimefun Legacy pack could not be sent. Check URL/SHA-1 and console.",
                                    NamedTextColor.RED));
            return false;
        });

        menu.addItem(
                24,
                menuItem(
                        Material.WRITABLE_BOOK,
                        "&eWhich setup should I use?",
                        "",
                        "&aLegacy sends official/custom pack:",
                        "&7Sender ON. Keep matching model mappings ON.",
                        "",
                        "&aItemsAdder/Oraxen/proxy sends combined pack:",
                        "&7Legacy sender OFF. Keep Slimefun mappings ON",
                        "&7when your combined pack contains those models.",
                        "",
                        "&eNo pack contains Slimefun models:",
                        "&7Only then consider removing bundled mappings,",
                        "&7after a backup and Doctor scan."));

        addBack(
                menu,
                27,
                "&fBack to Resource Pack & Item Textures",
                () -> openResourcePackRecovery(player, returnGuide));
        menu.open(player);
    }

    static void openPlayerItemRepair(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        if (!requireRecoveryAccess(player)) {
            return;
        }

        ChestMenu menu = subMenu("&6&lPlayer & Item Repair", 36);

        menu.addItem(
                10,
                menuItem(
                        Material.SPYGLASS,
                        "&bInspect Item in Hand",
                        "",
                        "&7Read-only inspection of the item you are holding.",
                        "&7No metadata or stored data is changed.",
                        "&eClick to inspect"));
        menu.addMenuClickHandler(10, (clickedPlayer, slot, item, action) -> {
            ItemDoctorReport report = Slimefun.getItemDoctorService()
                    .inspectItem(clickedPlayer.getInventory().getItemInMainHand(), false);
            sendInspection(clickedPlayer, "Held item", report);
            return false;
        });

        menu.addItem(
                12,
                menuItem(
                        Material.ANVIL,
                        "&6Repair Item in Hand",
                        "",
                        "&7Runs the existing safe presentation repair",
                        "&7against your held Slimefun item only.",
                        "&eClick for confirmation"));
        menu.addMenuClickHandler(12, (clickedPlayer, slot, item, action) -> {
            openTargetedRepairConfirmation(clickedPlayer, returnGuide, null, true);
            return false;
        });

        menu.addItem(
                14,
                menuItem(
                        Material.CHEST,
                        "&bInspect My Inventory",
                        "",
                        "&7Read-only inspection of your inventory",
                        "&7and ender chest.",
                        "&eClick to inspect"));
        menu.addMenuClickHandler(14, (clickedPlayer, slot, item, action) -> {
            ItemDoctorReport report = Slimefun.getItemDoctorService().inspectPlayer(clickedPlayer, false);
            sendInspection(clickedPlayer, "Your inventory + ender chest", report);
            return false;
        });

        menu.addItem(
                16,
                menuItem(
                        Material.ENDER_CHEST,
                        "&6Repair My Inventory",
                        "",
                        "&7Safely repairs eligible presentation data in",
                        "&7your inventory and ender chest only.",
                        "&eClick for confirmation"));
        menu.addMenuClickHandler(16, (clickedPlayer, slot, item, action) -> {
            openTargetedRepairConfirmation(clickedPlayer, returnGuide, clickedPlayer, false);
            return false;
        });

        menu.addItem(
                22,
                menuItem(
                        Material.PLAYER_HEAD,
                        "&eRepair Online Player...",
                        "",
                        "&7Choose an online player and confirm a targeted",
                        "&7inventory + ender-chest presentation repair.",
                        "&eClick to choose player"));
        menu.addMenuClickHandler(22, (clickedPlayer, slot, item, action) -> {
            openPlayerRepairPicker(clickedPlayer, returnGuide, 0);
            return false;
        });

        addBack(menu, 27, "&fBack to Recovery Center", () -> open(player, returnGuide));
        menu.open(player);
    }

    private static void openPlayerRepairPicker(
            @Nonnull Player viewer, @Nonnull ItemStack returnGuide, int requestedPage) {
        List<Player> players = new ArrayList<>(Bukkit.getOnlinePlayers());
        players.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
        int pages = Math.max(1, (players.size() + PLAYER_PAGE_SIZE - 1) / PLAYER_PAGE_SIZE);
        int page = Math.max(0, Math.min(requestedPage, pages - 1));

        ChestMenu menu = subMenu("&6Online Player Repair " + (page + 1) + "/" + pages, 54);
        int start = page * PLAYER_PAGE_SIZE;
        int end = Math.min(players.size(), start + PLAYER_PAGE_SIZE);
        for (int i = start; i < end; i++) {
            Player target = players.get(i);
            int slot = i - start;
            menu.addItem(slot, playerHead(target));
            menu.addMenuClickHandler(slot, (clickedPlayer, clickedSlot, item, action) -> {
                if (!target.isOnline()) {
                    clickedPlayer.sendMessage(Component.text("That player is no longer online.", NamedTextColor.RED));
                    openPlayerRepairPicker(clickedPlayer, returnGuide, page);
                    return false;
                }
                openTargetedRepairConfirmation(clickedPlayer, returnGuide, target, false);
                return false;
            });
        }

        menu.addItem(45, menuItem(Material.ARROW, "&fBack", "", "&7Return to Player & Item Repair."));
        menu.addMenuClickHandler(45, (clickedPlayer, slot, item, action) -> {
            openPlayerItemRepair(clickedPlayer, returnGuide);
            return false;
        });

        if (page > 0) {
            menu.addItem(48, menuItem(Material.ARROW, "&ePrevious Page"));
            menu.addMenuClickHandler(48, (clickedPlayer, slot, item, action) -> {
                openPlayerRepairPicker(clickedPlayer, returnGuide, page - 1);
                return false;
            });
        }
        menu.addItem(
                50,
                menuItem(Material.PAPER, "&fPage " + (page + 1) + " / " + pages, "", "&7Online: &e" + players.size()));
        if (page + 1 < pages) {
            menu.addItem(52, menuItem(Material.ARROW, "&eNext Page"));
            menu.addMenuClickHandler(52, (clickedPlayer, slot, item, action) -> {
                openPlayerRepairPicker(clickedPlayer, returnGuide, page + 1);
                return false;
            });
        }

        menu.open(viewer);
    }

    private static void openTargetedRepairConfirmation(
            @Nonnull Player viewer, @Nonnull ItemStack returnGuide, @Nullable Player target, boolean handOnly) {
        ChestMenu menu = confirmationMenu("&6&lConfirm Targeted Repair");
        String targetName = handOnly ? "your held item" : target == null ? "unknown player" : target.getName();

        menu.addItem(
                11,
                menuItem(
                        Material.LIME_CONCRETE,
                        "&aConfirm Targeted Repair",
                        "",
                        "&7Target: &f" + targetName,
                        handOnly
                                ? "&7Repairs only safely recoverable presentation on your held item."
                                : "&7Repairs eligible presentation in inventory + ender chest.",
                        "",
                        "&8This does not run the server-wide Doctor repair."));
        menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
            clickedPlayer.closeInventory();
            if (handOnly) {
                clickedPlayer.performCommand("slimefun doctor hand");
            } else if (target != null && target.isOnline()) {
                clickedPlayer.performCommand("slimefun doctor inventory " + target.getName());
            } else {
                clickedPlayer.sendMessage(Component.text("That player is no longer online.", NamedTextColor.RED));
            }
            return false;
        });

        menu.addItem(15, menuItem(Material.BARRIER, "&cCancel", "", "&7Return without changing anything."));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            openPlayerItemRepair(clickedPlayer, returnGuide);
            return false;
        });
        menu.open(viewer);
    }

    static void openAddonDependencyHealth(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        if (!requireRecoveryAccess(player)) {
            return;
        }

        long dependencies = DoctorGuideAssistant.dependencyProblemCount();
        long addonFailures = DoctorGuideAssistant.addonRuntimeFailureCount();
        ChestMenu menu = subMenu("&d&lAddon & Dependency Health", 36);

        addCommandButton(
                menu,
                10,
                Material.COMPARATOR,
                "&dAddon Compatibility",
                "slimefun doctor compatibility",
                "&7Inspect installed addon compatibility evidence.",
                "&7Active callback records: &e" + addonFailures);
        addCommandButton(
                menu,
                12,
                dependencies > 0 ? Material.REDSTONE : Material.EMERALD,
                "&cRequired Dependencies",
                "slimefun doctor dependencies",
                "&7Find missing/disabled hard plugin dependencies.",
                "&7Current problems: " + (dependencies == 0 ? "&a0" : "&c" + dependencies));
        addCommandButton(
                menu,
                14,
                Material.ENCHANTED_BOOK,
                "&bAddon Doctor Scan",
                "slimefun doctor addons scan",
                "&7Run all registered addon Doctor providers read-only.");
        addCommandButton(
                menu,
                16,
                Material.BOOKSHELF,
                "&eRegistry Health",
                "slimefun doctor registry",
                "&7Show registered items, groups, tickers and addon ownership.");
        addCommandButton(
                menu,
                22,
                Material.NETHER_STAR,
                "&bCross-Fork API Evidence",
                "slimefun doctor compatibility api",
                "&7Inspect the active addon API compatibility facade.");

        addBack(menu, 27, "&fBack to Recovery Center", () -> open(player, returnGuide));
        menu.open(player);
    }

    static void openRuntimeRecovery(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        if (!requireRecoveryAccess(player)) {
            return;
        }

        MachineRuntimeSnapshot machines = Slimefun.getMachineRuntimeService().getSnapshot();
        StorageRuntimeSnapshot storage = Slimefun.getStorageRuntimeService().getSnapshot();
        ChestMenu menu = subMenu("&c&lRuntime Recovery", 45);

        addCommandButton(
                menu,
                10,
                Material.REDSTONE_TORCH,
                "&cRuntime & Storage Status",
                "slimefun doctor status",
                "&7Pending writes: &e" + storage.getPendingWrites(),
                "&7Active machine failures: &e" + machines.getActiveMachineFailures(),
                "&7Paused machine circuits: &e" + machines.getPausedMachineCircuits());
        addCommandButton(
                menu,
                12,
                Material.BEACON,
                "&bCore Health",
                "slimefun doctor core",
                "&7Lifecycle, readiness, scheduler, registry and storage.");
        addCommandButton(
                menu,
                14,
                Material.GRASS_BLOCK,
                "&aWorld / Chunk Health",
                "slimefun doctor chunks",
                "&7Chunk lifecycle, block storage and ticker correlation.");
        addCommandButton(
                menu,
                16,
                Material.IRON_PICKAXE,
                "&eMachine Failure Detail",
                "slimefun doctor runtime",
                "&7List currently isolated/failing machine locations.");
        addCommandButton(
                menu,
                20,
                Material.HOPPER,
                "&dExternal Integrations",
                "slimefun doctor integrations",
                "&7Inspect Rebar/Pylon/external adapter status and failures.");

        menu.addItem(
                22,
                menuItem(
                        Material.LEVER,
                        "&eRetry Looked-at Machine",
                        "",
                        "&7Clears runtime isolation only for the machine",
                        "&7you are looking at within 8 blocks.",
                        "",
                        "&8Does not rewrite stored machine data.",
                        "&eClick for confirmation"));
        menu.addMenuClickHandler(22, (clickedPlayer, slot, item, action) -> {
            openRuntimeRetryConfirmation(clickedPlayer, returnGuide, false);
            return false;
        });

        menu.addItem(
                24,
                menuItem(
                        Material.REDSTONE_BLOCK,
                        "&cRetry All Isolated Machines",
                        "",
                        "&7Clears current runtime isolation state for all",
                        "&7Slimefun machines so normal tickers can retry.",
                        "",
                        "&8Does not rewrite machine storage or recipes.",
                        "&eClick for confirmation"));
        menu.addMenuClickHandler(24, (clickedPlayer, slot, item, action) -> {
            openRuntimeRetryConfirmation(clickedPlayer, returnGuide, true);
            return false;
        });

        menu.addItem(
                30,
                menuItem(
                        Material.REPEATER,
                        "&eReload External Integration Adapters",
                        "",
                        "&7Clears temporary adapter isolation and refreshes",
                        "&7external integration discovery.",
                        "&eClick for confirmation"));
        menu.addMenuClickHandler(30, (clickedPlayer, slot, item, action) -> {
            openIntegrationReloadConfirmation(clickedPlayer, returnGuide);
            return false;
        });

        addBack(menu, 36, "&fBack to Recovery Center", () -> open(player, returnGuide));
        menu.open(player);
    }

    private static void openRuntimeRetryConfirmation(
            @Nonnull Player player, @Nonnull ItemStack returnGuide, boolean all) {
        ChestMenu menu = confirmationMenu(all ? "&c&lConfirm Retry All" : "&e&lConfirm Machine Retry");
        menu.addItem(
                11,
                menuItem(
                        Material.LIME_CONCRETE,
                        all ? "&aConfirm Retry All Machines" : "&aConfirm Targeted Retry",
                        "",
                        all
                                ? "&7Clears isolation state for all currently paused/failing machines."
                                : "&7Clears isolation for the machine you are looking at.",
                        "&8Normal ticker execution decides what happens next.",
                        "&8Stored machine data is not rewritten."));
        menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
            runCommand(clickedPlayer, all ? "slimefun doctor runtime retry all" : "slimefun doctor runtime retry");
            return false;
        });
        menu.addItem(15, menuItem(Material.BARRIER, "&cCancel"));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            openRuntimeRecovery(clickedPlayer, returnGuide);
            return false;
        });
        menu.open(player);
    }

    private static void openIntegrationReloadConfirmation(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        ChestMenu menu = confirmationMenu("&e&lConfirm Integration Reload");
        menu.addItem(
                11,
                menuItem(
                        Material.LIME_CONCRETE,
                        "&aConfirm Adapter Reload",
                        "",
                        "&7Clears temporary external-adapter isolation",
                        "&7and refreshes integration discovery.",
                        "&8No plugin is installed/enabled/disabled by this action."));
        menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
            runCommand(clickedPlayer, "slimefun doctor integrations reload");
            return false;
        });
        menu.addItem(15, menuItem(Material.BARRIER, "&cCancel"));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            openRuntimeRecovery(clickedPlayer, returnGuide);
            return false;
        });
        menu.open(player);
    }

    private static void addOtherDoctorFixesButton(@Nonnull ChestMenu menu, @Nonnull ItemStack returnGuide) {
        menu.addItem(
                22,
                menuItem(
                        Material.ENCHANTED_BOOK,
                        "&bAdditional Recovery Tools",
                        "",
                        "&7Alternative diagnostics and specialist lanes.",
                        "&7Includes scans, storage integrity, upgrade",
                        "&7readiness, migrations and names/lore repair.",
                        "&eClick to open"));
        menu.addMenuClickHandler(22, (player, slot, item, action) -> {
            openOtherDoctorFixes(player, returnGuide);
            return false;
        });
    }

    private static void openOtherDoctorFixes(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        ChestMenu menu = subMenu("&b&lAdditional Recovery Tools", 45);

        addCommandButton(
                menu,
                10,
                Material.SPYGLASS,
                "&bFull Doctor Scan",
                "slimefun doctor scan",
                "&7Read-only server-wide scan and classification.",
                "&aBest first step when the cause is unclear.");

        menu.addItem(
                12,
                menuItem(
                        Material.NAME_TAG,
                        "&6Repair Names & Lore",
                        "",
                        "&7Repairs safely recoverable Slimefun display",
                        "&7names/lore while preserving item identity/data.",
                        "&cServer-wide item change. Full backup first.",
                        "&eClick for confirmation"));
        menu.addMenuClickHandler(12, (clickedPlayer, slot, item, action) -> {
            openGeneralRepairConfirmation(clickedPlayer, returnGuide);
            return false;
        });

        addCommandButton(
                menu,
                14,
                Material.NAME_TAG,
                "&eUnknown Slimefun IDs",
                "slimefun doctor migrations unknown",
                "&7Correlate unknown item IDs with registered",
                "&7addon migration providers without guessing ownership.");
        addCommandButton(
                menu,
                16,
                Material.WRITABLE_BOOK,
                "&dLegacy-ID Migration Plan",
                "slimefun doctor migrations plan",
                "&7Correlate unknown/legacy IDs with addon providers.");
        addCommandButton(
                menu,
                20,
                Material.BARREL,
                "&eStorage Integrity Status",
                "slimefun doctor storage status",
                "&7Inspect guarded storage-integrity recovery state.");
        addCommandButton(
                menu,
                22,
                Material.NETHER_STAR,
                "&bUpgrade Readiness",
                "slimefun doctor upgrade",
                "&7Read-only core/addon/runtime upgrade readiness.");
        addCommandButton(
                menu,
                24,
                Material.LECTERN,
                "&dSchema Migration Scan",
                "slimefun doctor migrations schemas scan",
                "&7Probe addon-owned same-ID schema migrations read-only.");
        addCommandButton(
                menu,
                30,
                Material.REDSTONE_TORCH,
                "&cRuntime & Storage Health",
                "slimefun doctor status",
                "&7Shutdown, pending writes, machine isolation and scan state.");

        addBack(menu, 36, "&fBack to Recovery Center", () -> open(player, returnGuide));
        menu.open(player);
    }

    static void openSupportSummary(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        if (!requireRecoveryAccess(player)) {
            return;
        }

        ExternalResourcePackService packs = new ExternalResourcePackService(Slimefun.instance());
        StorageRuntimeSnapshot storage = Slimefun.getStorageRuntimeService().getSnapshot();
        MachineRuntimeSnapshot machines = Slimefun.getMachineRuntimeService().getSnapshot();
        ItemDoctorReport last = Slimefun.getItemDoctorService().getLastReport();
        var textures = Slimefun.getItemTextureService();
        DoctorGuideAssistant.Recommendation recommendation = DoctorGuideAssistant.recommend();
        var platform = Slimefun.getPlatformCompatibilityService().getProfile();
        var guidePlugin = Bukkit.getPluginManager().getPlugin("JustEnoughGuide");
        String guideProvider = guidePlugin == null
                ? "Classic Slimefun Guide"
                : "JEG " + guidePlugin.getPluginMeta().getVersion()
                        + (guidePlugin.isEnabled() ? " (enabled)" : " (disabled)");

        ChestMenu menu = subMenu("&f&lSupport & Diagnostics", 45);
        menu.addItem(
                10,
                menuItem(
                        Material.BOOK,
                        "&fPlatform",
                        "",
                        "&7Slimefun Legacy: &e"
                                + Slimefun.instance().getPluginMeta().getVersion(),
                        "&7Guide: &e" + guideProvider,
                        "&7Server: &e" + platform.getDisplayName(),
                        "&7Minecraft: &e" + platform.getRawMinecraftVersion(),
                        "&7Java: &e" + platform.getJavaFeatureVersion()));
        menu.addItem(
                12,
                menuItem(
                        storage.getPendingWrites() == 0 ? Material.CHEST : Material.REDSTONE,
                        "&fStorage",
                        "",
                        "&7Ready: " + (storage.isReady() ? "&aYes" : "&cNo"),
                        "&7Previous clean shutdown: " + (storage.wasPreviousShutdownClean() ? "&aYes" : "&eNo"),
                        "&7Pending writes: &e" + storage.getPendingWrites()));
        menu.addItem(
                14,
                menuItem(
                        machines.getActiveMachineFailures() == 0 ? Material.FURNACE : Material.BLAST_FURNACE,
                        "&fMachines",
                        "",
                        "&7Active failures: &e" + machines.getActiveMachineFailures(),
                        "&7Paused circuits: &e" + machines.getPausedMachineCircuits(),
                        "&7Observed failures: &e" + machines.getObservedMachineFailures()));
        menu.addItem(
                16,
                menuItem(
                        Material.MAP,
                        "&fResource Pack & Item Textures",
                        "",
                        "&7Ownership: &e" + packs.getOwnershipMode(),
                        "&7Legacy sender: " + (packs.isDeliveryEnabled() ? "&aEnabled" : "&7Disabled"),
                        "&7Known external pack managers: &e" + DoctorGuideAssistant.detectedPackManagers(),
                        "&7Bundled mappings active: &e" + textures.getHostedPackEnabledMappingCount(),
                        "&7Mappings available: &e" + textures.getHostedPackEnableCandidateCount(),
                        "&7Custom mappings preserved: &e" + textures.getHostedPackCustomMappingCount(),
                        "",
                        "&8Sender OFF + mappings ON is valid for a combined pack."));

        menu.addItem(
                20,
                menuItem(
                        DoctorGuideAssistant.dependencyProblemCount() == 0 ? Material.EMERALD : Material.REDSTONE,
                        "&fDependencies & Addons",
                        "",
                        "&7Required dependency problems: "
                                + (DoctorGuideAssistant.dependencyProblemCount() == 0
                                        ? "&a0"
                                        : "&c" + DoctorGuideAssistant.dependencyProblemCount()),
                        "&7Active addon callback records: &e" + DoctorGuideAssistant.addonRuntimeFailureCount(),
                        "&7External integration failures: &e"
                                + Slimefun.getExternalIntegrationService().getActiveFailureCount()));

        if (last == null) {
            menu.addItem(
                    22,
                    menuItem(
                            Material.PAPER,
                            "&fLast Doctor Scan",
                            "",
                            "&7No server-wide Doctor traversal has completed.",
                            "&eRecommended: run Full Doctor Scan."));
        } else {
            menu.addItem(
                    22,
                    menuItem(
                            Material.PAPER,
                            "&fLast Doctor " + (last.isRepairMode() ? "Repair" : "Scan"),
                            "",
                            "&7Complete: " + (last.isComplete() ? "&aYes" : "&eNo"),
                            "&7Slimefun stacks: &e" + last.getSlimefunStacks(),
                            "&7Unknown IDs: &e" + last.getUnknownIds(),
                            "&7Model candidates: &e" + last.getItemModelCandidates() + " &7| repairs: &a"
                                    + last.getItemModelRepairs(),
                            "&7Readiness deferrals: &e" + last.getItemModelReadinessDeferrals(),
                            "&7Owner deferrals (managed / unresolved): &e" + last.getItemModelManagedOwnerDeferrals()
                                    + " / " + last.getItemModelUnresolvedOwnerDeferrals(),
                            "&8Deferrals count encounters and can repeat.",
                            "&7Legacy-ID candidates: &e" + last.getLegacyMigrationCandidates(),
                            "&7Schema candidates: &e" + last.getSchemaMigrationCandidates(),
                            "&7Failures: &e" + last.getFailures()));
        }

        menu.addItem(
                24,
                menuItem(
                        recommendation.issueCount() > 0 ? Material.COMPASS : Material.RECOVERY_COMPASS,
                        "&fRecommended Next Step",
                        "",
                        "&e" + recommendation.title(),
                        "&7" + recommendation.detail(),
                        "",
                        "&eClick to follow recommendation"));
        menu.addMenuClickHandler(24, (clickedPlayer, slot, item, action) -> {
            routeRecommendation(clickedPlayer, returnGuide, recommendation);
            return false;
        });

        menu.addItem(
                30,
                menuItem(
                        Material.WRITABLE_BOOK,
                        "&bPrint Full Support Report to Chat",
                        "",
                        "&7Runs /sf doctor report with the full compact",
                        "&7support snapshot and Doctor next steps.",
                        "&eClick to print"));
        menu.addMenuClickHandler(30, (clickedPlayer, slot, item, action) -> {
            runCommand(clickedPlayer, "slimefun doctor report");
            return false;
        });

        addBack(menu, 36, "&fBack to Recovery Center", () -> open(player, returnGuide));
        menu.open(player);
    }

    private static void openGeneralRepairConfirmation(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        ChestMenu menu = confirmationMenu("&6&lConfirm Names & Lore Repair");
        menu.addItem(
                11,
                menuItem(
                        Material.LIME_CONCRETE,
                        "&aConfirm Names & Lore Repair",
                        "",
                        "&7Runs:",
                        "&f/sf doctor repair confirm",
                        "",
                        "&7Repairs only safely recoverable Slimefun",
                        "&7presentation data across reachable storage.",
                        "&cOnly continue after a full backup."));
        menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
            runCommand(clickedPlayer, "slimefun doctor repair confirm");
            return false;
        });
        menu.addItem(15, menuItem(Material.BARRIER, "&cCancel", "", "&7Return to Additional Recovery Tools."));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            openOtherDoctorFixes(clickedPlayer, returnGuide);
            return false;
        });
        menu.open(player);
    }

    private static void openRemoveModelsConfirmation(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        int mappingCandidates = Slimefun.getItemTextureService().getHostedPackRemovalCandidateCount();
        ChestMenu menu = confirmationMenu("&d&lConfirm Remove Item Models");

        if (mappingCandidates > 0) {
            menu.addItem(
                    11,
                    menuItem(
                            Material.RED_CONCRETE,
                            "&cConfirm Remove Item Models",
                            "",
                            "&7Resets only exact Legacy bundled mappings to 0.",
                            "&8Does NOT unregister Slimefun items or machines.",
                            "&aDo not use merely because Legacy's sender is disabled.",
                            "&7External/combined packs may still depend on them.",
                            "",
                            "&7Afterward: stop normally, restart, scan, then",
                            "&7use Resource Pack Item Texture Repairs if needed.",
                            "&cOnly continue after a full backup."));
            menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
                runCommand(clickedPlayer, "slimefun doctor item-models remove-resourcepack-texture-ids confirm");
                return false;
            });
        } else {
            menu.addItem(
                    11,
                    menuItem(
                            Material.GRINDSTONE,
                            "&7No Legacy Item Models to Remove",
                            "",
                            "&7Doctor found no exact bundled mapping values",
                            "&7that are eligible for removal.",
                            "",
                            "&aNo removal action is necessary.",
                            "&eUse Item Texture Repairs for stale stored items."));
            menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
                openItemTextureRepairs(clickedPlayer, returnGuide);
                return false;
            });
        }

        menu.addItem(15, menuItem(Material.BARRIER, "&cCancel", "", "&7Return without making changes."));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            openRemoveModelsFlow(clickedPlayer, returnGuide);
            return false;
        });
        menu.open(player);
    }

    private static void openTextureRepairConfirmation(@Nonnull Player player, @Nonnull ItemStack returnGuide) {
        ChestMenu menu = confirmationMenu("&e&lConfirm Item Texture Repair");
        menu.addItem(
                11,
                menuItem(
                        Material.ORANGE_CONCRETE,
                        "&eConfirm Disabled Model Cleanup",
                        "",
                        "&7Runs:",
                        "&f/sf doctor item-models repair confirm",
                        "",
                        "&7Repairs only eligible stale exact bundled",
                        "&7model data on reachable stored Slimefun items.",
                        "&8Custom/non-matching model data is preserved.",
                        "&cOnly continue after reviewing a scan and backup."));
        menu.addMenuClickHandler(11, (clickedPlayer, slot, item, action) -> {
            runCommand(clickedPlayer, "slimefun doctor item-models repair confirm");
            return false;
        });
        menu.addItem(15, menuItem(Material.BARRIER, "&cCancel", "", "&7Return without making changes."));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            openItemTextureRepairs(clickedPlayer, returnGuide);
            return false;
        });
        menu.open(player);
    }

    private static void addCommandButton(
            @Nonnull ChestMenu menu,
            int slot,
            @Nonnull Material material,
            @Nonnull String name,
            @Nonnull String command,
            @Nonnull String... lore) {
        String[] fullLore = Arrays.copyOf(lore, lore.length + 2);
        fullLore[lore.length] = "";
        fullLore[lore.length + 1] = "&eClick to run /" + command;
        menu.addItem(slot, menuItem(material, name, fullLore));
        menu.addMenuClickHandler(slot, (player, clickedSlot, item, action) -> {
            runCommand(player, command);
            return false;
        });
    }

    private static void addBack(@Nonnull ChestMenu menu, int slot, @Nonnull String name, @Nonnull Runnable action) {
        menu.addItem(slot, menuItem(Material.ARROW, name));
        menu.addMenuClickHandler(slot, (player, clickedSlot, item, clickAction) -> {
            action.run();
            return false;
        });
    }

    private static void runCommand(@Nonnull Player player, @Nonnull String command) {
        player.closeInventory();
        player.performCommand(command);
    }

    private static void sendInspection(
            @Nonnull Player player, @Nonnull String label, @Nonnull ItemDoctorReport report) {
        player.sendMessage(Component.text("Slimefun Doctor — " + label, NamedTextColor.GOLD));
        player.sendMessage(Component.text("Slimefun stacks: ", NamedTextColor.GRAY)
                .append(Component.text(report.getSlimefunStacks(), NamedTextColor.YELLOW)));
        player.sendMessage(Component.text("Presentation findings: ", NamedTextColor.GRAY)
                .append(Component.text(report.getCjkStacks() + report.getCjkBlocks(), NamedTextColor.YELLOW)));
        player.sendMessage(Component.text("Unknown IDs: ", NamedTextColor.GRAY)
                .append(Component.text(report.getUnknownIds(), NamedTextColor.YELLOW)));
        player.sendMessage(Component.text("Unresolved templates: ", NamedTextColor.GRAY)
                .append(Component.text(report.getUnresolvedTemplates(), NamedTextColor.YELLOW)));
        player.sendMessage(Component.text("Item-model candidates: ", NamedTextColor.GRAY)
                .append(Component.text(report.getItemModelCandidates(), NamedTextColor.YELLOW)));
        player.sendMessage(Component.text("No changes were made.", NamedTextColor.GRAY));
    }

    private static ItemStack playerHead(@Nonnull Player player) {
        ItemStack item = menuItem(
                Material.PLAYER_HEAD,
                "&e" + player.getName(),
                "",
                "&7Click to review a targeted repair for this",
                "&7player's inventory and ender chest.");
        if (item.getItemMeta() instanceof SkullMeta meta) {
            meta.setOwningPlayer(player);
            item.setItemMeta(meta);
        }
        return item;
    }

    private static ChestMenu subMenu(@Nonnull String title, int size) {
        ChestMenu menu = new ChestMenu(title);
        menu.setSize(size);
        menu.setEmptySlotsClickable(false);
        fill(menu, size);
        return menu;
    }

    private static ChestMenu confirmationMenu(@Nonnull String title) {
        return subMenu(title, 27);
    }

    private static void fill(@Nonnull ChestMenu menu, int size) {
        for (int slot = 0; slot < size; slot++) {
            menu.addItem(slot, ChestMenuUtils.getBackground(), ChestMenuUtils.getEmptyClickHandler());
        }
    }

    private static void addCancel(@Nonnull ChestMenu menu, @Nonnull ItemStack returnGuide) {
        menu.addItem(
                15,
                menuItem(Material.BARRIER, "&cCancel", "", "&7Return to the Recovery Center without making changes."));
        menu.addMenuClickHandler(15, (clickedPlayer, slot, item, action) -> {
            open(clickedPlayer, returnGuide);
            return false;
        });
    }

    private static String abbreviate(@Nonnull String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, Math.max(0, maxLength - 3)) + "...";
    }

    private static ItemStack menuItem(@Nonnull Material material, @Nonnull String name, @Nonnull String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(
                LegacyComponentSerializer.legacyAmpersand().deserialize(name).decoration(TextDecoration.ITALIC, false));
        meta.lore(Arrays.stream(lore)
                .map(line -> LegacyComponentSerializer.legacyAmpersand()
                        .deserialize(line)
                        .decoration(TextDecoration.ITALIC, false))
                .toList());
        item.setItemMeta(meta);
        return item;
    }
}
