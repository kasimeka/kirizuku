return {
  id = "files",
  name = "Files",
  version = "1.0.0",
  description = "Browse, preview, archive, and manage files with Shizuku shell access",
  icon = "outlined.folder_open",
  api = 1,
  min_sdk = 24,
  entry = "init.lua",
  capabilities = {
    "files",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
