#!/usr/bin/env python3
"""Verify guarded Item Doctor cleanup for stale Slimefun Legacy item-model values."""

from pathlib import Path
import sys

ROOT = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
ERRORS: list[str] = []


def read(path: str) -> str:
    file = ROOT / path
    if not file.is_file():
        ERRORS.append(f"missing required file: {path}")
        return ""
    return file.read_text(encoding="utf-8")


def require(value: bool, message: str) -> None:
    if not value:
        ERRORS.append(message)


def reject(value: bool, message: str) -> None:
    if value:
        ERRORS.append(message)


textures = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/CustomTextureService.java")
bootstrap = read("src/main/java/io/github/thebusybiscuit/slimefun4/implementation/Slimefun.java")
executor = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ItemModelRepairExecutor.java")
enable_executor = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ItemModelEnableExecutor.java")
presentation = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ItemPresentationDoctor.java")
service = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ItemDoctorService.java")
report = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ItemDoctorReport.java")
command = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/commands/subcommands/DoctorCommand.java")
doctor_router = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/commands/subcommands/DoctorRouterCommand.java")
doctor_next_steps = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/commands/subcommands/DoctorNextSteps.java")
support_report = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/commands/subcommands/DoctorSupportReport.java")
tabs = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/commands/SlimefunTabCompleter.java")
pack_action = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/guide/options/DoctorPackAction.java")
doctor_menu = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/guide/options/DoctorGuideMenu.java")
resource_pack_menu = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/guide/options/ResourcePackGuideMenu.java")
doctor_assistant = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/guide/options/DoctorGuideAssistant.java")
operations_menu = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/guide/options/DoctorOperationsCenterMenu.java")
ownership_mode = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/ResourcePackOwnershipMode.java")
pack_service = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/ExternalResourcePackService.java")
addons_config = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/config/CuriositiesConfig.java")
docs = read("docs/wiki/Doctor-and-Diagnostics.md")
command_wiki = read("docs/wiki/Slimefun-Doctor-Commands.md")
test = read("src/test/java/io/github/thebusybiscuit/slimefun4/core/services/stability/TestItemDoctorReportItemModels.java")

pack_doctor = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ResourcePackDoctorService.java")
pack_backup = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ResourcePackDoctorBackup.java")
pack_executor = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ResourcePackModelExecutor.java")
pack_command = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/commands/subcommands/DoctorResourcePackCommand.java")
pack_listener = read("src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ResourcePackDoctorListener.java")
gateway = read("src/main/java/com/xzavier0722/mc/plugin/slimefun4/storage/controller/PersistedItemStorageMaintenance.java")
require('case "resource-pack", "resourcepack", "rp" -> DoctorResourcePackCommand.run(plugin, sender, args);' in command,
        "resource-pack Doctor and its aliases must route to the install/uninstall command")
require('mode.equals("confirm")' in pack_command and 'service.begin(action' in pack_command,
        "install/uninstall changes require explicit confirm")
require('"prepared"' in pack_doctor and '"awaiting-restart"' in pack_doctor and 'getHostedPackTemplateMismatchCount' in pack_doctor,
        "confirmed cleanup must persist restart authorization and wait for fresh templates")
require('if (!this.job.phase().equals("active"))' in pack_doctor,
        "active cleanup resumes must preserve later sender/ownership/URL choices")
require("PersistedItemStorageMaintenance" in pack_doctor and "maintenance.rewrite(requests)" in pack_doctor,
        "unloaded inventory rewrites must use the guarded storage gateway")
require(pack_executor.index("backup.save(identity, verifiedCopy(original, item, staged))")
        < pack_executor.index("if (!sameNumericSlot(original, item))")
        < pack_executor.index("item.setItemMeta(prepared)"),
        "live model cleanup must verify the backup copy and recheck the original before publishing metadata")
require("channel.force(true)" in pack_backup and "original.equals" in pack_backup,
        "item journals require durable, round-trip-checked original payloads")
