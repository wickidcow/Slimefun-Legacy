# Private QuickShop census (v84 acceptance aid)

Use only a stopped-clone before-image and an isolated Paper 26.3 clone with its actual QuickShop storage and economy provider. Confirm the corrupt-record deletion setting and isolation before startup. Never use production connection settings. This tool does not connect to QuickShop, a database, or Minecraft; it compares already collected read-only snapshots.

Collect the stable persisted shop IDs independently from the actual provider's documented read-only export or reviewed bounded query. Collect registered IDs from the pinned QuickShop API and loaded IDs without loading any chunks. The registered map alone is not the persisted denominator. Capture all three during one quiescent, coherent window, otherwise mark coherence false. Never infer world/provider causes without evidence. Keep raw IDs, configuration and receipts private.

Input JSON schema (synthetic IDs only):

```json
{
  "persisted_ids": ["1", "2", "3"],
  "registered_ids": ["1", "2"],
  "loaded_ids": ["1"],
  "persisted_complete": true,
  "registered_complete": true,
  "loaded_complete": true,
  "coherent_capture": true,
  "unrepresented_reasons": {"3": "unavailable_world"}
}
```

Use exact string IDs, no duplicates; if a provider cannot supply a denominator use null and persisted_complete false. Mark any truncated or incomplete view false. Reasons may be unavailable_world, unavailable_provider, or unknown, and must be independently supported; omission means unknown. The script caps the input at 16 MiB and 200,000 IDs per view; exceeding either limit is a refusal, not a full census. Do not publish the input.

Run `python scripts/quickshop_census.py PRIVATE.json` and retain the aggregate report privately with the exact plugin, backend and capture provenance. Run the synthetic controls with `python -m unittest discover -s scripts -p test_quickshop_census.py`.

Only a coherent declared-complete capture permits the complete-snapshot label; the script does not authenticate the completeness declaration. Incomplete registered/loaded views report sample differences separately and suppress unregistered/unloaded status when not known. No successful result establishes migration, real trades, protected stock conservation, restart durability or authenticated persisted records. Those require independent evidence as described in v84-player-shop-migration.md. This tool has no write, repair, chunk-load, or provider-discovery capability.
