# kirizuku Lua Extension API

kirizuku replaces legacy ADB shell modules with sandboxed **Lua 5.4.9** extensions powered by the standalone `:extensions` library module. All 20 built-in Toolbox tools run on this API, and users can install custom extensions from the **Extensions** tab (or discover them from GitHub repos tagged `kirizuku-extensions`).

## Extension Layout

```
my-extension/
  manifest.lua   -- Zero-capability static metadata & declared permissions
  init.lua       -- Returns a KiriExtension table { init, update, view, ... }
```

A package is these files in a `.zip`. A single-file `.lua` extension is also accepted if it defines a minimal table or pairs with a `manifest.lua`.

## Manifest (`manifest.lua`)

Evaluated in an isolated 256 KB / 50k-instruction VM with **no host capabilities**:

```lua
return {
  id = "my_tool",
  name = "My Tool",
  version = "1.0.0",
  repo = "you/my-tool",
  description = "Short summary shown in Toolbox and extension management.",
  translations = {
    ["zh-Hans"] = { name = "我的工具", description = "在工具箱和扩展管理中显示的简介。" },
  },
  icon = "outlined.extension",
  api = 6,
  min_sdk = 24,
  entry = "init.lua",
  has_ui = true,
  capabilities = { "power.actions" },
  hooks = {
    on_app_changed = false,
  },
}
```

`name` cannot be kirizuku's own, in any spelling: `kirizuku` is refused, `kirizuku Notes` is not. `name` and `description` count as English; `translations` has them in other languages, and [`kiri.strings`](#texts-and-translations) the texts of the screens.

`introduction` is for an extension that comes with kirizuku: up to 8 short lines on what it does. Such an extension is off until the user turns it on, and after the update that brings it kirizuku shows those lines once. Its screens can be looked at before that; nothing else of it runs. An extension that the user installed is on at once, and its `introduction` is not used.

`repo` is the GitHub repository that updates come from, as `owner/name`, however the extension was installed. Without it the extension gets no updates.

`api` is the extension API the extension is written for. kirizuku 2.7.0 runs `api = 6` and refuses any other.

### An App of Its Own

An extension can have its own icon among the user's apps and its own entries in Android's "open with" list:

```lua
capabilities = { "app" },
app = {
  name = "Notes",
  icon = "outlined.description",
  launcher = true,
  opens = {
    {
      label = "Notes",
      actions = { "view", "share" },
      mime_types = { "text/plain", "application/octet-stream" },
      extensions = { "txt" },
    },
  },
},
```

Android reads both from installed apps only, so kirizuku builds a small one with nothing but that in it, and passes on what it is opened with. The user chooses the icon and the "open with" entries each by itself: when they install the extension, and later with its switches in Manage extensions. `kiri.app.add()` asks for all that `app` describes. Removing the extension removes it.

- The icon is a Material icon on the user's system colour (Android 12+), and follows themed icons.
- `name` and every `label` are shown with "kiri " before them: the user reads "kiri Notes" in both places. They have at most 30 characters and cannot be kirizuku's own name.
- `launcher = false` is for an extension that only opens files.
- `*/*` and `application/octet-stream` match files of any kind, so `extensions` decides for those.
- `kiri.app.opened()` answers once with the files the extension was opened with. Their `uri`s count as picked by the user.

### Following the Server

An extension can run when Shizuku's server starts, stops or crashes, also without a Toolbox screen (`has_ui = false`):

```lua
capabilities = { "server.events" },
hooks = { on_server_changed = { "started", "stopping" } },
```

`init.lua` then returns `on_server_changed(change)`, which runs for the events in the list:

| `kiri.server.event` | When |
| --- | --- |
| `starting` | A start began. |
| `started` | The server runs. |
| `start_failed` | A start came to nothing. |
| `stopping` | The server is about to stop, and still works. |
| `stopped` | It is gone, as asked. |
| `crashed` | It is gone, and nobody asked. |

- `change` has `event`, `state`, `previous`, `can_use_shizuku`, `by_user` and `will_restart`, and while the server works its `uid` and `sdk`.
- `stopping` is the place to clean up: kirizuku waits up to 3 seconds in all for the extensions that listen for it. A crash cannot wait.
- Each extension hears its events in order. What it missed while kirizuku was not running is not repeated: it gets one event for how things are now, if that is news to it.
- An extension that is installed or turned on while the server runs gets `started`.

## Runtime, Sandbox & Permissions

