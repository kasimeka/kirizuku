return {
  id = "powerthermal",
  name = "Performance & throttling",
  version = "1.5.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Android/MIUI performance modes, CPU frequency caps, thermal telemetry, and sconfig",
  translations = {
    ["zh-Hans"] = {
      name = "性能与降频",
      description = "Android/MIUI 性能模式、CPU 频率上限、温度遥测和 sconfig",
    },
  },
  icon = "outlined.speed",
  api = 6,
  entry = "init.lua",
  capabilities = { "power.control", "power.thermal" },
}
