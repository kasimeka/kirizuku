---@type KiriManifest
return {
  id = "firewall",
  name = "Firewall",
  version = "1.1.3",
  description = "Block mobile data or all network access per app and user",
  icon = "outlined.shield",
  api = 1,
  capabilities = { "apps.read", "firewall", "pins", "prefs", "switch" },
  hooks = {
    is_supported = true,
    is_active = true,
    switch = true,
  },
}
