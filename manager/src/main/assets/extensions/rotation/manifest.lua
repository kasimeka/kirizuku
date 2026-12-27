return {
  id = "rotation",
  name = "Rotation",
  version = "1.1.2",
  repo = "kasimeka/kirizuku-extensions",
  description = "Per-app orientation override (Auto, Portrait, Landscape)",
  translations = {
    ["zh-Hans"] = {
      name = "旋转",
      description = "按应用覆盖屏幕方向（自动、竖屏、横屏）",
    },
  },
  icon = "outlined.screen_rotation",
  api = 4,
  min_sdk = 36,
  entry = "init.lua",
  capabilities = { "rotation", "apps.read", "prefs" },
  hooks = {
    is_supported = true,
    is_active = true,
  },
}