require("service.deferredExecutor()" in pack_listener and "new ResourcePackModelExecutor(true" in pack_doctor,
        "join/load continuation must depend on a confirmed saved operation")
require("key.addCondition(ownerField, record.ownerKey())" in gateway
        and "key.addCondition(FieldKey.INVENTORY_SLOT, record.slotKey())" in gateway
        and "key.addField(FieldKey.INVENTORY_ITEM)" in gateway,
        "SQLite rewrites must update the existing owner/slot rather than perform insert-only writes")

require("SlimefunItem.getById(slimefunId) == null" in executor,
        "item-model cleanup must require a currently registered Slimefun ID")
require("!canRemoveMapping(slimefunId, bundledModel)" in executor
        and "textures.hasExactModelData(id, 0)" in executor
        and "previewMappingRemoval && !repair && textures.hasExactModelData(id, bundled)" in executor,
        "item-model cleanup must refuse IDs whose current server mapping is still non-zero")
require("Float.compare(floats.get(0), (float) bundledModel) != 0" in executor,
        "item-model cleanup must require an exact first-float match to the bundled mapping")
require("floats.remove(0)" in executor,
        "item-model cleanup must remove only Slimefun's first model float")
require("component.getFlags().isEmpty()" in executor
        and "component.getStrings().isEmpty()" in executor
        and "component.getColors().isEmpty()" in executor,
        "item-model cleanup must inspect all modern CustomModelData component lanes before clearing it")
require("currentMeta.setCustomModelDataComponent(null)" in executor,
        "single-value stale model data must be removed as a component, not left as empty metadata")
require("component.setFloats(floats)" in executor and "currentMeta.setCustomModelDataComponent(component)" in executor,
        "additional custom-model component values must be preserved")
require("ItemMeta originalMeta = currentMeta.clone()" in executor and "item.setItemMeta(originalMeta)" in executor,
        "failed item-model cleanup must restore original metadata")
require("MAX_CONTAINER_DEPTH = 4" in executor,
        "item-model cleanup nested-container traversal must remain bounded")
require("MAX_CONTAINER_DEPTH = 4" in enable_executor
        and "Float.compare(floats.get(0), (float) bundledModel) != 0" in enable_executor
        and "itemModelConflictFound(slimefunId)" in enable_executor
        and "floats.add((float) bundledModel)" in enable_executor,
        "hosted-pack adoption executor must remain bounded, conflict-preserving and exact")

reject("migrateHostedPackModels" in textures,
       "item-model startup must never force-upgrade existing zero mappings to bundled hosted-pack values")
start = textures.index("private void loadDefaultValues()")
startup_defaults = textures[start:textures.index("public boolean wasHostedPackModelMigrationApplied()", start)]
reject("migrateAccidentalDeepcorePaxelMappings" in textures or "DEEPCORE_PAXEL_VISUAL_SEPARATION" in textures,
       "the bundled Deepcore model is valid on partial maps and startup must preserve existing migration metadata")
require("if (!config.contains(key))" in startup_defaults
        and "var cfg = BundledItemModels.load();" in startup_defaults
        and "for (var entry : cfg.entrySet())" in startup_defaults
        and "seedBundledModels ? entry.getValue() : 0" in startup_defaults,
        "only missing mappings on verified fresh installs may receive bundled model numbers")
require("Files.notExists(storageDirectory, LinkOption.NOFOLLOW_LINKS)" in textures
        and "entries.findAny().isEmpty()" in textures
        and "this(config, false)" in textures
        and "CustomTextureService.isFreshInstallation(" in bootstrap
        and bootstrap.find("freshModelDefaults =") < bootstrap.find("new SlimefunConfigManager(this)")
        and 'new CustomTextureService(new Config(this, "item-models.yml"), freshModelDefaults)' in bootstrap,
        "fresh-default eligibility must be captured before config/storage creation and fail closed for upgrades")
