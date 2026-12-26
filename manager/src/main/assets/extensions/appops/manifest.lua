return {
  id = "appops",
  name = "App ops",
  version = "1.1.5",
  description = "Inspect and change per-app and per-permission operation modes",
  icon = "outlined.admin_panel_settings",
  api = 1,
  min_sdk = 24,
  entry = "init.lua",
  capabilities = {
    "apps.read",
    "appops",
    "pins",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
