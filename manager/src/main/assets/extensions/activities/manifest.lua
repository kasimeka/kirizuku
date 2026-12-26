return {
  id = "activities",
  name = "Activities",
  version = "1.1.1",
  description = "Launch hidden activities, save favorites, and build or send intents",
  icon = "outlined.widgets",
  api = 1,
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
