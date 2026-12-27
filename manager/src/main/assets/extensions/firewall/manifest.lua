---@type KiriManifest
return {
  id = "firewall",
  name = "Firewall",
  version = "1.2.2",
  repo = "kasimeka/kirizuku-extensions",
  description = "Block mobile data or all network access per app and user",
  translations = {
    ["zh-Hans"] = {
      name = "防火墙",
      description = "按应用和用户阻止移动数据或所有网络访问",
    },
  },
  icon = "outlined.shield",
  api = 4,
  capabilities = { "apps.read", "firewall", "pins", "prefs", "switch" },
  hooks = {
    is_supported = true,
    is_active = true,
    switch = true,
  },
}
