return {
  id = "accessibility",
  name = "Accessibility",
  version = "1.3.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Toggle accessibility services and keep locked ones enabled",
  translations = {
    ["zh-Hans"] = {
      name = "无障碍",
      description = "开关无障碍服务，并让锁定的服务保持启用",
    },
  },
  icon = "outlined.accessibility_new",
  api = 5,
  entry = "init.lua",
  capabilities = { "accessibility.any_read", "accessibility.any_write" },
  hooks = {
    is_active = true,
  },
}
