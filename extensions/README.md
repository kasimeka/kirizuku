# `:extensions` — Sandboxed Lua 5.4.9 Extension Runtime

Standalone Android library module with **zero dependency on `:manager`**, Compose, or Material. Any Shizuku manager implementation can embed it to load, sandbox, permission-gate, and execute Lua extensions.

## Embedding in a Host App

1. Add `implementation project(":extensions")` (and ship `libkirilua.so` from the shared Rust workspace, or override its path for host JVM unit tests with `-Pkirilua.rustDir=/path/to/rust`).
2. Implement `CapabilityProvider` for each privileged slice you expose and register them in a `CapabilityRegistry`. Custom capabilities beyond the pre-registered built-ins can be added with `Capability.register(...)`.
3. Create an `ExtensionStore(context, logger)` to discover built-in (`assets/extensions/<id>/`) and user-installed (`<filesDir>/extensions/<id>/`) extensions. Disabled modules serve metadata from cache without loading Lua or creating a VM.
4. Create an `ExtensionPermissions(context)` instance to persist per-module grants (`Permanent`, `Timed`, `Once`, `Denied`). Sensitive capabilities (`RiskLevel.ELEVATED` / `RiskLevel.HIGH`) are gated by `CapabilityProvider.requiresRuntimeGrant(method)`.
5. Run interactive extensions with `ExtensionSession(...)` and collect `StateFlow<UiScreenState>` (render `UiScreenNode` with your own UI layer), `pickerRequest`, `permissionRequest`, and `navRequest`.
6. Run headless hooks (`is_supported`, `is_active`, `switch_is_on`, `switch_apply`, `on_server_start`) with `ExtensionHeadlessRunner`.
7. Optionally inject an `ExtensionLogger` callback to forward `INSTALLED`, `REMOVED`, `LOAD_FAILED`, `RUNTIME_ERROR`, and `BUDGET_EXCEEDED` events into your app's telemetry.

## Writing an Extension

Each extension lives in a directory containing `manifest.lua` and `init.lua`:

```lua
---@type KiriManifest
return {
  id = "hello",
  name = "Hello",
  version = "1.0.0",
  description = "Example extension",
  icon = "outlined.widgets",
  api = 1,
  min_sdk = 24,
  entry = "init.lua",
  has_ui = true,
  capabilities = { "prefs" },
  hooks = {
    on_server_start = true,
  },
}
```

Set `has_ui = false` with `hooks.on_server_start = true` for headless server-start modules (replacing ADB module boot scripts).

Typecheck and lint against `docs/lua-api/kiri.lua`:

```sh
stylua --check .
selene .
lua-language-server --check . --checklevel=Warning
```
