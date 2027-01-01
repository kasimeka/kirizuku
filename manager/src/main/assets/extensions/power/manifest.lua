---@type KiriManifest
return {
  id = "power",
  name = "Power",
  version = "1.4.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Reboot, recovery, bootloader, shut down, or turn off the screen. With root, also soft reboot and System UI",
  translations = {
    ["zh-Hans"] = {
      name = "电源",
      description = "重启、进入 Recovery 或 Bootloader、关机或关闭屏幕；以 root 运行时还可软重启和重启系统界面",
    },
  },
  icon = "outlined.power_settings_new",
  api = 6,
  capabilities = { "power.actions" },
}
