return {
  id = "files",
  name = "Files",
  version = "2.0.3",
  description = "MaterialFiles-class file manager backed by Shizuku syscalls",
  icon = "outlined.folder_open",
  api = 1,
  min_sdk = 24,
  entry = "init.lua",
  capabilities = {
    "files.read",
    "files.write",
    "prefs",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
