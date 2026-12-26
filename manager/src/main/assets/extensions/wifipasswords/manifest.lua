return {
  id = "wifipasswords",
  name = "Wi-Fi passwords",
  version = "1.1.0",
  description = "View saved Wi-Fi passwords, connect, forget, and back up/restore networks",
  translations = {
    ["zh-Hans"] = {
      name = "Wi-Fi 密码",
      description = "查看已保存的 Wi-Fi 密码、连接、忘记，以及备份/恢复网络",
    },
  },
  icon = "outlined.wifi",
  api = 3,
  entry = "init.lua",
  capabilities = { "wifi" },
}
