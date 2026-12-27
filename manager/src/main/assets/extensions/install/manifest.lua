return {
  id = "install",
  name = "Install",
  version = "1.4.1",
  repo = "kasimeka/kirizuku-extensions",
  description = "Inspect and install APK and split APK bundles with custom pm options",
  translations = {
    ["zh-Hans"] = {
      name = "安装",
      description = "使用自定义 pm 选项查看并安装 APK 和拆分 APK 包",
    },
  },
  icon = "outlined.android",
  api = 4,
  min_sdk = 24,
  entry = "init.lua",
  app = {
    name = "Installer",
    icon = "outlined.android",
    launcher = true,
    opens = {
      {
        label = "Installer",
        actions = { "view", "share", "install" },
        mime_types = { "application/vnd.android.package-archive", "application/octet-stream" },
        extensions = { "apk", "apks", "apkm", "xapk" },
      },
    },
  },
  capabilities = {
    "app",
    "installer",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
