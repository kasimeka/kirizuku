return {
  id = "ringerlock",
  name = "Sound lock",
  version = "1.3.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Keep ringer mode unchanged while locked (Android 15+)",
  translations = {
    ["zh-Hans"] = {
      name = "声音锁",
      description = "锁定时保持铃声模式不变（Android 15+）",
    },
  },
  icon = "outlined.lock",
  api = 6,
  min_sdk = 35,
  entry = "init.lua",
  capabilities = { "ringer" },
  hooks = {
    is_supported = true,
    is_active = true,
  },
}
