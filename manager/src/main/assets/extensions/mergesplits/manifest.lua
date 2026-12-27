return {
  id = "mergesplits",
  name = "Merge split APK",
  version = "1.2.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Combine APKS, APKM, or XAPK bundles into one signed APK",
  translations = {
    ["zh-Hans"] = {
      name = "合并拆分 APK",
      description = "将 APKS、APKM 或 XAPK 包合并为一个已签名的 APK",
    },
  },
  icon = "outlined.folder_zip",
  api = 5,
  entry = "init.lua",
  capabilities = { "mergesplits" },
}