- **Lua 5.4.9** pure ISO C core with custom allocator memory caps (256 KB manifest, 8 MiB UI, 2 MiB headless) and instruction count hooks (`lua_sethook`).
- Binary bytecode chunks (`\x1b...`) are rejected.
- `io`, `os`, `package`, `debug`, `load`, `loadfile`, `dofile`, and `collectgarbage` are removed.
- Privileged operations are strictly capability-gated: an extension may only call the functions of capabilities that its `manifest.lua` declares. Raw shell access is isolated behind the high-risk `shell` capability.
- **Runtime Shizuku-style permission prompts:** Functions marked "asks" in [the table](#namespaces) prompt the user on first use (**Allow forever**, **Allow for 5 minutes**, **Allow once**, or **Deny**). In the extension manager, each permission toggle maps **On = Always allow** and **Off = Ask every time** (there is no permanent deny state).
- **Root is asked for on its own:** When Shizuku runs as root, an extension that was allowed over ADB asks again, and the prompt says so. Allowing it as root allows it over ADB too. `power.restart_system_ui` and the reboot mode `soft` need root and fail with `unavailable` without it.
- **Complete unload on disable:** Toggling an extension off on the Toolbox page closes its active session, stops associated background services, and serves cached manifest metadata without loading any Lua code into a VM.

## UI & State Model (`init` / `update` / `view`)

Extensions return pure declarative tables built with `kiri.ui.*` and mapped directly to kirizuku's native Jetpack Compose Material 3 Expressive components (including Watch/TV adaptations, AMOLED borders, and enforced tooltips).

Call the phone inside `kiri.spawn`: the screen stays responsive meanwhile, and only there can the user be asked for a permission. Outside of it a call that has to wait is an error; only `kiri.prefs`, `kiri.pins`, `kiri.app.opened` and the functions of `kiri` that answer at once work there:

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
        local done = kiri.power.screen_off()
        if not done.ok then
          kiri.toast(done.error.message)
        end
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

### Work and rest

The app keeps an extension from using up the battery, whatever its code does:

- **The user comes first.** A tap is answered at once. What the user does while the extension is busy comes in together and is drawn once.
- **Tasks get a share.** After one second of processor time, tasks and the drawing they cause get a tenth of the time. After 256 calls to `kiri`, they get 20 a second; while the screen is not shown, 2 a second after 64. What is over waits its turn, and the log says so once.
- **`kiri.commit` does not draw by itself.** All that tasks commit in the meantime is drawn together, and nothing while the screen is not shown.
- **`kiri.latest(name, fn)`** is `kiri.spawn` for what a newer request makes useless. It ends the older task of that name, so that no late answer overwrites a newer one.
- **There is no way to sleep.** `kiri.follow` waits for a change instead.
- **At most 64 tasks** are under way at once.
- **An element holds at most 256 others.** Those after them are left out, with a note in the log. `ui.rows` shows any number.
- **Hooks get a share too:** a tenth of the time after one second, so that one which triggers itself ends up waiting. Each run and each call to `kiri` takes a little of it, as the app and the phone work for them too.
- **One call works for at most a second.** Then it ends with an error, which `pcall` cannot stop. Functions of Lua itself count by how much they go through, such as `table.concat` on a long list.

### Back

`bottom_bar = ui.bottom_bar({ buttons = { ... } })` on a screen keeps its main actions in reach below what scrolls, up to three `ui.button`s side by side; a `child` stands above them, such as a `ui.progress`.

The host decides what Back does, in one place for every extension: it closes what lies in front (a dialog, sheet, drawer, create menu, selection or search), then sends a click on the top bar's `back_id`, and leaves the extension only when there is none. Whenever a screen is a step inside your extension, give it a `back_id` and go back one step on that click; leave it out on the first screen. A screen with a drawer can show its button instead of Back with `navigation = "drawer"`; Back then stays with the system.

### Long lists

`ui.list` makes all of its rows each time the screen is drawn, and takes at most 256. Use `ui.rows` for anything that can grow. It makes only the rows near the screen, and asks for others as the user scrolls:

```lua
body = ui.rows({
  id = "apps",
  head = { ui.note({ text = "Tap an app" }) },
  count = #state.apps,
  row = function(index)
    local app = state.apps[index]
    return ui.app_row({ id = "app:" .. index, package_name = app.package_name, label = app.label })
  end,
})
```

When the rows themselves have to be asked for, as with the pages of a folder, use `ui.paged_list`. The extension keeps one window of at most 256 rows, and is sent an event when the user scrolls towards others.

```lua
body = ui.paged_list({ id = state.path, total = state.total, offset = state.offset, items = rows })

-- in update:
if event.type == "window" then
  load_rows(event.offset, event.limit) -- with kiri.latest, then commit the new offset, total and rows
end
```

### Lists of apps

`ui.app_list` is every app of every user, with kirizuku's own filter, sorting, search and pins. The extension gives only what it knows, which is the state of the apps that differ from the rest, and hears only of the apps that the user touches. It needs no capability.

```lua
body = ui.app_list({
  id = "freeze",
  switch = true,
  states = { { id = "normal", label = "Not frozen" }, { id = "frozen", label = "Frozen" } },
  apps = { { package_name = "com.example.app", user_id = 0, state = "frozen", chips = { "Autostart off" } } },
  actions = { { id = "freeze", label = "Freeze" }, { id = "unfreeze", label = "Unfreeze" } },
})

-- in update:
if event.type == "app_switch" then
  set_frozen({ event.app }, event.state == "frozen")
elseif event.type == "app_action" then
  set_frozen(event.apps, event.action == "freeze")
end
```

- The first state is that of every app that `apps` does not name. Without `switch`, the state's label stands at the end of the row, and there can be up to 16.
- A long press picks several apps, across users, and `actions` stand in the top bar meanwhile. An action comes as one event with all of them. Pinned apps are left out.
- `chips` are up to 3 short texts for the user to read. No filter, search or event has them.
- With `uninstalled = true` the list also has apps that are gone for a user but still on the phone, hidden by the filter at first. An action with `uninstalled = true`, such as Restore, is for those.

### Texts and translations

`kiri.strings` looks a text up in the user's language. Keep the texts of each language in a table of their own:

```lua
-- strings/en.lua
return {
  empty = "There are no notes yet",
  saved = "Saved to {1}",
  selected = { one = "{1} note", other = "{1} notes" },
}

-- strings/zh_hans.lua
return {
  empty = "还没有笔记",
  saved = "已保存到 {1}",
  selected = { other = "{1} 条笔记" },
}

-- strings.lua
return kiri.strings("en", {
  en = require("strings.en"),
  ["zh-Hans"] = require("strings.zh_hans"),
})

-- init.lua
local t = require("strings")

t("empty")
t("saved", "/sdcard/Notes")
t("selected", 3) -- "3 notes"
```

- `kiri.time_text(at)` writes a time as the phone does: the time alone for today, with the date for any other day.
- The first of the user's languages that has the text wins, and otherwise the fallback, here `en`. A translation can therefore be incomplete.
- `zh-Hans` serves everyone who reads simplified Chinese; `zh-Hans-CN`, `zh-CN` and `zh` work too.
- `{1}`, `{2}` and so on stand for what follows the key.
- A text with plural forms takes a whole number first, which is `{1}`. Android's rules for the language choose the form; `other` is needed, the rest (`zero`, `one`, `two`, `few`, `many`) only where the language has it.
- Call `t` while the extension runs, in `view` for example, and not while its files load.

## The public API

Everything the built-in tools do on the phone is a function `kiri.<namespace>.<name>(args)`. The built-in tools use the same functions and get nothing more than any other extension.

- Each takes one table of arguments, or none. Every type is in [`lua-api/kiri.lua`](lua-api/kiri.lua), so an editor with LuaLS completes and checks them.
- The app checks every argument again: paths are absolute and without `..`, package names hold nothing that means something to a shell, numbers and lengths have limits.
- A namespace needs its capability in the manifest. Calling it without is an error in your code, not something the user is asked about.

### Results

Every function answers `{ ok = true, value = ... }` or `{ ok = false, error = { code = ..., message = ... } }`. `message` is for people, `code` is for your code:

| code | meaning |
| --- | --- |
| `denied` | the user, or a rule of the app, said no |
| `unavailable` | it needs Shizuku, which is not running |
| `unsupported` | this device, Android version or file has no such thing |
| `invalid` | an argument is missing, of the wrong type or out of bounds |
| `not_found`, `exists` | what you named is not there, or is there already |
| `too_large` | more than one answer or file may hold |
| `busy` | too much of it runs already |
| `failed` | it was tried and did not work |

`kiri.value(result, fallback)` is the value, or the fallback when it failed:

```lua
local read = kiri.files.read_text({ path = "/sdcard/notes.txt" })
if read.ok then
  kiri.toast(read.value)
elseif read.error.code == "not_found" then
  kiri.toast("There are no notes yet")
else
  kiri.toast(read.error.message)
end

local dark = kiri.value(kiri.force_dark.status(), { enabled = false }).enabled
```

A misspelt function, a wrong enum value and an undeclared capability raise a Lua error instead: they are mistakes, and `test.lua` finds them.

### Lists and pages

A list that can grow answers one page, `{ items, offset, total }`, and takes `offset` and `limit`, at most 1024 rows (`files.names` and `files.found_paths` have more). Show it with `ui.paged_list`, or take all of it with `kiri.collect`:

```lua
local apps = kiri.collect(kiri.apps.installed)
for _, app in ipairs(kiri.value(apps, {})) do
  kiri.toast(app.label .. ": " .. app.package_name)
end
```

### Jobs

What takes long is a job: `start` (or `apks.merge`) answers its number, `job` its state, `cancel` stops it. A job belongs to the extension that started it. `state` says which fields there are:

```lua
local started = kiri.files.start({
  op = kiri.files.operation.copy,
  paths = { "/sdcard/DCIM" },
  target = "/sdcard/Backup",
})
if not started.ok then return end
for result in kiri.follow(kiri.files.job, { job = started.value.job }) do
  local job = result.value
  if result.ok and job.state == "conflict" then
    kiri.files.resolve({
      job = started.value.job,
      action = kiri.files.conflict_action.keep_both,
      scope = kiri.files.conflict_scope.apply_all,
    })
  end
end
```

### Following

`kiri.follow(call, args)` goes round once for each change and ends with the last one, so nothing asks again and again. `args` may be a function, which is asked before each call. It only works inside `kiri.spawn`, and takes `apks.job`, `files.job`, `files.found`, `files.found_paths`, `installer.job`, `logcat.capture`, `shell.output` and `thermal.telemetry`. The last one cannot tell when it changes, so the app reads it every two seconds while it is on screen.

Changes that come within 100 ms are answered together. While the screen is not shown only the end comes through, and nothing is drawn, so a screen in the background costs nothing. Without a change for 5 minutes it answers where things stand. An extension follows up to 16 things at once.

### Bytes

What can be large is a stream, a number: `screenshot.take` and `files.open` answer one, `kiri.open_uri` opens a picked or shared file, and `gallery.save`, `storage.write` and `files.write` take one. The bytes go from one to the other without passing through Lua. `kiri.read_stream(stream, bytes_max)` reads a part of it, at most 1 MiB, and `kiri.close_stream(stream)` closes one that is not handed on.

### Enums

Closed sets of values are enums of their namespace, such as `kiri.files.sort.modified` or `kiri.rotation.mode.landscape`; `.values()` lists them. The plain string works too.

### Namespaces

"Declared" functions run once the capability is in the manifest; the others ask the user too, once per grant.

| namespace | capability (risk) | declared | asks |
| --- | --- | --- | --- |
| `access` | `access.log` (high) | `status`, `stop`, `clear` | `start`, `read`, `uses`, `visits`, `apps` |
| `accessibility` | `accessibility` (high) | `services`, `kept_on`, `stop_keeping_on` | `get`, `set_enabled`, `keep_on` |
| `accessibility` | `accessibility.any_read` (high) | `services`, `kept_on` | `get_any` |
| `accessibility` | `accessibility.any_write` (high) | `services`, `kept_on`, `stop_keeping_on` | `set_any_enabled`, `keep_any_on` |
| `activities` | `activities` (elevated) | `apps`, `list`, `favorites`, `toggle_favorite`, `remove_favorite`, `flags`, `parse_uri`, `targets` | `launch`, `start`, `broadcast` |
| `apks` | `mergesplits` (standard) | `open`, `merge`, `job`, `cancel` | – |
| `app` | `app` (elevated) | `status`, `opened` | `add`, `remove` |
| `app_log` | `logcat` (elevated) | `entries`, `json`, `export`, `share`, `clear` | `collect` |
| `appops` | `appops` (elevated) | `modes`, `denied` | `set_mode`, `set_modes`, `set_blocked` |
| `apps` | `apps.read` (standard) | `installed`, `copies`, `launchable`, `background`, `open_settings` | – |
| `apps` | `apps.manage` (high) | `uninstall` | `set_frozen`, `set_background_limit`, `set_battery_exempt`, `restore` |
| `apps` | `apps.manage_kirizuku` (high) | the same, for kirizuku itself | the same |
| `auth` | `auth` (standard) | `status`, `confirm` | – |
| `autostart` | `appops` (elevated) | `status` | `set_gate` |
| `clipboard` | `clipboard.read` (elevated) | – | `read` |
| `device` | `device.info` (standard) | `snapshot` | – |
| `display` | `display` (elevated) | `status` | `set_size`, `set_density`, `set_min_refresh`, `set_max_refresh`, `reset` |
| `files` | `files.read` (high) | `status`, `storages`, `found`, `found_paths`, `stop_search`, `can_install` | `list`, `names`, `search`, `stat`, `preview`, `read_text`, `open`, `archive_entries`, `open_with`, `install` |
| `files` | `files.root` (high) | `system` | `set_system_writable`, and beside `files.read` or `files.write` what reaches root's files |
| `files` | `files.profiles` (high) | – | beside `files.read` or `files.write` what reaches the files of a work profile, or of another user |
| `files` | `files.write` (high) | `job`, `resolve`, `cancel` | `mkdir`, `create_file`, `rename`, `chmod`, `chown`, `write_text`, `write`, `start` |
| `gallery` | `gallery` (standard) | `save` | – |
| `firewall` | `firewall` (elevated) | `status`, `rules` | `set_blocked`, `set_mobile_only`, `set_chain`, `set_gate` |
| `firewall` | `firewall.root` (high) | – | `set_wifi_blocked` |
| `force_dark` | `forcedark` (elevated) | `status` | `set_enabled`, `set_forced`, `restart` |
| `installer` | `installer` (high) | `options`, `save_options`, `users`, `take_inbox`, `stage`, `inspect`, `job`, `cancel`, `open_app` | `start_server`, `start` |
| `lockdown` | `lockdown` (high) | `status` | `check`, `start` |
| `logcat` | `logcat` (elevated) | `capture`, `dismiss_stop`, `apps`, `sessions`, `read`, `share`, `delete` | `start`, `stop` |
| `monet` | `monet` (elevated) | `theme`, `styles`, `wallpaper_seed` | `apply_preset`, `apply_wallpaper` |
| `network_hold` | `network.hold` (high) | `status`, `ready`, `unset` | `set` |
| `notifications` | `notifications` (standard) | `status`, `show`, `cancel` | – |
| `pins` | `pins` (standard) | `list`, `toggle`, `clear` | – |
| `power` | `power.actions` (high) | – | `reboot`, `shutdown`, `screen_off`, `restart_system_ui` |
| `power` | `power.control` (high) | `charging`, `cpu` | `set_charge_limit`, `set_cpu`, `reset_cpu` |
| `prefs` | `prefs` (standard) | `get`, `set`, `delete`, `keys` | – |
| `profiles` | `profiles.manage` (high) | `list`, `open_settings` | `create`, `set_paused`, `add_app`, `remove_app`, `delete` |
| `profiles` | `profiles.crossing` (high) | `list`, `crossings` | `set_crossing`, `reach`, `set_connected`, `set_directory_search` |
| `quick_tiles` | `quicktiles` (standard) | `list`, `set_enabled` | – |
| `ringer` | `ringer` (elevated) | `status` | `set_enabled` |
| `rotation` | `rotation` (elevated) | `status` | `set_enabled`, `set_mode` |
| `screenshot` | `screenshot` (elevated) | `status` | `check`, `take` |
| `screenshot` | `screenshot.secure` (high) | – | `check` and `take` with `protected`, beside `screenshot` |
| `settings` | `settings` (high) | `names`, `status`, `reset`, `keep`, `unwatch` | `get`, `set`, `watch` |
| `settings` | `settings.any_read` (high) | `names`, `status`, `unwatch` | `get_any`, `watch_any` |
| `settings` | `settings.any_write` (high) | `names`, `status`, `reset`, `keep` | `set_any` |
| `shell` | `shell` (high) | `open`, `output`, `clear`, `suggestions`, `complete`, `library` | `run`, `stop` |
| `shortcuts` | `shortcuts` (elevated) | `status`, `clear` | `set` |
| `storage` | `storage` (standard) | `write`, `open`, `list`, `share`, `delete` | – |
| `thermal` | `power.thermal` (elevated) | `telemetry` | `set_mode`, `set_profile` |
| `trial` | `trial` (high) | `status`, `stop` | `start` |
| `wifi` | `wifi` (high) | `backup_name` | `status`, `networks`, `connect`, `forget`, `forget_all`, `export_backup`, `import_backup` |

### An example of each

These run inside `kiri.spawn`.

#### `kiri.access`

```lua
kiri.access.start()

function on_first_access(news)
  for _, use in ipairs(news.uses) do
    kiri.toast(use.label .. ": " .. use.access)
  end
end
```

A log of when apps use the camera, microphone, location, contacts, calendar or clipboard, and of which apps were open. `start` keeps it going until `stop`, also while the extension is closed, and needs a lasting permission: "Allow once" is not enough. It is off while no extension keeps it going, and what apps do meanwhile is not in it. It begins with the last times that Android still remembers. What an app does for the first time runs `on_first_access(news)` from `init.lua`, which the manifest names in `hooks`.

Android remembers only the last time of each thing that an app did. kirizuku reads that when an app is left, every 15 minutes and at `kiri.access.read()`, so several uses in a row can be one row. `uses`, `visits` and `apps` answer [pages](#lists-and-pages). Rows are kept for 90 days and are in no backup, and all extensions read the same log.

#### `kiri.accessibility`

```lua
-- manifest.lua
capabilities = { "accessibility" },
accessibility = {
  ["com.example.reader/.ReaderService"] = "change",
  ["com.example.macro/.MacroService"] = "read",
},

-- init.lua
local reader = "com.example.reader/com.example.reader.ReaderService"
kiri.accessibility.set_enabled({ id = reader, enabled = true })
kiri.accessibility.keep_on({ services = { reader } })
```

The user sees the listed services, up to 64, before installing the extension, and again when an update adds one or turns a `read` into a `change`. For services that the manifest cannot know there are two more permissions: `accessibility.any_read` for `get_any`, and `accessibility.any_write` for `set_any_enabled` and `keep_any_on`. The second alone never tells an extension which services are on.

`keep_on` turns services back on when something turns them off, the user in Android's settings included. It never turns on one that is off when it is called. It lasts until `stop_keeping_on`, or for as long as the extension is on and has the permission, and after a restart too unless `on_boot = false`. A service that an extension turns off stays off, whoever keeps it on.

#### `kiri.activities`

```lua
local intent = kiri.activities.parse_uri({ uri = "intent:#Intent;action=android.settings.SETTINGS;end" })
if intent.ok then
  kiri.activities.start({ intent = intent.value })
end
```

#### `kiri.apks`

```lua
local bundle = kiri.apks.open({ uri = kiri.pick_open_document() or "" })
local target = kiri.pick_create_document("application/vnd.android.package-archive", "merged.apk")
if bundle.ok and target then
  kiri.apks.merge({
    bundle = bundle.value.bundle,
    entries = bundle.value.device_defaults,
    target_uri = target,
  })
end
```

#### `kiri.app_log`

```lua
local page = kiri.app_log.entries({ limit = 20 })
kiri.toast(tostring(page.ok and page.value.total or 0) .. " entries")
```

#### `kiri.appops`

```lua
kiri.appops.set_mode({ package_name = "com.example", op = "CAMERA", mode = kiri.appops.mode.ignore })
```

#### `kiri.apps`

```lua
local first = kiri.value(kiri.apps.launchable({ limit = 1 }))
kiri.toast(first and first.items[1] and first.items[1].label or "no apps")

local app = { package_name = "com.example.app", user_id = 0 }
local frozen = kiri.apps.set_frozen({ apps = { app }, frozen = true, how = "suspend" })
if frozen.ok and #frozen.value.failed > 0 then
  kiri.toast("Android refused")
end
```

`apps.manage` is for every app but kirizuku. `apps.manage_kirizuku` is for kirizuku alone, with the icons of its extensions and Android's shell app, without which Shizuku does not work. A call that names both kinds needs both, and does nothing otherwise. What these functions change stays when the extension is turned off or removed.

- `set_frozen` keeps apps off, with their data, until they are unfrozen. `suspend` leaves the icon, and Android refuses it for a few apps, such as the home screen; `disable` takes the icon away too and works for those.
- `uninstall` is for one user's copy. The user always sees the whole list first and can untick some. It needs the extension's screen to be open. `keep_data` leaves the app's data on the phone.
- `restore` brings back what is still on the phone, which system apps are.
- `open_settings` opens Android's own page for the app, for what is not here, such as force stop and clear data.

To let the user choose the apps, use [`ui.app_list`](#lists-of-apps).

#### `kiri.auth`

```lua
if kiri.auth.confirm({ reason = "Show the saved passwords" }).ok then
  kiri.toast("Confirmed")
end
```

Asks for the user's fingerprint or screen lock, to guard what the extension does next. Android shows the question, and the extension only hears the outcome. Anything but `ok` is a no: `denied` when the user did not confirm, or when the extension's screen is not open, and `unavailable` on a phone without a screen lock. It guards the extension's own actions, and gives it no more permissions.

#### `kiri.autostart`

```lua
local status = kiri.value(kiri.autostart.status())
if status and not status.gate_on then
  kiri.autostart.set_gate({ enabled = true })
end
```

#### `kiri.clipboard`

```lua
local copied = kiri.clipboard.read()
if copied.ok and copied.value then
  kiri.toast(copied.value)
end
```

#### `kiri.device`

```lua
local snapshot = kiri.device.snapshot()
```

#### `kiri.display`

```lua
kiri.display.set_density({ density = 420 })
kiri.display.reset({ override = kiri.display.override.density })
```

#### `kiri.files`

```lua
local page = kiri.files.list({
  path = "/sdcard/Download",
  sort = kiri.files.sort.modified,
  order = kiri.files.order.descending,
  limit = 50,
})
kiri.files.mkdir({ path = "/sdcard/Download/Old" })
kiri.files.write_text({ path = "/sdcard/Download/Old/readme.txt", text = "Moved here" })
```

`kiri.files.search` looks for files by name in a folder and every folder in it. It answers at once, and `kiri.files.found` has what it has found so far, so that a screen can fill while the search runs:

```lua
local started = kiri.files.search({ path = "/sdcard", query = "invoice" })
if not started.ok then return end
for found in kiri.follow(kiri.files.found, { search = started.value.search, limit = 50 }) do
  if found.ok then kiri.commit({ files = found.value.items }) end
end
```

- The nearest folders come first, and what was found keeps its place, so `offset` works while `total` grows.
- It gives at most 10,000 files, and then says `truncated`.
- An extension has one search at a time: the next one ends it, as `kiri.files.stop_search` does.
- Folders that cannot be read are passed over. Links to folders are not followed: what they lead to is found where it is.

While Shizuku runs as root, a path outside shared storage and `/data/local/tmp` needs `files.root` as well; looking at `/` itself and reading the system's partitions do not. What root makes in a folder of `/data` belongs to that folder's owner, and a file it replaces keeps its owner, mode and SELinux label. `set_system_writable` mounts the system's partitions writable for Shizuku until the phone restarts. Ask the user twice before it, and recommend a systemless module instead; `unsupported` says that the phone cannot do it.

A work profile's files lie in `/storage/emulated/<its user id>`, and every function takes such paths once the manifest has `files.profiles`. `storages` then lists them with `kind = "profile"`. What is moved between the two sides is copied and then deleted. Android takes no name there that starts with a dot or has one of `"*:<>?\|`: jobs leave such files out and count them as `skipped`. `chmod` and `chown` do not work there, and nothing does while the profile is paused.

#### `kiri.firewall`

```lua
if kiri.value(kiri.firewall.status(), { supported = false }).supported then
  kiri.firewall.set_blocked({ package_name = "com.example", blocked = true })
end
```

While Shizuku runs as root, `status().value.wifi_supported` is true, and `set_wifi_blocked` blocks an app on Wi-Fi alone. That list is apart from the other one and is gone from the kernel after a restart, until Shizuku puts it back. `kiri.network_hold` closes that gap. `status().value.rules_restored` says whether every rule is back since Shizuku started, and is settled before `on_server_changed` runs for `started`.

#### `kiri.network_hold`

```lua
kiri.network_hold.set()

-- After each start of Shizuku, from the hook `on_server_changed`:
if kiri.value(kiri.firewall.status(), {}).rules_restored then kiri.network_hold.ready() end
```

Keeps the phone offline after a restart until the extension is ready. Wi-Fi and mobile data go off as the phone shuts down, and those that were on come back once every extension with a hold has called `ready`.

- `set` lasts until `unset`. `ready` counts for one restart, so call it after each.
- Each extension has one hold, and cannot end another's. Turning the extension off, removing it or taking its permission away ends it.
- It works with root and over ADB. `set` needs the permanent permission, and answers `denied` with one for a while. It answers `unavailable` when Shizuku cannot start while the phone is offline, and changing to such a start method ends every hold.
- Hooks run after the first unlock, so the phone stays offline until then. A notification says who it waits for.
- A flat battery or a forced restart skips it, and so do a soft restart and a restart while Shizuku is stopped.

#### `kiri.force_dark`

```lua
kiri.force_dark.set_forced({ package_name = "com.example", forced = true, restart = true })
```

#### `kiri.gallery`

```lua
local opened = kiri.files.open({ path = "/data/local/tmp/chart.png" })
if opened.ok then
  kiri.gallery.save({ stream = opened.value.stream, name = "chart.png", folder = "Pictures/Charts" })
end
```

#### `kiri.installer`

```lua
local files = kiri.installer.stage({ uris = kiri.pick_open_multiple() })
if files.ok then
  local started = kiri.installer.start({ packages = files.value.packages })
end
```

#### `kiri.lockdown`

```lua
kiri.lockdown.start({ apps = { { package_name = "com.example.mail", user_id = 0 } } })
```

Locks apps before the phone goes into somebody else's hands: `apps` locks those and the app stores, `only` leaves one app and opens it, and `only_front` leaves the app that is in front. Locked apps do not open, and their notifications are hidden.

Only the phone's owner ends it, with their fingerprint or screen lock, on a screen of kirizuku's own. No extension call ends it, and none is part of that question; commands of an extension with `shell`, of another app that uses Shizuku, or of a computer over ADB still could. It lasts through a restart and a stop of Shizuku. kirizuku itself is locked too, and while Shizuku runs, Android's settings close as they open. Calls, alarms and the keyboard always work, and so does the home screen unless only one app is left; `never_locked` in `kiri.lockdown.status()` names those apps. A phone without a screen lock answers `unavailable`. `kiri.lockdown.check()` asks for the permission without locking anything, for a hook that starts one later. `start` answers with `still_open`, the apps that were to be locked and are not.

#### `kiri.logcat`

```lua
kiri.logcat.start({ package_name = "com.example" })
for result in kiri.follow(kiri.logcat.capture, { limit = 100 }) do
  if result.ok and #result.value.lines == 100 then kiri.logcat.stop() end
end
```

A page that only shows the lines leaves them to kirizuku, and follows no more than the start and the end of the capture. That keeps the extension asleep while lines come in.

```lua
for result in kiri.follow(kiri.logcat.capture, { limit = 0 }) do
  -- result.value.running, result.value.line_count
end

ui.live_log({ source = "logcat.capture", query = state.search, empty_text = "Nothing yet." })
```

#### `kiri.monet`

```lua
kiri.monet.apply_preset({ hex = "3F51B5", style = kiri.monet.style.VIBRANT })
```

#### `kiri.notifications`

```lua
kiri.notifications.show({ id = "done", title = "Backup finished", text = "12 files" })
```

`image_uri`, `open_uri`, `share_uri`, `edit_uri` and `delete_uri` take what `kiri.gallery.save` or `kiri.storage.write` answers, or a file the user picked. A tap opens `open_uri`, one of `kiri.storage` in the extension itself, which gets it from `kiri.app.opened()` with the capability `app`; `edit_uri`, `share_uri` and `delete_uri` each add a button, and Delete does not ask again. Without `open_uri` a tap opens the extension.

Each extension has its own group in Android's notification settings. The manifest can list up to 8 channels for it, which a user can silence one by one, and `channel` names the one to use:

```lua
channels = {
  { id = "backups", name = "Backups", urgency = "normal" },
},
hooks = { on_notification_action = true },
```

Up to 3 `actions`, each with an `id` and a `label`, are buttons of the extension's own. A tap on one takes the notification away and runs `on_notification_action(acted)` from `init.lua`, with the notification's `acted.id` and `acted.action`.

#### `kiri.pins`

```lua
local pinned = kiri.value(kiri.pins.toggle({ package_name = "com.example" }), false)
```

#### `kiri.power`

`charging`, `cpu` and what changes them need `power.control` and a server that runs as root. All of it ends when Shizuku is stopped, when the last extension with that capability is turned off, and when the phone restarts. Should the server die, the limits stay until one of these.

```lua
kiri.power.reboot({ mode = kiri.power.reboot_mode.recovery })
```

#### `kiri.prefs`

```lua
kiri.prefs.set({ key = "folder", value = "/sdcard/Documents" })
local folder = kiri.value(kiri.prefs.get({ key = "folder", default = "/sdcard" }))
```

#### `kiri.profiles`

```lua
for _, profile in ipairs(kiri.value(kiri.profiles.list(), {})) do
  kiri.profiles.set_crossing({ user_id = profile.user_id, kind = "pick_files", allowed = true })
end
```

Work profiles, with or without an app that manages them, such as Island. It works with the rules that belong to the shell, and replaces those that were made by hand. Everything works over ADB, but for `set_paused` on Android 11, as `can_pause` says.

- `create` makes a profile that no app manages, and `add_app` gives it its own copy of an app on the phone.
- `delete` and `remove_app` erase data, so ask the user first. A profile with an `owner` is only deleted in Android's settings, which `open_settings` opens near.
- `set_crossing` lets one kind of thing through, and there are five: with `pick_files` and `pick_photos`, the “Work” tab of Android's pickers works for personal apps, with `share_to_personal`, work apps can share to personal ones, and with `links_to_personal` and `links_to_work`, web links open in the other side's browser when their own side has none installed, which is the only case that Android crosses for. It needs the permanent permission.
- `reach` tells what else crosses: the apps whose two copies can be connected, the accounts with the same name and type on both sides, and whether personal apps can search the work directory. `set_connected` and `set_directory_search` change the first and the last, and connecting needs the permanent permission. A connected app can pass on whatever either copy sees, so say that before you connect one.
- What was let through or connected stays while Shizuku is stopped and after a restart. It ends when the extension takes it back, is turned off or removed, or loses the permission; without Shizuku, at its next start. The directory search is Android's own setting and stays as it was set, and so does a connection that something else made.
- With `blocks_debugging`, the profile's owner keeps ADB out. Then `pick_files`, `pick_photos`, `links_to_work`, `set_paused` and `list` still work. In Island, the switch is “ADB Secure”.

#### `kiri.quick_tiles`

```lua
for _, tile in ipairs(kiri.value(kiri.quick_tiles.list(), {})) do
  if not tile.enabled then
    kiri.quick_tiles.set_enabled({ component = tile.component, enabled = true })
  end
end
```

#### `kiri.ringer`

```lua
kiri.ringer.set_enabled({ enabled = true })
```

#### `kiri.rotation`

```lua
kiri.rotation.set_mode({ package_name = "com.example", mode = kiri.rotation.mode.landscape })
```

#### `kiri.screenshot`

```lua
local shot = kiri.screenshot.take({ sound = true })
if shot.ok then
  kiri.gallery.save({ stream = shot.value.stream, name = shot.value.name, folder = "DCIM/Screenshots" })
end
```

It hands over the picture as a [stream](#bytes), so where it goes is up to the extension: `kiri.gallery.save` for one that every app sees, `kiri.storage.write` for one that no other app does.

Every screenshot lights the screen up for a moment, so that the user knows of each one; an extension cannot switch that off. `sound`, off by default, also plays the shutter sound, unless the phone is on silent or vibrate. The light is not in the picture.

A hook has no screen to ask the user on: call `kiri.screenshot.check()` while the extension is open, and `status().value.always_allowed` says whether a hook may take one.

Windows that their app protects are black. With `protected = true` they show, which needs `screenshot.secure` as well, a server that runs as root and Android 12; `status().value.protected_supported` says whether it works now. A video under hardware protection stays black.

#### `kiri.foreground`

```lua
-- manifest.lua
capabilities = { "foreground" },
watch_apps = { "com.example.bank" },
hooks = { on_app_changed = true },

-- init.lua
kiri.foreground.set({ grace_s = 60 })
```

Runs `on_app_changed(change)` from `init.lua` when an app of `watch_apps` comes to the front or leaves it, also while the extension is closed. The user sees those apps, up to 64, before installing the extension, and again when an update adds one.

`change.app` is what is in front and `change.previous` what was before, each with `package_name`, `user_id` and `is_home`. Either is nil when nothing is in front, as on the lock screen, and for an app that `watch_apps` does not list. `change.event` says what happened:

| `kiri.foreground.event` | When |
| --- | --- |
| `changed` | Another app is in front. It comes at once, also when a grace starts. |
| `grace_ended` | `previous` has been away for `grace_s`. |
| `grace_skipped` | The user ended the grace of `previous` early. |

A grace is off unless `grace_s`, up to 1800, asks for it. Each app that is left gets its own, and coming back ends it without another event. Meanwhile a notification shows the time left, with buttons to end it now or add a minute. With the screen off a grace may end late.

For apps that the manifest cannot know, such as those that the user picks in the extension, there is another permission, `foreground.any`:

```lua
kiri.foreground.set_any({ apps = picked, grace_s = 60 })
```

It takes up to 256 apps, or every app without `apps`, and names both apps of each change. Prefer `foreground` where a list in the manifest will do.

An extension has one of the two at a time. It listens for as long as the user's permission lasts, so "Allow once" is not offered.

#### `kiri.settings`

```lua
-- manifest.lua
capabilities = { "settings" },
settings = {
  ["system/screen_off_timeout"] = "change",
  ["global/zen_mode"] = "read",
},
hooks = { on_setting_changed = true },

-- init.lua
kiri.settings.set({ values = { ["system/screen_off_timeout"] = "600000" } })
kiri.settings.watch()
```

Android's own settings, each named by its table (`system`, `secure` or `global`) and its name. Values are text. The user sees the listed ones, up to 64, before installing the extension, and again when an update adds one or turns a `read` into a `change`. `settings.any_read` and `settings.any_write` cover the rest, with functions of their own; the second alone never gives a value away.

- `set` overrides all of `values`, or none when one does not work. An override lasts for as long as the extension is on: `reset`, turning it off and removing it restore the original values, unless something else changed them since. `false` as a value removes the setting, so that it is not set. Another extension that wants one gets `in_use`, with the `holder`.
- `keep` changes settings permanently. The user always sees the whole list first, with the old and new values, and can untick some; `kept` says which went through. It needs the extension's screen to be open.
- `watch` runs `on_setting_changed(change)` when something else changes a setting, with its `name`, `value` and `previous`.
- Protected settings are the ones no extension can change: what gives a computer or another app more power, such as USB debugging, accessibility services, the keyboard, or which apps read notifications.

#### `kiri.shell`

```lua
local opened = kiri.shell.open()
kiri.shell.run({ command = "getprop ro.product.model" })
local next_line = opened.ok and opened.value.next or 0
for result in kiri.follow(kiri.shell.output, function() return { next = next_line } end) do
  if result.ok then next_line = result.value.next end
end
```

#### `kiri.shortcuts`

```lua
kiri.shortcuts.set({ events = { kiri.shortcuts.event.power_volume_down } })
```

The events are `power`, `volume_up` and `volume_down` for a button pressed alone, which counts as it comes up within half a second, and `power_volume_down` and `volume_up_down` for two pressed together. A named event then runs `on_shortcut(press)` from `init.lua` with that `press.event`, also while the extension is closed. kirizuku filters the presses: it only reads the devices that have those buttons, and an extension never hears of an event it did not name. The manifest needs `hooks = { on_shortcut = true }`. The buttons are only listened to, so they keep what they do. The exception is the phone's own screenshot on power and volume down: until `kiri.shortcuts.clear()` it only runs when the buttons are held for 3 seconds. Newer Android versions only let root change that; `system_action_waits` in `kiri.shortcuts.status()` says whether it worked.

#### `kiri.storage`

```lua
local shot = kiri.screenshot.take()
if shot.ok then
  kiri.storage.write({ name = shot.value.name, stream = shot.value.stream })
end
```

The extension's own files, which no other app sees until the user shares one with `kiri.storage.share`. They stay when the extension is uninstalled, and are in the app's backups. `ui.image_viewer` shows pictures of it full screen.

#### `kiri.thermal`

```lua
kiri.thermal.set_mode({ mode = kiri.thermal.mode.balanced })
```

#### `kiri.trial`

```lua
kiri.trial.start({ package_name = "com.example", user_id = 0, internet = true })
```

Blocks the camera, microphone, location, contacts, calendar and clipboard for one app, and the internet with `internet`, and opens the app. It finds nothing there, and is not told that it is blocked. Cutting it off from the internet does not touch the user's own firewall. It needs Android 13 and answers `unsupported` before that. `kiri.trial.status()` counts what it tried. Android keeps only the last time of each, so a count is a minimum.

`stop` puts everything back as it was. So does turning the extension off, and the next start of Shizuku when it or the phone stopped meanwhile. One trial runs at a time.

#### `kiri.wifi`

```lua
local saved = kiri.collect(kiri.wifi.networks)
kiri.wifi.connect({ ssid = "home", password = "secret", security = kiri.wifi.security.wpa2 })
```

`kiri.files.open_with({ path, name, chooser })` hands a file to the user's app for its type, or to one they pick. That app gets a read-only content URI for as long as its screen stays open, for files that only Shizuku can read too.

A whole extension on `kiri.files`, with its tests, is in [`samples/folder_notes`](https://github.com/kasimeka/kirizuku-extensions-api/tree/main/samples/folder_notes) of the library.

### What an extension cannot reach

- A document (`content://`) that the user did not pick for it in the same session.
- This app's own data, where the permissions of all extensions are kept.
- Jobs, shells, settings and opened bundles of another extension.
- A command line, unless it declares `shell`.

## Publishing & Discovery

> **Built-in list search:** Do **not** add an inline `ui.search_field` inside app-list or searchable screen bodies. Pass `search_id`, `search_query`, and `search_hint` to `ui.top_bar` instead — the host renders the built-in top-bar search button and expandable search field automatically on phones and watches. Reserve `ui.search_field` for sheets or embedded pickers that do not have a `top_bar`.

Tag your GitHub repository with **`kirizuku-extensions`** (or `kiri-extensions`) so it appears automatically in **Manage extensions -> Discover extensions**.

- **Single-module repo:** Place `manifest.lua` and `init.lua` at the repository root and attach a `.zip` or `.lua` release asset to the latest GitHub release. The release's tag is the `version` of the manifest, with or without a `v`.
- **Multi-module repo:** Place each module in `extensions/<id>/` and add an `index.json` at the root listing all modules (see [`kasimeka/kirizuku-extensions`](https://github.com/kasimeka/kirizuku-extensions)):

```json
{
  "modules": [
    {
      "id": "my_tool",
      "name": "My Tool",
      "version": "1.0.0",
      "api": 4,
      "description": "Short summary shown in Discover.",
      "translations": { "zh-Hans": { "name": "我的工具", "description": "在“发现”中显示的简介。" } },
      "asset": "my_tool.zip",
      "default_installed": true
    }
  ]
}
```

`api` is the one in the module's manifest; the app leaves out modules for any other, and those that do not say. `asset` is the package's name among the assets of the latest release, `<id>.zip` when left out.

Extensions update independently of kirizuku itself via **Manage extensions -> Check for updates**, which fetches the latest GitHub release of the `repo` in each manifest and displays its release notes as the changelog. The app also looks by itself when it is opened, at most once an hour, and offers each new version once; turning off the app's own update checks turns this off too.

Whoever installs an extension can choose **Pre-release (tracks HEAD)** instead of the newest release, and switch between the two in **Manage extensions**. The app then builds the package itself from the default branch: the `.lua` files of `extensions/<id>/` with the repository's `lib/`, or those at the root of a single-module repo, without `test.lua` and `*_test.lua`. A commit that changes any of these files is an update, with the commit titles as its changelog, whatever the version in the manifest says. Files that only a build step generates are missing there, so keep them in the repository.

## Embedding `:extensions`

See [`extensions/README.md`](../extensions/README.md) for embedding the standalone `:extensions` Android library module in another Shizuku manager app.

## Checking Your Extension Locally

Type stubs live in `docs/lua-api/kiri.lua`:

```sh
stylua --check extensions/src/main/assets/extensions manager/src/main/assets/extensions docs/lua-api/kiri.lua
selene extensions/src/main/assets/extensions manager/src/main/assets/extensions
lua-language-server --check . --checklevel=Warning
```
