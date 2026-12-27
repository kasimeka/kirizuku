return {
  id = "activities",
  name = "Activities",
  version = "1.3.0",
  repo = "kasimeka/kirizuku-extensions",
  description = "Launch hidden activities, save favorites, and build or send intents",
  translations = {
    ["zh-Hans"] = {
      name = "Activity",
      description = "启动隐藏的 Activity、保存收藏，以及构建或发送 intent",
    },
  },
  icon = "outlined.widgets",
  api = 5,
  min_sdk = 24,
  entry = "init.lua",
  capabilities = {
    "activities",
  },
  hooks = {
    is_supported = false,
    is_active = false,
  },
}
