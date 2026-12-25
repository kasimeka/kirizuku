return {
  id = "log",
  name = "Log",
  version = "1.0.0",
  description = "View app logs, stream live logcat capture, and share saved sessions",
  icon = "outlined.receipt_long",
  api = 1,
  min_sdk = 24,
  entry = "init.lua",
  capabilities = {
    "logcat",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
