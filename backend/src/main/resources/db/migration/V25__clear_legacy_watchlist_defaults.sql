-- Legacy automatic entries came from the built-in banking group.
UPDATE market_watchlist_entry
SET auto_managed = false, enabled = false
WHERE auto_managed = true;