require("wasHostedPackModelMigrationApplied()" in textures
        and "getHostedPackRollbackCandidateCount()" in textures
        and "rollbackHostedPackMigrationMappings()" in textures,
        "v4.1.52 item-model rollback helpers are missing")
require("getHostedPackRemovalCandidateCount()" in textures
        and "removeHostedPackMappings()" in textures,
        "general exact bundled resource-pack model removal helpers are missing")
require("Integer.valueOf(expected).equals(config.getConfiguration().get(id))" in textures
        and "configured.equals(original.get(id))" in textures
        and "configured.equals(previous.get(id))" in textures
        and "!hasExactModelData(id2, model)" in textures
        and "!textures.hasExactModelData(id, configured)" in enable_executor,
        "Doctor must reject coerced model values before resetting, enabling or refreshing")
require("hasExactModelData(key, bundledModel)" in textures and "config.setValue(key, 0)" in textures,
        "v4.1.52 rollback must only reset exact bundled mappings to zero")
require("getHostedPackEnableCandidateCount()" in textures
        and "getHostedPackEnabledMappingCount()" in textures
        and "getHostedPackCustomMappingCount()" in textures
        and "enableHostedPackMappings()" in textures,
        "safe hosted-pack opt-in mapping helpers are missing")
require("hasExactModelData(key, 0)" in textures and "config.setValue(key, bundledModel)" in textures,
        "hosted-pack opt-in must only promote exact zero mappings to bundled values")

require("itemModelInspector = new ItemModelRepairExecutor(false)" in presentation,
        "normal Item Doctor scan must initialize the guarded read-only item-model matcher")
require("if (!repair)" in presentation and "itemModelInspector.inspectCandidate(item, itemId, report)" in presentation,
        "normal read-only Item Doctor scan must test item-model candidates without repairing them")

require("startItemModelRun(boolean repair" in service,
        "Item Doctor service must expose explicit item-model scan/repair traversal")
require("new ItemModelRepairExecutor(repair)" in service,
        "item-model traversal must use the guarded executor")
require("startItemModelEnableRun(boolean repair" in service and "new ItemModelEnableExecutor(repair)" in service,
        "Item Doctor service must expose the explicit hosted-pack adoption traversal")
automatic_region = service[service.find("@EventHandler"):service.find("private final class ServerRun")]
reject("startItemModelRun(" in automatic_region,
       "automatic Item Doctor listeners must never invoke item-model cleanup")
reject("startItemModelEnableRun(" in automatic_region,
       "automatic Item Doctor listeners must never invoke hosted-pack adoption")

require("itemModelCandidates" in report and "itemModelRepairs" in report,
        "Doctor report must retain dedicated item-model candidate/repair counters")
require("itemModelConflicts" in report and "getItemModelConflictCounts()" in report,
        "Doctor report must retain hosted-pack conflict counters")
require('case "item-models", "itemmodels", "models"' in command,
        "Doctor command must expose the item-model compatibility group")
require('action.equals("scan")' in command,
        "item-model Doctor must expose a read-only scan")
require('args[3].equalsIgnoreCase("confirm")' in command,
        "item-model repair must require explicit confirm")
require("service.startItemModelRun(repair" in command,
        "item-model command must use the server-wide Doctor traversal")
require('"item-models"' in tabs and '"remove-resourcepack-texture-ids"' in tabs,
        "item-model Doctor tab completion is missing resource-pack texture ID removal")
require('"enable-pack"' in tabs and 'List.of("scan", "confirm")' in tabs,
        "item-model Doctor tab completion is missing hosted-pack adoption")
require('"remove-resourcepack-texture-ids"' in command and '"rollback-v52"' in command
        and "removeHostedPackMappings()" in command,
        "item-model Doctor must expose descriptive exact bundled removal with the v4.1.52 legacy alias")
require('"enable-pack"' in command and "enableHostedPackMappings()" in command
        and "startItemModelEnableRun(repair" in command,
        "item-model Doctor must expose guarded hosted-pack adoption")
