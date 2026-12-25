return {
  id = "rotation",
  name = "Rotation",
  version = "1.0.0",
  description = "Per-app orientation override (Auto, Portrait, Landscape)",
  icon = "outlined.screen_rotation",
  api = 1,
  min_sdk = 36,
  entry = "init.lua",
  capabilities = { "rotation", "apps.read", "prefs" },
  hooks = {
    is_supported = true,
    is_active = true,
  },
}
