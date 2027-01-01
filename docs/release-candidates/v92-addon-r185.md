# Addon bundle r185

[InfinityExpansion2 2.0.28](https://github.com/wickidcow/SF_InfinityExpansion2/releases/tag/v2.0.28) is the only addon changed from [r184](v92-addon-r184.md). Networks stays at 1.0.78.

## Storage Unit signs

To display the item type and total, set `storage.enable-signs` to `true` in `plugins/InfinityExpansion2/config.yml` and restart. Displays are off by default. Place a sign on top of the unit or against its side. Leave the front blank or put `[IE2]` alone on the first line. Custom labels, waxed signs, plugin-managed signs and the back of the sign are preserved. The total includes matching output, even the first item, and excludes queued input.

Mining a unit breaks its attached signs through normal player break events, even with displays off. Tool wear, protection and drop rules apply. If protection blocks a sign break, the unit stays in place. Collect any signs already dropped before retrying.

Stop the server and back up worlds and plugin data before replacing the old IE2 JAR with `SF_InfinityExpansion2.0.28.jar`. Restart with only one copy of IE2. Storage balances, tier limits and Void Excess settings carry over without a migration or Doctor command.
