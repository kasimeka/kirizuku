return {
  id = "shell",
  name = "Shell",
  version = "1.4.1",
  repo = "kasimeka/kirizuku-extensions",
  description = "Interactive Shizuku shell with history, bookmarks, library, and autocomplete",
  translations = {
    ["zh-Hans"] = {
      name = "Shell",
      description = "交互式 Shizuku shell，支持历史记录、书签、命令库和自动补全",
    },
  },
  icon = "outlined.terminal",
  api = 4,
  min_sdk = 24,
  entry = "init.lua",
  app = {
    name = "Shell",
    icon = "outlined.terminal",
    launcher = true,
  },
  capabilities = {
    "app",
    "apps.read",
    "clipboard.read",
    "prefs",
    "shell",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
