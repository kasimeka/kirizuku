return {
  id = "autostart",
  name = "Block autostart",
  version = "1.4.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Deny RUN_ANY_IN_BACKGROUND for selected apps",
  translations = {
    ["zh-Hans"] = {
      name = "禁止自启动",
      description = "对所选应用拒绝 RUN_ANY_IN_BACKGROUND",
    },
  },
  icon = "outlined.restart_alt",
  api = 6,
  default_installed = false,
  entry = "init.lua",
  capabilities = { "appops", "apps.read", "pins", "prefs", "switch" },
  hooks = {
    is_active = true,
    switch_is_on = true,
    switch_apply = true,
  },
}
