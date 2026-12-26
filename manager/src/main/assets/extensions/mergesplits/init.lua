local ui = kiri.ui
local t = require("strings")

local function count_selected(selected)
  local n = 0
  for _, v in pairs(selected or {}) do
    if v then
      n = n + 1
    end
  end
  return n
end

local POLL_MS = 250

local function select_for_mode(state)
  local out = {}
  if state.mode == "universal" then
    for _, split in ipairs(state.splits) do
      out[split.name] = true
    end
  else
    for _, name in ipairs(state.device_defaults) do
      out[name] = true
    end
  end
  return out
end

local function await_merge(job)
  while true do
    local result = kiri.apks.job({ job = job })
    if not result.ok then
      return { state = "failed", message = result.error.message }
    elseif result.value.state ~= "running" then
      return result.value
    end
    if not kiri.sleep_ms(POLL_MS) then
      return result.value
    end
  end
end

local function merge_to(target_uri, bundle, entries)
  local result = kiri.apks.merge({ bundle = bundle, entries = entries, target_uri = target_uri })
  if not result.ok then
    return { state = "failed", message = result.error.message }
  end
  return await_merge(result.value.job)
end

local function pick_bundle()
  kiri.spawn(function()
    local uri = kiri.pick_open_document({ "*/*" })
    if uri == nil then
      return
    end
    local s = kiri.state()
    s.busy = true
    s.notice = nil
    kiri.commit(s)

    local result = kiri.apks.open({ uri = uri })
    local st = kiri.state()
    st.busy = false
    if not result.ok then
      st.notice = { text = t("install_merge_failed", result.error.message), error = true }
    else
      local opened = result.value
      st.bundle = opened.bundle
      st.file_name = opened.file_name
      st.suggested_output = opened.suggested_output
      st.splits = opened.splits
      st.device_defaults = opened.device_defaults
      st.selected = select_for_mode(st)
    end
    kiri.commit(st)
  end)
end

local function start_merge()
  local cur = kiri.state()
  local chosen = {}
  for _, sp in ipairs(cur.splits or {}) do
    if cur.selected[sp.name] then
      chosen[#chosen + 1] = sp.name
    end
  end
  if #chosen == 0 then
    return
  end
  kiri.spawn(function()
    local out_uri = kiri.pick_create_document("application/vnd.android.package-archive", cur.suggested_output)
    if out_uri == nil then
      return
    end
    local s = kiri.state()
    s.merging = true
    s.notice = nil
    kiri.commit(s)

    local finished = merge_to(out_uri, cur.bundle, chosen)
    local st = kiri.state()
    st.merging = false
    if finished.state == "done" then
      st.notice = { text = t("install_merge_done"), error = false }
    elseif finished.state == "failed" then
      st.notice = { text = t("install_merge_failed", finished.message), error = true }
    end
    kiri.commit(st)
  end)
end

return {
  init = function()
    return {
      busy = false,
      merging = false,
      bundle = nil,
      file_name = nil,
      suggested_output = "merged.apk",
      mode = "device",
      advanced_open = false,
      splits = {},
      device_defaults = {},
      selected = {},
      notice = nil,
    }
  end,

  update = function(state, event)
    if event.type == "change" then
      if event.id == "mode" then
        state.mode = tostring(event.value or "device")
        state.selected = select_for_mode(state)
      end
      return state
    end

    if event.type == "click" then
      local id = event.id
      if id == "pick_bundle" and not state.busy and not state.merging then
        pick_bundle()
      elseif id == "toggle_advanced" then
        state.advanced_open = not state.advanced_open
      elseif id == "merge_save" and not state.busy and not state.merging then
        start_merge()
      elseif type(id) == "string" and string.sub(id, 1, 6) == "split:" then
        local name = string.sub(id, 7)
        for _, sp in ipairs(state.splits) do
          if sp.name == name and not sp.base then
            state.selected[name] = not state.selected[name] and true or nil
          end
        end
      end
    end
    return state
  end,

  view = function(state)
    local sel_count = count_selected(state.selected)
    local total = #(state.splits or {})
    local items = {
      ui.note({ text = t("install_merge_desc") }),
      ui.segmented_card({
        child = ui.list_item({
          id = "pick_bundle",
          icon = "outlined.folder_zip",
          headline = state.file_name or t("merge_splits_no_file"),
          supporting = t("merge_splits_choose_hint"),
          trailing_chevron = true,
          enabled = not state.busy and not state.merging,
        }),
      }),
    }

    if state.busy then
      items[#items + 1] = ui.loading({})
    end

    if total > 0 then
      items[#items + 1] = ui.section_title({ text = t("install_merge_title") })
      items[#items + 1] = ui.segmented_choice({
        id = "mode",
        selected = state.mode,
        options = {
          { value = "device", label = t("install_merge_mode_device") },
          { value = "universal", label = t("install_merge_mode_universal") },
        },
      })
      items[#items + 1] = ui.button({
        id = "toggle_advanced",
        label = t("install_merge_advanced", sel_count, total),
        quiet = true,
      })

      if state.advanced_open then
        local split_items = {}
        for _, sp in ipairs(state.splits) do
          local support = sp.base and t("install_merge_base")
            or (sp.matches_device and t("install_merge_device_match") or nil)
          split_items[#split_items + 1] = ui.list_item({
            id = "split:" .. sp.name,
            headline = sp.name,
            supporting = support,
            checkbox_checked = state.selected[sp.name] == true,
            enabled = not sp.base,
          })
        end
        items[#items + 1] = ui.segmented_column({ items = split_items })
      end

      items[#items + 1] = ui.button({
        id = "merge_save",
        label = t("install_merge_save"),
        enabled = sel_count > 0 and not state.merging,
      })
    end

    if state.notice ~= nil then
      items[#items + 1] = ui.note({ text = state.notice.text, error = state.notice.error })
    end

    local dialog = nil
    if state.merging then
      dialog = ui.progress_dialog({
        id = "merging",
        title = t("install_merge_merging"),
      })
    end

    return ui.screen({
      top_bar = ui.top_bar({ title = t("tab_merge_splits"), back = true }),
      body = ui.list({ spacing_dp = 12, items = items }),
      dialog = dialog,
    })
  end,
}
