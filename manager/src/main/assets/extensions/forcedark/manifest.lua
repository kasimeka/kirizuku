return {
  id = "forcedark",
  name = "Force dark mode",
  version = "1.2.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Hold HWUI force dark switches while selected apps are in front",
  translations = {
    ["zh-Hans"] = {
      name = "强制深色模式",
      description = "所选应用在前台时保持开启 HWUI 强制深色开关",
    },
  },
  icon = "outlined.dark_mode",
  api = 5,
  entry = "init.lua",
  capabilities = { "forcedark", "apps.read", "prefs", "switch" },
  hooks = {
    is_active = true,
    switch_is_on = true,
    switch_apply = true,
  },
}
