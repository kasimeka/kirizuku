# Kirizuku Lua Extension API

Kirizuku replaces legacy ADB shell modules with sandboxed **Lua 5.4.9** extensions powered by the standalone `:extensions` library module. All 20 built-in Toolbox tools run on this API, and users can install custom `.zip` / `.lua` extensions from the **Extensions** tab (or discover them from GitHub repos tagged `kirizuku-extensions`).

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
  min_sdk = 24,
  entry = "init.lua",
  has_ui = true,
  capabilities = { "power.actions" },
  hooks = {
    on_server_start = false,
  },
}
```

### Headless Server-Start Modules

To replace ADB module boot/server-start scripts without adding a Toolbox screen, set `has_ui = false` and `hooks = { on_server_start = true }`, then return an `on_server_start(info)` function from `init.lua`. `info` provides `{ uid, sdk }`.

## Runtime, Sandbox & Permissions

- **Lua 5.4.9** pure ISO C core with custom allocator memory caps (256 KB manifest, 8 MiB UI, 2 MiB headless) and instruction count hooks (`lua_sethook`).
- Binary bytecode chunks (`\x1b...`) are rejected.
- `io`, `os`, `package`, `debug`, `load`, `loadfile`, `dofile`, and `collectgarbage` are removed.
- Privileged operations are strictly capability-gated: an extension may only call slices declared in `manifest.lua`. Raw shell access is isolated behind the high-risk `shell` capability.
- **Runtime Shizuku-style permission prompts:** Sensitive actions (`RiskLevel.ELEVATED` / `RiskLevel.HIGH`) gated by `CapabilityProvider.requiresRuntimeGrant(method)` prompt the user on first use (**Allow forever**, **Allow for 5 minutes**, **Allow once**, or **Deny**). In the extension manager, each permission toggle maps **On = Always allow** and **Off = Ask every time** (there is no permanent deny state).
- **Complete unload on disable:** Toggling an extension off on the Toolbox page closes its active session, stops associated background services, and serves cached manifest metadata without loading any Lua code into a VM.

## UI & State Model (`init` / `update` / `view`)

Extensions return pure declarative tables built with `kiri.ui.*` and mapped directly to Kirizuku's native Jetpack Compose Material 3 Expressive components (including Watch/TV adaptations, AMOLED borders, and enforced tooltips).

Asynchronous host calls (and all permission-gated calls) use `kiri.spawn` + `kiri.await(slice, method, args)` so the UI thread never blocks and runtime permission prompts can suspend cleanly:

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

## Publishing & Discovery

> **Built-in list search:** Do **not** add an inline `ui.search_field` inside app-list or searchable screen bodies. Pass `search_id`, `search_query`, and `search_hint` to `ui.top_bar` instead — the host renders the built-in top-bar search button and expandable search field automatically on phones and watches. Reserve `ui.search_field` for sheets or embedded pickers that do not have a `top_bar`.

Tag your GitHub repository with **`kirizuku-extensions`** (or `kiri-extensions`) so it appears automatically in **Manage extensions -> Discover extensions**.

- **Single-module repo:** Place `manifest.lua` and `init.lua` at the repository root and attach a `.zip` or `.lua` release asset to the latest GitHub release.
- **Multi-module repo:** Place each module in `extensions/<id>/` and add a root `index.json` listing all modules (see [`kasimeka/kirizuku-extensions`](https://github.com/kasimeka/kirizuku-extensions)):

```json
{
  "modules": [
    {
      "id": "my_tool",
      "name": "My Tool",
      "version": "1.0.0",
      "description": "Short summary shown in Discover.",
      "asset": "my_tool.zip",
      "default_installed": true
    }
  ]
}
```

Extensions update independently of Kirizuku itself via **Manage extensions -> Check for updates**, which fetches each repository's latest GitHub release and displays its release notes as the changelog.

## Embedding `:extensions`

See [`extensions/README.md`](../extensions/README.md) for embedding the standalone `:extensions` Android library module in another Shizuku manager app.

## Checking Your Extension Locally

Type stubs live in `docs/lua-api/kiri.lua`:

```sh
stylua --check extensions/src/main/assets/extensions manager/src/main/assets/extensions docs/lua-api/kiri.lua
selene extensions/src/main/assets/extensions manager/src/main/assets/extensions
lua-language-server --check . --checklevel=Warning
```
