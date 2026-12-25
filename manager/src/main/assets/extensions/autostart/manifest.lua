return {
  id = "autostart",
  name = "Block autostart",
  version = "1.0.0",
  description = "Deny RUN_ANY_IN_BACKGROUND for selected apps",
  icon = "outlined.restart_alt",
  api = 1,
  entry = "init.lua",
  capabilities = { "appops", "apps.read", "pins", "prefs", "switch" },
  hooks = {
    is_active = true,
    switch_is_on = true,
    switch_apply = true,
  },
}
