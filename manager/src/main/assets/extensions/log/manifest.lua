return {
  id = "log",
  name = "Log",
  version = "1.2.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "View app logs, stream live logcat capture, and share saved sessions",
  translations = {
    ["zh-Hans"] = {
      name = "日志",
      description = "查看应用日志、实时捕获 logcat，并分享已保存的会话",
    },
  },
  icon = "outlined.receipt_long",
  api = 5,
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
