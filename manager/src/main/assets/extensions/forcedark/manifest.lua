return {
  id = "forcedark",
  name = "Force dark mode",
  version = "1.0.0",
  description = "Hold HWUI force dark switches while selected apps are in front",
  icon = "outlined.dark_mode",
  api = 1,
  entry = "init.lua",
  capabilities = { "forcedark", "apps.read", "prefs", "switch" },
  hooks = {
    is_active = true,
    switch_is_on = true,
    switch_apply = true,
  },
}
