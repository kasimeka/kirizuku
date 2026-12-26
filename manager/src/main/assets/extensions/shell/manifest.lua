return {
  id = "shell",
  name = "Shell",
  version = "1.0.0",
  description = "Interactive Shizuku shell with history, bookmarks, library, and autocomplete",
  icon = "outlined.terminal",
  api = 1,
  min_sdk = 24,
  entry = "init.lua",
  capabilities = {
    "apps.read",
    "prefs",
    "shell",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
