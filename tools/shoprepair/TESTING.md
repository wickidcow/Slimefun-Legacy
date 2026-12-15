# ShopRepair 0.2.0-rc2 validation

Isolated Paper 26.3 build 273, Java 25, QuickShop-Hikari 6.3.0.5, Slimefun Legacy 4.1.84-hotfix.1 and H2. The server had 57 shops in four chunks.

- Ran autofix without supplying a scan number. It updated 50 shops, including 11 rune shops and two historical text changes (Magnesium Dust and Cargo Manager). Three were already current. Two extra-state shops remained protected. Two unrecognized name/lore changes were left for review.
- Restarted and verified all 50 changes with zero deferrals.
- Appended a fake approval line for a protected shop to the local review.txt. The reviewed command still rejected it. The command printed for one eligible text change succeeded.
- Successfully undid that text change and all 50 automatic repairs. Ran scan and confirmed that it printed a standard apply command with the scan number and separate optional commands for the two unrecognized changes.
- Checked all 68 historical text transitions using the Java digest routine. This checks matching, not runtime compatibility of every addon.

Rehearse with a copy of your server. Check both trade directions with a non-owner, balances and item counts, and compare purchases with fresh crafting results. Connected economy transactions, MySQL, other server builds and third-party inventory automation remain unqualified.
