return {
  id = "appops",
  name = "App ops",
  version = "1.3.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Inspect and change per-app and per-permission operation modes",
  translations = {
    ["zh-Hans"] = {
      name = "应用操作",
      description = "按应用和按权限查看并更改操作模式",
    },
  },
  icon = "outlined.admin_panel_settings",
  api = 5,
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
