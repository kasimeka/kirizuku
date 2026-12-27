---@type KiriManifest
return {
  id = "display",
  name = "Display",
  version = "1.2.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Override screen resolution, density, and refresh rate bounds",
  translations = {
    ["zh-Hans"] = {
      name = "显示",
      description = "覆盖屏幕分辨率、密度和刷新率上下限",
    },
  },
  icon = "outlined.aspect_ratio",
  api = 5,
  capabilities = { "display" },
}