require("&aEnable Legacy Pack Sender" in doctor_menu
        and "&6Upgrade Items for Resource Pack" in doctor_menu
        and "&cDisable Legacy Pack Sender" in doctor_menu
        and "&dRemove Resource-Pack Item Models" in doctor_menu
        and "&eResource Pack Item Texture Repairs" in doctor_menu,
        "Guide Doctor menu must retain four clearly separated resource-pack admin actions")
pack_flow = doctor_menu.partition("private static void openPackUpgradeFlow(")[2].partition(
    "private static void openRemoveModelsFlow(")[0]
confirmation = pack_flow.partition("private static void openPackConfirmation(")[2]
cleanup = doctor_menu.partition("private static void openItemTextureRepairs(")[2].partition(
    "private static void ")[0]
require(all(f'"slimefun doctor rp {action}"' in pack_action
            for action in ("sync confirm", "refresh confirm", "live confirm", "off"))
        and all(f"DoctorPackAction.{action}" in pack_flow for action in ("SYNC", "REFRESH", "LIVE", "OFF"))
        and "openPackConfirmation(player, guide, action, backup)" in pack_flow
        and "requireRecoveryAccess(clickedPlayer)" in confirmation
        and "action.canConfirm(" in confirmation and "pack.backupPath()" in confirmation
        and all(f'pack.numericUpgradeAvailability("{operation}")' in pack_flow
                and f"{operation}.available()" in pack_flow and f"{operation}.reason()" in pack_flow
                for operation in ("sync", "refresh"))
        and "pack.isLiveUpgradeReady()" in confirmation and "pack.isSweepActive()" in confirmation
        and "runCommand(clickedPlayer, action.command)" in confirmation
        and "Objects.equals(displayedBackup, currentBackup)" in pack_action,
        "Guide texture updates must confirm the saved operation and recheck access and readiness")
# Check the complete monitor body, so a lock around only the read is insufficient.
locked_confirmation = ""
lock_body = confirmation.partition("synchronized (pack) {")[2]
depth = 1
for index, character in enumerate(lock_body):
    if character == "{":
        depth += 1
    elif character == "}":
        depth -= 1
    if depth == 0:
        locked_confirmation = lock_body[:index]
        break
require("action.canConfirm(" in locked_confirmation
        and "pack.backupPath()" in locked_confirmation
        and "pack.numericUpgradeAvailability(operation)" in locked_confirmation
        and "availability == null || availability.available()" in locked_confirmation
        and "availability.reason()" in locked_confirmation
        and "case SYNC, REFRESH -> !running && numericAvailable;" in pack_action
        and "runCommand(clickedPlayer, action.command)" in locked_confirmation,
        "Guide confirmation must recheck numeric admission and checkpoint under the pack monitor through dispatch")
reject("item-models enable-pack" in doctor_menu,
        "Guide numeric upgrades must use RP Doctor so operators can opt into live repair")
require('"slimefun doctor item-models remove-resourcepack-texture-ids confirm"' in doctor_menu
        and '"slimefun doctor item-models repair confirm"' in doctor_menu
        and '"slimefun doctor item-models scan"' in cleanup and "getLastReport" not in cleanup,
        "Keep removal and disabled-model cleanup separate from a previous numeric pass")
require("hasModelCandidatesToReview()" in report and "last.hasModelCandidatesToReview()" in doctor_assistant
        and "report.hasModelCandidatesToReview()" in doctor_next_steps
        and "delivery.isDeliveryEnabled()" in doctor_next_steps
        and "report.hasModelCandidatesToReview()" in operations_menu
        and "completedRepairsDoNotRecommendRemovingModelsOrHideDeferrals" in test,
        "Completed repairs must not trigger another cleanup recommendation")
require("isSweepActive()" in doctor_assistant and "isSweepActive()" in operations_menu
        and "!doctorBusy" in operations_menu and "isSweepActive()" in doctor_next_steps
        and "DoctorResourcePackCommand.showProgress" in support_report,
        "Guide, restart advice and support reports must account for the database phase")
