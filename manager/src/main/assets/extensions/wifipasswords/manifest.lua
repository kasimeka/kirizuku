return {
  id = "wifipasswords",
  name = "Wi-Fi passwords",
  version = "1.3.1",
  repo = "kasimeka/kirizuku-extensions",
  description = "View saved Wi-Fi passwords, connect, forget, and back up/restore networks",
  translations = {
    ["zh-Hans"] = {
      name = "Wi-Fi 密码",
      description = "查看已保存的 Wi-Fi 密码、连接、忘记，以及备份/恢复网络",
    },
  },
  icon = "outlined.wifi",
  api = 6,
  entry = "init.lua",
  capabilities = { "wifi" },
}
