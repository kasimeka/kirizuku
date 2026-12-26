return {
  id = "deviceinfo",
  name = "Device info",
  version = "1.2.0",
  description = "Battery, health, history charts, thermal zones, CPU, and Shizuku diagnostics",
  translations = {
    ["zh-Hans"] = {
      name = "设备信息",
      description = "电池、健康状态、历史图表、温度区域、CPU 和 Shizuku 诊断",
    },
  },
  icon = "outlined.phone_android",
  api = 3,
  entry = "init.lua",
  capabilities = { "device.info" },
}