require("setDeliveryEnabled(true)" in doctor_menu and "setDeliveryEnabled(false)" in doctor_menu,
        "Guide Doctor menu must keep explicit server resource-pack enable/disable controls")
require("setResourcePackEnabled(boolean enabled)" in addons_config
        and "setDeliveryEnabled(boolean enabled)" in pack_service,
        "resource-pack admin toggle must persist through the dedicated Legacy addons configuration")
require('player.hasPermission("slimefun.command.doctor")' in doctor_menu,
        "Recovery Center must enforce the OP/admin Doctor permission at the menu boundary")
require("DOCTOR_WIKI_URL" in doctor_menu
        and "&bSlimefun Doctor Wiki" in doctor_menu
        and "Slimefun-Doctor-Commands" in doctor_menu,
        "Recovery Center must link to the maintained Slimefun Doctor command wiki")
require("/sf doctor status" in command_wiki
        and "/sf doctor item-models remove-resourcepack-texture-ids confirm" in command_wiki
        and "/sf doctor storage repair <full-fingerprint>" in command_wiki
        and "/sf doctor migrations execute <plugin> <fingerprint>" in command_wiki
        and "/sf tick top" in command_wiki,
        "Doctor command wiki must retain the core recovery, storage, migration and performance references")
require('player.hasPermission("slimefun.command.doctor")' in operations_menu
        and "requireRecoveryAccess(player)" in operations_menu,
        "Recovery Center advanced dashboards must enforce the same OP/admin permission")
require("&6Resource Pack & Item Textures" in doctor_menu
        and "&eResource Pack Item Texture Repairs" in doctor_menu
        and "&dRemove Resource-Pack Item Models" in doctor_menu,
        "Recovery Center must keep resource-pack delivery, texture repair, and model removal clearly separated")
require("&a&lEnable Legacy Pack Sender" in doctor_menu
        and "&c&lDisable Legacy Pack Sender" in doctor_menu
        and "&aConfirm Enable Sender" in doctor_menu
        and "&cConfirm Disable Sender" in doctor_menu,
        "Recovery Center sender toggles must require explicit confirmation")
require("&cLegacy Pack Sender Not Ready" in doctor_menu
        and "service.isConfiguredUrlValid()" in doctor_menu
        and "service.isConfiguredSha1Valid()" in doctor_menu
        and "openResourcePackPreflight(player, returnGuide)" in doctor_menu,
        "invalid pack configuration must route to preflight instead of sender enablement")
require("&eLegacy Sender Flag Conflict" in doctor_menu
        and "&eResolve Sender Flag Conflict" in doctor_menu
        and "&eConfirm Clear Sender Flag" in doctor_menu
        and "service.isSenderFlagEnabled()" in doctor_menu,
        "suppressed raw sender flags must be surfaced as an explicit recoverable conflict")
require("&7Current ownership: &e" in doctor_menu
        and "&7After confirm: &a" in doctor_menu
        and "&8EXTERNAL/NONE is reconciled to LEGACY." in doctor_menu
        and "&8LEGACY ownership is reconciled back to AUTO." in doctor_menu
        and "Item-model mappings are never changed." in doctor_menu,
        "sender controls must show the resulting ownership and avoid implying item-model mutation")
require('"slimefun doctor rp sync scan"' in pack_flow
        and '"slimefun doctor rp refresh scan"' in pack_flow
        and '"slimefun doctor rp status"' in pack_flow
        and "&a1. Audit Model Removal" in doctor_menu
        and '"slimefun doctor item-models remove-resourcepack-texture-ids"' in doctor_menu,
        "resource-pack mutation paths must expose a read-only scan/audit step before confirmation")
require("&8Does NOT unregister Slimefun items or machines." in doctor_menu
        and "&7No Legacy Item Models to Remove" in doctor_menu,
        "item-model removal UI must state its safe boundary and never masquerade as stored-item repair")
