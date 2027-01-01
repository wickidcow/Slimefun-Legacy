# Addon bundle r184

[InfinityExpansion2 2.0.27](https://github.com/wickidcow/SF_InfinityExpansion2/releases/tag/v2.0.27) is the only addon changed from [r183](v91-addon-r183.md). Networks remains at 1.0.78.

Storage Units count the output stack from the first item. The menu and SlimeHUD show the total and the reserve separately. A full reserve plus an output stack can exceed the displayed reserve limit. Items waiting in the input slot are excluded. Cargo also checks incoming item metadata when only the output slot is occupied.

Back up worlds and plugin data with the server stopped. Replace the old IE2 JAR with `SF_InfinityExpansion2.0.27.jar` and restart. Existing balances, reserve limits and overflow settings are preserved. No conversion or Doctor command is needed. Leave **Void Excess** off to keep overflow items. Newly crafted empty units may stack separately from older units because their lore differs.
