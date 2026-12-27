local ui = kiri.ui
local t = require("strings")

local MODE_LABEL_KEY = {
  off = "off",
  auto = "rotation_mode_auto",
  portrait = "rotation_mode_portrait",
  landscape = "rotation_mode_landscape",
}

local MODE_ICON = {
  off = "outlined.block",
  auto = "outlined.screen_rotation",
  portrait = "outlined.screen_lock_portrait",
  landscape = "outlined.screen_lock_landscape",
}

local function copy_map(src)
  local out = {}
  for k, v in pairs(src or {}) do
    out[k] = v
  end
  return out
end

local function count_configured(modes)
  local n = 0
  for _, v in pairs(modes or {}) do
    if v and v ~= "off" then n = n + 1 end
  end
  return n
end

local function read_status()
  return kiri.value(kiri.rotation.status(), {
    supported = false,
    enabled = true,
    has_work = false,
    shizuku_running = false,
    modes = {},
  })
end

local function refresh_all()
  kiri.spawn(function()
    local apps = kiri.value(kiri.collect(kiri.apps.launchable), {})
    local status = read_status()
    local modes = status.modes
    local s = kiri.state()
    s.loading = false
    s.apps = apps
    s.supported = status.supported
    s.gate_on = status.enabled
    s.running = status.shizuku_running
    s.modes = modes
    s.loaded_modes = copy_map(modes)
    kiri.commit(s)
  end)
end