require('player.hasPermission(DOCTOR_PERMISSION)' in resource_pack_menu
        and "&6&lSlimefun Recovery Center" in resource_pack_menu,
        "player resource-pack menu must hide the Recovery Center shortcut from non-admin users")
require("&bAdditional Recovery Tools" in doctor_menu
        and '"slimefun doctor scan"' in doctor_menu
        and '"slimefun doctor repair confirm"' in doctor_menu
        and '"slimefun doctor item-models scan"' in doctor_menu
        and '"slimefun doctor migrations plan"' in doctor_menu
        and '"slimefun doctor status"' in doctor_menu,
        "Guide Doctor menu must retain alternative diagnostic and repair paths")
require("&bResource Pack Preflight" in doctor_menu
        and "&6Player & Item Repair" in doctor_menu
        and "&dAddon & Dependency Health" in doctor_menu
        and "&cRuntime Recovery" in doctor_menu
        and "&fSupport & Diagnostics Summary" in doctor_menu,
        "Guide Doctor console must retain preflight, targeted repair, addon/dependency, runtime and support views")
require('getPlugin("JustEnoughGuide")' in doctor_menu
        and '"&7Guide: &e" + guideProvider' in doctor_menu,
        "support summary must identify whether JEG or the classic guide is active")
require("&aSupported setup:" in doctor_menu
        and "Legacy sender OFF" in doctor_menu
        and "External/combined packs may still need these mappings." in doctor_menu,
        "Guide Doctor must clearly support external/combined pack delivery without implying model cleanup")
require("&3Advanced System Health" in doctor_menu
        and "&6Performance Health" in operations_menu
        and "&bUpgrade Center" in operations_menu
        and "&eStorage & Persistence Center" in operations_menu
        and "&dProxy & Player Identity" in operations_menu
        and "&3Resource-Pack Ownership" in operations_menu,
        "Guide Doctor must retain the unified operations center and health lanes")
require("&fItems" in operations_menu
        and "&fStorage" in operations_menu
        and "&fMachines" in operations_menu
        and "&fAddons" in operations_menu
        and "&fProxy" in operations_menu
        and "&fResource Pack" in operations_menu,
        "Operations Center must retain the six top-level status cards")
require("ResourcePackOwnershipMode.EXTERNAL" in operations_menu
        and "Slimefun model mappings may remain enabled." in operations_menu
        and "This still does NOT remove item-model mappings." in operations_menu,
        "Operations Center must preserve external/combined pack mapping semantics")
require("AUTO" in ownership_mode and "LEGACY" in ownership_mode
        and "EXTERNAL" in ownership_mode and "NONE" in ownership_mode,
        "resource-pack ownership modes are incomplete")
require("setOwnershipMode(@Nonnull ResourcePackOwnershipMode mode)" in pack_service
        and "case EXTERNAL, NONE -> false;" in pack_service,
        "resource-pack ownership must safely synchronize Legacy sender state")
require("Action.PACK_PREFLIGHT" in doctor_assistant
        and "Action.PROXY_HEALTH" in doctor_assistant
        and "Action.PERFORMANCE_HEALTH" in doctor_assistant
        and "Action.STORAGE_HEALTH" in doctor_assistant,
        "Doctor Assistant must retain operations-health routing lanes")
require("getOwnershipMode() == ResourcePackOwnershipMode.NONE" in doctor_assistant
        and "Review Unused Slimefun Model Mappings" in doctor_assistant,
        "explicit NONE ownership may recommend review but not automatic model cleanup")
reject("removeHostedPackMappings()" in doctor_assistant,
        "Doctor Assistant must never directly remove resource-pack item-model mappings")
require('"slimefun doctor upgrade plan"' in operations_menu
        and '"slimefun doctor migrations schemas storage status"' in operations_menu
        and '"slimefun doctor migrations schemas storage ids status"' in operations_menu
        and '"slimefun doctor migrations schemas storage backpacks status"' in operations_menu,
        "Operations Center must retain read-only upgrade and persisted-storage lanes")
