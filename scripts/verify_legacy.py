#!/usr/bin/env python3
"""Run every Slimefun Legacy source invariant from one command."""

from __future__ import annotations

import subprocess
import sys
from pathlib import Path

PHASE1B_MARKER = "Slimefun Legacy 4.1.18 Phase 1B internal guide guards."
RELEASE_MARKER = "Slimefun Legacy 4.1.18 Item Doctor failure isolation."


def run_script(script: Path, root: Path, label: str | None = None) -> int:
    print(f"\n==> {label or script.name}", flush=True)
    result = subprocess.run([sys.executable, str(script), str(root)], cwd=root, check=False)
    return result.returncode


def ensure_guide_runtime_phase1b(root: Path) -> int:
    updater = root / "scripts" / "apply_guide_runtime_phase1b.py"
    verifier = root / "scripts" / "verify_guide_runtime_phase1b.py"
    classic = root / "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/guide/SurvivalSlimefunGuide.java"
    enhanced = root / "src/main/java/io/github/thebusybiscuit/slimefun4/implementation/guide/enhanced/EnhancedSurvivalSlimefunGuide.java"
    if not updater.is_file() or not verifier.is_file():
        return 0
    classic_applied = classic.is_file() and PHASE1B_MARKER in classic.read_text(encoding="utf-8")
    enhanced_applied = enhanced.is_file() and PHASE1B_MARKER in enhanced.read_text(encoding="utf-8")
    if classic_applied and enhanced_applied:
        return 0
    return run_script(updater, root, "apply_guide_runtime_phase1b.py")


def ensure_release_4_1_18(root: Path) -> int:
    updater = root / "scripts" / "apply_release_4_1_18.py"
    doctor = root / "src/main/java/io/github/thebusybiscuit/slimefun4/core/services/stability/ItemPresentationDoctor.java"
    changelog = root / "EVERYTHING_THAT_CHANGED.md"
    if not updater.is_file():
        return 0
    doctor_ready = doctor.is_file() and RELEASE_MARKER in doctor.read_text(encoding="utf-8")
    changelog_ready = changelog.is_file() and "# Slimefun Legacy 4.1.18" in changelog.read_text(encoding="utf-8")
    if doctor_ready and changelog_ready:
        return 0
    return run_script(updater, root, "apply_release_4_1_18.py")


def main() -> int:
    root = Path(sys.argv[1] if len(sys.argv) > 1 else ".").resolve()
    result = ensure_guide_runtime_phase1b(root)
    if result != 0:
        return result
    result = ensure_release_4_1_18(root)
    if result != 0:
        return result

    scripts = (
        "test_runtime_download.py",
        "verify_english.py",
        "verify_localization_keys.py",
        "verify_chunk_load_threading.py",
        "verify_thread_utils_dispatcher.py",
        "check_api_annotations.py",
        "verify_api_compatibility.py",
        "verify_part2.py",
        "verify_part3.py",
        "verify_part4.py",
        "verify_folia_phase1.py",
        "verify_enhanced_guide.py",
        "verify_enhanced_guide_phase2.py",
        "verify_enhanced_guide_phase3.py",
        "verify_enhanced_guide_phase3_1.py",
        "verify_enhanced_guide_phase4.py",
        "verify_enhanced_guide_phase4_1a.py",
        "verify_enhanced_guide_phase4_1b.py",
        "verify_enhanced_guide_phase4_1c.py",
        "verify_enhanced_guide_phase4_1d.py",
        "verify_guide_runtime_phase1b.py",
        "verify_release_4_1_18.py",
        "verify_core_platform_phase1a.py",
        "test_upstream_maintenance_policy.py",
        "verify_core_platform_phase1b.py",
        "verify_core_platform_phase1c.py",
        "verify_core_platform_phase1d.py",
        "verify_core_platform_phase1e.py",
        "verify_core_platform_phase1f.py",
        "verify_core_platform_phase1g.py",
        "verify_core_platform_phase1h.py",
        "verify_core_platform_phase1i.py",
        "verify_core_platform_phase1j.py",
        "verify_core_platform_phase1k.py",
        "verify_phase1k_dependency_contract.py",
        "verify_item_doctor_translation_recovery.py",
        "verify_item_model_doctor.py",
        "verify_doctor_migrations.py",
        "verify_smartspawner_doctor.py",
        "verify_doctor_schema_migrations.py",
        "verify_doctor_schema_execution.py",
        "verify_doctor_upgrade_workflow.py",
        "verify_doctor_world_migration.py",
        "verify_doctor_backpack_item_id_migration.py",
        "test_doctor_storage_recovery.py",
        "verify_storage_migration_scope_coverage.py",
        "verify_inventory_persistence_correctness.py",
        "test_java_layout.py",
        "test_scoped_write_submission_contract.py",
        "verify_resource_pack_migration.py",
        "verify_release_resource_pack.py",
        "verify_documentation_consolidation.py",
        "verify_upstream_health_gate.py",
        "verify_paper_purpur_compat.py",
        "verify_core_correctness.py",
        "verify_github_release_updater.py",
        "verify_adventurers_curios.py",
        "verify_builtin_addon_imports.py",
        "verify_builtin_addon_guide_pages.py",
        "verify_resonance_beacon_effect_recovery.py",
        "verify_resonance_beacon_functionality.py",
        "verify_beacon_plus_area_preview.py",
        "verify_enchantment_restart_safety.py",
        "verify_compatibility_round2.py",
        "verify_plugin_metadata_modernization.py",
        "verify_no_bukkit_metadata.py",
        "verify_no_paper_materialtags.py",
        "verify_deprecation_suppressions.py",
        "verify_legacy_bukkit_shims.py",
        "verify_supported_platform_floor.py",
        "test_summarize_deprecations.py",
        "test_verify_runtime_configuration.py",
        "test_jeg_bundle_floor.py",
        "test_verify_addon_bytecode.py",
        "test_proxy_identity_capture.py",
        "test_download_candidate_bundle.py",
        "test_canonical_core_build_dependency.py",
        "verify_chatcolor_compatibility.py",
        "verify_curios_adventure_formatting.py",
        "verify_presentation_api_modernization.py",
        "verify_no_deprecated_itemmeta_setters.py",
        "verify_custom_name_modernization.py",
        "verify_adventure_message_modernization.py",
        "verify_title_api_modernization.py",
        "verify_compatibility_foundation.py",
        "check_dependency_boundaries.py",
        "verify_phase1k_release_readiness.py",
        "verify_core_platform_phase1l.py",
        "verify_phase1l_release_artifact.py",
        "verify_core_platform_phase1l_part3.py",
        "verify_core_platform_phase1l_part4.py",
    )
    for script_name in scripts:
        script = root / "scripts" / script_name
        result = run_script(script, root)
        if result != 0:
            return result

    print("\nAll Slimefun Legacy verification checks passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
