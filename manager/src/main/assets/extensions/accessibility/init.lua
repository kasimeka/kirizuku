local ui = kiri.ui
local t = require("strings")

local function refresh()
  kiri.spawn(function()
    local services = kiri.value(kiri.collect(kiri.accessibility.get_any), {})
    local kept = kiri.value(kiri.accessibility.kept_on())
    local s = kiri.state()
    s.loading = false
    if kept then s.auto_boot = kept.on_boot end
    s.services = services
    kiri.commit(s)
  end)
end

--- Adds the service `added` to those that are kept on, or changes whether they are after a restart.
---@param change { added?: string, on_boot?: boolean }
local function keep_on(change)
  local kept = kiri.value(kiri.accessibility.kept_on())
  if not kept then return end
  local on_boot = change.on_boot
  if on_boot == nil then on_boot = kept.on_boot end
  local services = kept.services
  if #services == 0 and kept.keeping then
    -- It may not read which ones it keeps on, so it keeps on every one that is on.
    kiri.accessibility.keep_any_on { on_boot = on_boot }
    return
  end
  if change.added then services[#services + 1] = change.added end
  kiri.accessibility.keep_any_on { services = services, on_boot = on_boot }
end

local function shown_services(state)
  local q = string.lower(string.match(state.query or "", "^%s*(.-)%s*$") or "")
  local out = {}
  for _, svc in ipairs(state.services or {}) do
    local matches = q == ""
      or string.find(string.lower(svc.label or ""), q, 1, true) ~= nil
      or string.find(string.lower(svc.app_label or ""), q, 1, true) ~= nil
      or string.find(string.lower(svc.id or ""), q, 1, true) ~= nil
    if matches then out[#out + 1] = svc end
  end
  return out
end

local function enabled_count(services)
  local n = 0
  for _, svc in ipairs(services or {}) do
    if svc.enabled then n = n + 1 end
  end
  return n
end

return {
  is_active = function()
    local kept = kiri.value(kiri.accessibility.kept_on())
    return kept ~= nil and kept.keeping
  end,

  init = function()
    refresh()
    return {
      loading = true,
      auto_boot = true,
      services = {},
      query = "",
      search_open = false,
    }
  end,

  update = function(state, event)
    if event.type == "resume" or (event.type == "click" and event.id == "refresh") then
      refresh()
      return state
    end

    if event.type == "change" then
      local id = event.id
      if id == "auto_boot" then
        local wanted = event.value == true
        state.auto_boot = wanted
        kiri.spawn(function()
          keep_on { on_boot = wanted }
        end)
      elseif id == "search" then
        state.query = tostring(event.value or "")
      elseif type(id) == "string" and string.sub(id, 1, 4) == "svc:" then
        local comp = string.sub(id, 5)
        local wanted = event.value == true
        for _, svc in ipairs(state.services) do
          if svc.id == comp then svc.enabled = wanted end
        end
        kiri.spawn(function()
          if not kiri.accessibility.set_any_enabled({ id = comp, enabled = wanted }).ok then
            kiri.toast(t("accessibility_write_failed"))
            refresh()
          elseif wanted then
            keep_on { added = comp }
          end
        end)
      end
      return state
    end

    if event.type == "click" and event.id == "search_toggle" then
      state.search_open = not state.search_open
      if not state.search_open then state.query = "" end
    end
    return state
  end,

  view = function(state)
    local shown = shown_services(state)
    local count = enabled_count(state.services)
    local items = {}

    if count > 0 then items[#items + 1] = ui.note { text = t("accessibility_count", count) } end

    items[#items + 1] = ui.segmented_card {
      child = ui.switch {
        id = "auto_boot",
        label = t("start_on_boot"),
        supporting = t("accessibility_boot_summary"),
        checked = state.auto_boot,
      },
    }

    if state.loading then
      items[#items + 1] = ui.loading {}
    elseif #(state.services or {}) == 0 then
      items[#items + 1] = ui.empty { text = t("accessibility_empty") }
    elseif #shown == 0 then
      items[#items + 1] = ui.empty { text = t("accessibility_no_match") }
    end

    local function service_row(index)
      local svc = shown[index]
      return ui.app_row {
        id = "row:" .. svc.id,
        package_name = svc.package_name,
        user_id = 0,
        label = svc.label,
        subtitle = svc.app_label,
        show_pin = false,
        switch_id = "svc:" .. svc.id,
        switch_checked = svc.enabled == true,
      }
    end

    return ui.screen {
      top_bar = ui.top_bar {
        title = t("tab_accessibility"),
        back = true,
        refresh = true,
        search_id = "search",
        search_query = state.query,
        search_open = state.search_open,
        search_hint = t("accessibility_search_hint"),
      },
      body = ui.rows {
        id = "services",
        spacing_dp = 10,
        head = items,
        count = state.loading and 0 or #shown,
        row = service_row,
      },
    }
  end,
}
