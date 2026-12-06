# POI695 preserved-world structural audit

The actual [MagicExpansion + LiteXpansion negative](https://github.com/wickidcow/Slimefun-Legacy/actions/runs/47588491369/artifacts/15961664439) remains a genuine native shutdown failure. The independent read-only review of its archive confirmed the outer SHA256 `ed10dcbf729daf390b805c4c10d806093c9e861eaa9072e88ba7e175ad55271b`, inner SHA256 `3a085b4a44db237ff7d58f17ed1c1970082607246d0767202a3eb8ac52b30b4d`, all 201 inventoried file sizes/hashes, 55 readable region files, and 6,933 zlib-compressed chunk records. No overlapping/out-of-bounds sectors, invalid payload lengths, decompression failures, or non-compound root tags were observed in the separate local inspection. No POI region files were present. Those facts do **not** establish loss-free shutdown, complete NBT/POI semantics, or a safe restart.

The new permanent audit repeats bounded archive, inventory, region-sector, compression and root-tag checks without extracting or modifying files. It reads generation Status for saved overworld chunks identified by the preserved failure log. It rejects unsupported formats (rather than inferring corruption), mismatches, malformed allocation, and unsafe archives. A successful report explicitly retains the native failure. It is not a release gate, production patch, or authorization to merge diagnostics.

Run with the actual downloaded artifact and its recorded outer digest:

```sh
python3 scripts/diagnostics/poi695/verify_frozen_region_archive.py capture.zip --sha256 ed10dcbf729daf390b805c4c10d806093c9e861eaa9072e88ba7e175ad55271b
python3 -m unittest discover -s scripts/diagnostics/poi695 -p test_verify_frozen_region_archive.py -v
```

The saved-world restart comparison and a production/upstream fix remain open under #695. Preserve the original failure archive and strict native error checks.
