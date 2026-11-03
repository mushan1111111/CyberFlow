-- Special-channel uploads supply orders only. Keep the legacy column empty for
-- compatibility; never delete or modify the existing sites in site_info.
UPDATE special_channel_orders SET domain = '' WHERE domain <> '';
