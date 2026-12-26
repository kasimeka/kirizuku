return {
  id = "files",
  name = "Files",
  version = "2.1.0",
  description = "MaterialFiles-class file manager backed by Shizuku syscalls",
  icon = "outlined.folder_open",
  api = 2,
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