require("This GUI intentionally does not execute migration" in operations_menu,
        "Upgrade Center must keep migration execution outside the GUI and behind native fingerprints")

require("testForPlayer(@Nonnull Player player)" in pack_service
        and "getEffectivePackUrl()" in pack_service
        and "isConfiguredUrlValid()" in pack_service
        and "isConfiguredSha1Valid()" in pack_service,
        "resource-pack Doctor preflight/test helpers are missing")
require("class DoctorGuideAssistant" in doctor_assistant
        and "static @Nonnull Recommendation recommend()" in doctor_assistant
        and "Action.UPGRADE_PACK_ITEMS" in doctor_assistant
        and "Action.RUNTIME_HEALTH" in doctor_assistant
        and "Action.DEPENDENCY_HEALTH" in doctor_assistant,
        "Guide Doctor recommendation engine is missing key safe routing lanes")
reject("REVIEW_MODEL_CLEANUP," in doctor_assistant[doctor_assistant.find("static @Nonnull Recommendation recommend()"):],
        "Doctor assistant must not recommend removing model mappings merely from sender/resource-pack state")
require('args[1].equalsIgnoreCase("report")' in doctor_router
        and "DoctorSupportReport.send(plugin, sender)" in doctor_router
        and "[Resource Pack + Item Models]" in support_report
        and 'getPlugin("JustEnoughGuide")' in support_report
        and '"&7Guide: &f" + guideProvider' in support_report
        and "Classic Slimefun Guide" in support_report
        and "custom/combined pack" in support_report
        and "DoctorNextSteps.send(sender, itemDoctor)" in support_report,
        "Doctor support report must expose custom-pack and item-model state through the router-level reporter")
require('"report"' in tabs,
        "Doctor support report tab completion is missing")
require("removeConfiguredPack(player)" in pack_service,
        "disabling the Legacy resource-pack sender must remove only Legacy's pack UUID from online players")
require("custom/combined pack" in doctor_next_steps
        and "sender being disabled is not evidence" in doctor_next_steps,
        "historical item-model next steps must not imply cleanup for external/custom pack setups")

require("/sf doctor item-models scan" in docs and "/sf doctor item-models repair confirm" in docs,
        "item-model Doctor documentation is missing")
require("/sf doctor item-models enable-pack scan" in docs
        and "/sf doctor item-models enable-pack confirm" in docs,
        "hosted-pack adoption documentation is missing")
require("testItemModelCandidateCountsAndRepairs" in test,
        "item-model Doctor report regression test is missing")
require("testItemModelConflictCounts" in test,
        "hosted-pack conflict report regression test is missing")

if ERRORS:
    print("Item-model Doctor verification failed:")
    for error in ERRORS:
        print(" -", error)
    raise SystemExit(1)

print("Item-model Doctor verification passed.")
print("- cleanup is explicit and never automatic")
print("- existing zero mappings are never force-upgraded to hosted-pack models")
print("- historical rollback remains available while general cleanup removes any exact bundled Legacy mappings")
print("- Guide admin Doctor keeps separate sender, item-upgrade, sender-disable and remove-model actions")
print("- external/combined pack delivery is a supported state and never implies model cleanup")
print("- Doctor Assistant remains read-only and routes operators to existing guarded repair lanes")
print("- Operations Center retains items/storage/machines/addons/proxy/resource-pack health lanes")
print("- explicit pack ownership preserves EXTERNAL combined-pack mappings and keeps NONE cleanup review-only")
print("- hosted-pack adoption is explicit, zero-only, storage-aware and conflict-preserving")
print("- only exact bundled first-float matches on IDs configured to 0 are eligible")
print("- unrelated modern CustomModelData lanes remain preserved")
print("- nested containers and server-wide Doctor storage traversal remain bounded")
