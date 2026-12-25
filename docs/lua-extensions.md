# Kirizuku Lua Extension API

Kirizuku replaces legacy ADB shell modules with sandboxed **Lua 5.4.9** extensions. Every built-in Toolbox tool is migrating onto this API, and users can install custom `.kiriext` / `.zip` / `.lua` extensions from the **Toolbox** tab.

## Extension Layout

```
my-extension/
  manifest.lua   -- Zero-capability static metadata & declared permissions
  init.lua       -- Returns a KiriExtension table { init, update, view, ... }
```

A single-file `.lua` extension is also accepted if it defines a minimal table or pairs with a `manifest.lua`.

## Manifest (`manifest.lua`)

Evaluated in an isolated 256 KB / 50k-instruction VM with **no host capabilities**:

```lua
return {
  id = "my_tool",
  name = "My Tool",
  version = "1.0.0",
  description = "Short summary shown in Toolbox and extension management.",
  icon = "outlined.extension",
  api = 1,
  capabilities = { "power.actions" },
}
```

## Runtime & Sandbox

- **Lua 5.4.9** pure ISO C core with custom allocator memory caps (256 KB manifest, 8 MiB UI, 2 MiB headless) and instruction count hooks (`lua_sethook`).
- Binary bytecode chunks (`\x1b...`) are rejected.
- `io`, `os`, `package`, `debug`, `load`, `loadfile`, `dofile`, and `collectgarbage` are removed.
- Privileged operations are strictly capability-gated: an extension may only call slices declared in `manifest.lua` and approved at install time. Raw shell access is isolated behind the high-risk `shell` capability.

## UI & State Model (`init` / `update` / `view`)

Extensions return pure declarative tables built with `kiri.ui.*` and mapped directly to Kirizuku's native Jetpack Compose Material 3 Expressive components (including Watch/TV adaptations, AMOLED borders, and enforced tooltips).

Asynchronous host calls use `kiri.spawn` + `kiri.await(slice, method, args)` so the UI thread never blocks:

```lua
local ui = kiri.ui

return {
  init = function()
    return { status = kiri.shizuku_status() }
  end,

  update = function(state, event)
    if event.type == "resume" then
      state.status = kiri.shizuku_status()
    elseif event.type == "click" and event.id == "screen_off" then
      kiri.spawn(function()
        kiri.await("power.actions", "screen_off", {})
      end)
    end
    return state
  end,

  view = function(state)
    return ui.screen({
      top_bar = ui.top_bar({ title = "My Tool", back = true }),
      body = ui.list({
        items = {
          ui.segmented_card({
            child = ui.list_item({
              id = "screen_off",
              headline = "Turn screen off",
              enabled = state.status.running,
            }),
          }),
        },
      }),
    })
  end,
}
```

## Checking Your Extension Locally

Type stubs live in `docs/lua-api/kiri.lua`:

```sh
lua-language-server --check .
stylua --check .
selene manager/src/main/assets/extensions
```
