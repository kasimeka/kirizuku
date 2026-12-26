return {
  id = "install",
  name = "Install",
  version = "1.1.1",
  description = "Inspect and install APK and split APK bundles with custom pm options",
  icon = "outlined.android",
  api = 1,
  min_sdk = 24,
  entry = "init.lua",
  capabilities = {
    "installer",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
