local ui = kiri.ui

local function count_selected(selected)
  local n = 0
  for _, v in pairs(selected or {}) do
    if v then
      n = n + 1
    end
  end
  return n
end

local function select_for_mode(splits, mode)
  local out = {}
  for _, sp in ipairs(splits or {}) do
    if mode == "universal" or sp.is_base or sp.matches_device then
      out[sp.name] = true
    end
  end
  return out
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

    local res = kiri.await("mergesplits", "inspect_bundle", { uri = uri }) or { ok = false, error = "inspect failed" }
    local st = kiri.state()
    st.busy = false
    if not res.ok then
      st.notice = { text = kiri.i18n("install_merge_failed", res.error or "error"), error = true }
    else
      st.source_uri = uri
      st.file_name = res.file_name or "bundle.apks"
      st.suggested_output = res.suggested_output or "merged.apk"
      st.splits = res.splits or {}
      st.selected = select_for_mode(st.splits, st.mode)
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

    local res = kiri.await("mergesplits", "merge", {
      output_uri = out_uri,
      selected_entries = chosen,
    }) or { ok = false, error = "merge failed" }
    local st = kiri.state()
    st.merging = false
    if res.ok then
      st.notice = { text = kiri.i18n("install_merge_done"), error = false }
    else
      st.notice = { text = kiri.i18n("install_merge_failed", res.error or "error"), error = true }
    end
    kiri.commit(st)
  end)
end

return {
  init = function()
    return {
      busy = false,
      merging = false,
      source_uri = nil,
      file_name = nil,
      suggested_output = "merged.apk",
      mode = "device",
      advanced_open = false,
      splits = {},
      selected = {},
      notice = nil,
    }
  end,

  update = function(state, event)
    if event.type == "change" then
      if event.id == "mode" then
        state.mode = tostring(event.value or "device")
        state.selected = select_for_mode(state.splits, state.mode)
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
          if sp.name == name and not sp.is_base then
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
      ui.note({ text = kiri.i18n("install_merge_desc") }),
      ui.segmented_card({
        child = ui.list_item({
          id = "pick_bundle",
          icon = "outlined.folder_zip",
          headline = state.file_name or kiri.i18n("merge_splits_no_file"),
          supporting = kiri.i18n("merge_splits_choose_hint"),
          trailing_chevron = true,
          enabled = not state.busy and not state.merging,
        }),
      }),
    }

    if state.busy then
      items[#items + 1] = ui.loading({})
    end

    if total > 0 then
      items[#items + 1] = ui.section_title({ text = kiri.i18n("install_merge_title") })
      items[#items + 1] = ui.segmented_choice({
        id = "mode",
        selected = state.mode,
        options = {
          { value = "device", label = kiri.i18n("install_merge_mode_device") },
          { value = "universal", label = kiri.i18n("install_merge_mode_universal") },
        },
      })
      items[#items + 1] = ui.button({
        id = "toggle_advanced",
        label = kiri.i18n("install_merge_advanced", sel_count, total),
        quiet = true,
      })

      if state.advanced_open then
        local split_items = {}
        for _, sp in ipairs(state.splits) do
          local support = sp.is_base and kiri.i18n("install_merge_base")
            or (sp.matches_device and kiri.i18n("install_merge_device_match") or nil)
          split_items[#split_items + 1] = ui.list_item({
            id = "split:" .. sp.name,
            headline = sp.name,
            supporting = support,
            checkbox_checked = state.selected[sp.name] == true,
            enabled = not sp.is_base,
          })
        end
        items[#items + 1] = ui.segmented_column({ items = split_items })
      end

      items[#items + 1] = ui.button({
        id = "merge_save",
        label = kiri.i18n("install_merge_save"),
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
        title = kiri.i18n("install_merge_merging"),
      })
    end

    return ui.screen({
      top_bar = ui.top_bar({ title = kiri.i18n("tab_merge_splits"), back = true }),
      body = ui.list({ spacing_dp = 12, items = items }),
      dialog = dialog,
    })
  end,
}