local function shown_apps(state)
  local q = string.lower(string.match(state.query or "", "^%s*(.-)%s*$") or "")
  local out = {}
  for _, app in ipairs(state.apps or {}) do
    local mode = state.modes[app.package_name] or "off"
    local match_filter = state.filter == "all" or state.filter == mode
    local match_query = q == ""
      or string.find(string.lower(app.label or ""), q, 1, true) ~= nil
      or string.find(string.lower(app.package_name), q, 1, true) ~= nil
    if match_filter and match_query then out[#out + 1] = app end
  end
  table.sort(out, function(a, b)
    if not state.keep_in_place then
      local am = (state.loaded_modes[a.package_name] or "off") ~= "off"
      local bm = (state.loaded_modes[b.package_name] or "off") ~= "off"
      if am ~= bm then return am end
    end
    if state.sort_order == "package" then return a.package_name < b.package_name end
    return string.lower(a.label or a.package_name) < string.lower(b.label or b.package_name)
  end)
  return out
end

return {
  is_supported = function()
    return read_status().supported
  end,

  is_active = function()
    return read_status().has_work
  end,

  init = function()
    refresh_all()
    return {
      loading = true,
      supported = true,
      running = false,
      gate_on = true,
      apps = {},
      modes = {},
      loaded_modes = {},
      query = "",
      search_open = false,
      filter = "all",
      sort_order = "name",
      keep_in_place = true,
      editing = nil,
    }
  end,

  update = function(state, event)
    if event.type == "resume" or (event.type == "click" and event.id == "refresh") then
      refresh_all()
      return state
    end

    if event.type == "change" then
      local id = event.id
      if id == "search" then
        state.query = tostring(event.value or "")
      elseif id == "sort" then
        state.sort_order = tostring(event.value or "name")
      elseif id == "keep_in_place" then
        state.keep_in_place = event.value == true
      end
      return state
    end

    if event.type == "click" then
      local id = event.id
      if id == "search_toggle" then
        state.search_open = not state.search_open
        if not state.search_open then state.query = "" end
      elseif type(id) == "string" and string.sub(id, 1, 7) == "filter:" then
        state.filter = string.sub(id, 8)
      elseif type(id) == "string" and string.sub(id, 1, 4) == "app:" then
        local pkg = string.sub(id, 5)
        state.editing = pkg
      elseif id == "mode_dialog:dismiss" then
        state.editing = nil
      elseif type(id) == "string" and string.sub(id, 1, 5) == "mode:" then
        local mode = string.sub(id, 6)
        local pkg = state.editing
        state.editing = nil
        if pkg ~= nil then
          state.modes[pkg] = (mode == "off") and nil or mode
          kiri.spawn(function()
            local result = kiri.rotation.set_mode { package_name = pkg, mode = mode }
            if not result.ok then
              kiri.toast(result.error.message)
              refresh_all()
            end
          end)
        end
      end
    end
    return state
  end,

  view = function(state)
    local shown = shown_apps(state)
    local configured = count_configured(state.modes)
    local items = {}

    if not state.running then
      items[#items + 1] = ui.note { text = t("rotation_needs_shizuku"), error = true }
    elseif configured > 0 then
      items[#items + 1] = ui.note { text = t("rotation_count", configured) }
    end
    items[#items + 1] = ui.note { text = t("rotation_note") }

    items[#items + 1] = ui.flow_row {
      spacing_dp = 8,
      children = {
        ui.filter_chip {
          id = "filter:all",
          label = t("filter_all"),
          selected = state.filter == "all",
        },
        ui.filter_chip {
          id = "filter:auto",
          label = t("rotation_mode_auto"),
          selected = state.filter == "auto",
        },
        ui.filter_chip {
          id = "filter:portrait",
          label = t("rotation_mode_portrait"),
          selected = state.filter == "portrait",
        },
        ui.filter_chip {
          id = "filter:landscape",
          label = t("rotation_mode_landscape"),
          selected = state.filter == "landscape",
        },
        ui.filter_chip { id = "filter:off", label = t("off"), selected = state.filter == "off" },
      },
    }

    if state.loading then
      items[#items + 1] = ui.loading {}
    elseif #shown == 0 then
      items[#items + 1] = ui.empty { text = t("rotation_empty") }
    else
      for _, app in ipairs(shown) do
        local pkg = app.package_name
        local mode = state.modes[pkg] or "off"
        local also_in = nil
        if app.also_in and #app.also_in > 0 then
          also_in = t("also_in_user", table.concat(app.also_in, ", "))
        end
        items[#items + 1] = ui.app_row {
          id = "app:" .. pkg,
          package_name = pkg,
          user_id = 0,
          label = app.label,
          subtitle = pkg,
          also_in_text = also_in,
          show_pin = false,
          trailing_icon = MODE_ICON[mode],
          trailing_text = t(MODE_LABEL_KEY[mode]),
          trailing_chevron = true,
        }
      end
    end

    local dialog = nil
    if state.editing ~= nil then
      local current = state.modes[state.editing] or "off"
      dialog = ui.cancel_dialog {
        id = "mode_dialog",
        title = state.editing,
        content = ui.segmented_column {
          items = {
            ui.choice_row { id = "mode:off", label = t("off"), selected = current == "off" },
            ui.choice_row {
              id = "mode:auto",
              label = t("rotation_mode_auto"),
              selected = current == "auto",
            },
            ui.choice_row {
              id = "mode:portrait",
              label = t("rotation_mode_portrait"),
              selected = current == "portrait",
            },
            ui.choice_row {
              id = "mode:landscape",
              label = t("rotation_mode_landscape"),
              selected = current == "landscape",
            },
          },
        },
      }
    end

    return ui.screen {
      top_bar = ui.top_bar {
        title = t("rotation"),
        back = true,
        refresh = true,
        search_id = "search",
        search_query = state.query,
        search_open = state.search_open,
        search_hint = t("search_apps"),
        display_menu = ui.display_menu {
          id = "sort",
          selected_order = state.sort_order,
          orders = {
            { value = "name", label = t("name") },
            { value = "package", label = t("package_label") },
          },
          switches = {
            { id = "keep_in_place", label = t("keep_in_place"), checked = state.keep_in_place },
          },
        },
      },
      body = ui.list { spacing_dp = 10, items = items },
      dialog = dialog,
    }
  end,
}
