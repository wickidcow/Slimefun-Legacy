# Release candidate validation

Paper 26.3 build 273, JDK 25, QuickShop-Hikari 6.3.0.5, local H2 and Slimefun Legacy 4.1.84-hotfix.1. Isolated test server with 57 shops in four chunks. No live player or Vault economy in this test.

- Stopped a scan and confirmed the interrupted scan was rejected as write authorization.
- Confirmed the retired server-specific finish command printed usage without performing a repair.
- Scanned 48 standard candidates, four text review candidates, three already-current shops and two with extra state.
- Applied one selected shop, rejected a repeated stale proposal and restored that shop.
- Applied 48 standard changes including 11 runes. Rejected a protected ID in the reviewed command. Applied four explicitly selected text changes.
- Stopped Paper, restarted it and verified 48/48 standard and 4/4 reviewed records with no deferrals.
- Repeated the scan and found 55 current shops, no standard candidates and two protected shops.
- Undid the four reviewed changes and 48 standard changes. Each command reported zero deferrals.

For a deployment rehearsal, repeat the README procedure on an isolated server copy. Also check both transaction directions with a non-owner, compare balances and quantities before and after, test same-material different-ID stock and compare purchased items with fresh crafting results. Connected trades, additional economy providers, MySQL, other server builds, interrupted database writes and all possible addon combinations remain unqualified.
