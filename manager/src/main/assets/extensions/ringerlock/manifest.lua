return {
  id = "ringerlock",
  name = "Sound lock",
  version = "1.0.0",
  description = "Keep ringer mode unchanged while locked (Android 15+)",
  icon = "outlined.lock",
  api = 1,
  min_sdk = 35,
  entry = "init.lua",
  capabilities = { "ringer" },
  hooks = {
    is_supported = true,
    is_active = true,
  },
}
