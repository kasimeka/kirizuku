---@type KiriManifest
return {
  id = "power",
  name = "Power",
  version = "1.2.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Reboot, recovery, bootloader, shut down, or turn off the screen",
  translations = {
    ["zh-Hans"] = {
      name = "电源",
      description = "重启、进入 Recovery 或 Bootloader、关机或关闭屏幕",
    },
  },
  icon = "outlined.power_settings_new",
  api = 5,
  capabilities = { "power.actions" },
}
