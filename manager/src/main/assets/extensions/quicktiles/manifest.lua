---@type KiriManifest
return {
  id = "quicktiles",
  name = "Quick tiles",
  version = "1.3.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Choose which kiri Quick Settings tiles appear in the system picker",
  translations = {
    ["zh-Hans"] = {
      name = "快捷磁贴",
      description = "选择哪些 kiri 快捷设置磁贴显示在系统选择器中",
    },
  },
  icon = "outlined.tune",
  api = 6,
  capabilities = { "quicktiles" },
}
