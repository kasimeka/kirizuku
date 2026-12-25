return {
  id = "accessibility",
  name = "Accessibility",
  version = "1.0.0",
  description = "Toggle accessibility services and keep locked ones enabled",
  icon = "outlined.accessibility_new",
  api = 1,
  entry = "init.lua",
  capabilities = { "accessibility" },
  hooks = {
    is_active = true,
  },
}
