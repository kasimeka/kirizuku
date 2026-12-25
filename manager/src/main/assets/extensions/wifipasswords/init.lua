local ui = kiri.ui

local function refresh()
  kiri.spawn(function()
    local res = kiri.await("wifi", "list_networks", {}) or { status = "failed" }
    local s = kiri.state()
    s.loading = false
    s.status = res.status or "failed"
    s.wifi_enabled = res.wifi_enabled ~= false
    s.connected = res.connected
    s.networks = res.networks or {}
    kiri.commit(s)
  end)
end

local function shown_networks(state)
  local q = string.lower(string.match(state.query or "", "^%s*(.-)%s*$") or "")
  local out = {}
  for _, net in ipairs(state.networks or {}) do
    local matches = q == ""
      or string.find(string.lower(net.ssid or ""), q, 1, true) ~= nil
      or string.find(string.lower(net.security or ""), q, 1, true) ~= nil
    if matches then
      out[#out + 1] = net
    end
  end
  return out
end

local function export_with_password(password)
  kiri.spawn(function()
    local suggested = kiri.await("wifi", "suggested_backup_name", { compressed = true, password = password })
      or "shizuku-wifi.json.gz"
    local uri = kiri.pick_create_document("application/octet-stream", suggested)
    if uri == nil then
      return
    end
    local res = kiri.await("wifi", "export_backup", {
      uri = uri,
      password = password,
      compressed = true,
    }) or { ok = false }
    if res.ok then
      kiri.toast("Exported " .. tostring(res.count or 0) .. " networks")
    else
      kiri.toast(kiri.i18n("wifi_backup_unwritable"))
    end
  end)
end

local function import_from_uri(uri, password)
  kiri.spawn(function()
    local res = kiri.await("wifi", "import_backup", { uri = uri, password = password }) or { status = "unreadable" }
    if res.status == "needs_password" then
      local s = kiri.state()
      s.dialog = { kind = "import_password", uri = uri }
      kiri.commit(s)
    elseif res.status == "ok" then
      kiri.toast("Imported " .. tostring(res.added or 0) .. " of " .. tostring(res.total or 0) .. " networks")
      refresh()
    else
      kiri.toast(kiri.i18n("wifi_backup_unreadable"))
    end
  end)
end

return {
  init = function()
    refresh()
    return {
      loading = true,
      status = "loading",
      wifi_enabled = true,
      connected = nil,
      networks = {},
      revealed = {},
      query = "",
      search_open = false,
      dialog = nil,
    }
  end,

  update = function(state, event)
    if event.type == "resume" or (event.type == "click" and event.id == "refresh") then
      refresh()
      return state
    end

    if event.type == "change" then
      if event.id == "search" then
        state.query = tostring(event.value or "")
      elseif event.id == "export_pw:confirm" then
        state.dialog = nil
        export_with_password(tostring(event.value or ""))
      elseif event.id == "import_pw:confirm" then
        local uri = state.dialog and state.dialog.uri or nil
        state.dialog = nil
        if uri ~= nil then
          import_from_uri(uri, tostring(event.value or ""))
        end
      end
      return state
    end

    if event.type == "click" then
      local id = event.id
      if id == "search_toggle" then
        state.search_open = not state.search_open
        if not state.search_open then
          state.query = ""
        end
      elseif id == "export" then
        state.dialog = { kind = "export_password" }
      elseif id == "import" then
        kiri.spawn(function()
          local uri = kiri.pick_open_document({ "*/*" })
          if uri ~= nil then
            import_from_uri(uri, nil)
          end
        end)
      elseif id == "forget_all" then
        state.dialog = { kind = "forget_all" }
      elseif
        id == "export_pw:dismiss"
        or id == "import_pw:dismiss"
        or id == "forget:dismiss"
        or id == "forget_all:dismiss"
      then
        state.dialog = nil
      elseif id == "forget_all:confirm" then
        state.dialog = nil
        kiri.spawn(function()
          local res = kiri.await("wifi", "forget_all", {}) or { ok = false }
          if res.ok then
            kiri.toast("Forgot " .. tostring(res.count or 0) .. " networks")
            refresh()
          else
            kiri.toast(kiri.i18n("wifi_passwords_action_failed"))
          end
        end)
      elseif id == "forget:confirm" then
        local ssid = state.dialog and state.dialog.ssid or nil
        state.dialog = nil
        if ssid ~= nil then
          kiri.spawn(function()
            local ok = kiri.await("wifi", "forget", { ssid = ssid }) == true
            if ok then
              kiri.toast(kiri.i18n("wifi_passwords_forgot", ssid))
              refresh()
            else
              kiri.toast(kiri.i18n("wifi_passwords_action_failed"))
            end
          end)
        end
      elseif type(id) == "string" and string.sub(id, 1, 7) == "reveal:" then
        local ssid = string.sub(id, 8)
        state.revealed[ssid] = not state.revealed[ssid] and true or nil
      elseif type(id) == "string" and string.sub(id, 1, 5) == "copy:" then
        local ssid = string.sub(id, 6)
        for _, net in ipairs(state.networks) do
          if net.ssid == ssid and net.password ~= "" then
            kiri.clipboard_copy(net.password, true)
            kiri.toast("Copied password")
          end
        end
      elseif type(id) == "string" and string.sub(id, 1, 8) == "connect:" then
        local ssid = string.sub(id, 9)
        for _, net in ipairs(state.networks) do
          if net.ssid == ssid then
            kiri.spawn(function()
              local res = kiri.await("wifi", "connect", {
                ssid = net.ssid,
                security = net.security,
                password = net.password,
              }) or { result = "failed" }
              if res.result == "connected" then
                kiri.toast(kiri.i18n("wifi_passwords_connected_toast", net.ssid))
                refresh()
              elseif res.result == "radio_off" then
                kiri.toast(kiri.i18n("wifi_passwords_wifi_off"))
              else
                kiri.toast(kiri.i18n("wifi_passwords_action_failed"))
              end
            end)
          end
        end
      elseif type(id) == "string" and string.sub(id, 1, 7) == "forget:" then
        state.dialog = { kind = "forget", ssid = string.sub(id, 8) }
      end
    end
    return state
  end,

  view = function(state)
    local shown = shown_networks(state)
    local items = {}

    if state.status == "no_shizuku" then
      items[#items + 1] = ui.note({ text = kiri.i18n("wifi_passwords_needs_shizuku"), error = true })
    elseif state.status == "failed" then
      items[#items + 1] = ui.note({ text = kiri.i18n("wifi_passwords_failed"), error = true })
    elseif not state.wifi_enabled then
      items[#items + 1] = ui.note({ text = kiri.i18n("wifi_passwords_wifi_off_hint") })
    end

    if state.loading then
      items[#items + 1] = ui.loading({})
    elseif state.status == "ok" and #(state.networks or {}) == 0 then
      items[#items + 1] = ui.empty({ text = kiri.i18n("wifi_passwords_empty") })
    elseif state.status == "ok" and #shown == 0 then
      items[#items + 1] = ui.empty({ text = kiri.i18n("wifi_passwords_no_match") })
    else
      for _, net in ipairs(shown) do
        local is_revealed = state.revealed[net.ssid] == true
        local has_pw = net.password ~= nil and net.password ~= ""
        local pw_text = not has_pw and kiri.i18n("wifi_passwords_none")
          or (is_revealed and net.password or string.rep("•", math.min(#net.password, 12)))
        local subtitle = net.security
        if state.connected == net.ssid then
          subtitle = subtitle .. " · " .. kiri.i18n("wifi_passwords_connected")
        end
        local actions = {}
        if has_pw then
          actions[#actions + 1] = ui.button({
            id = "reveal:" .. net.ssid,
            label = is_revealed and kiri.i18n("wifi_passwords_hide") or kiri.i18n("wifi_passwords_show"),
            quiet = true,
          })
          actions[#actions + 1] = ui.button({
            id = "copy:" .. net.ssid,
            label = kiri.i18n("wifi_passwords_copy"),
            quiet = true,
          })
        end
        actions[#actions + 1] = ui.button({
          id = "connect:" .. net.ssid,
          label = "Connect",
          quiet = true,
          enabled = state.wifi_enabled,
        })
        actions[#actions + 1] = ui.button({
          id = "forget:" .. net.ssid,
          label = kiri.i18n("wifi_passwords_forget"),
          quiet = true,
        })
        items[#items + 1] = ui.segmented_card({
          child = ui.column({
            spacing_dp = 6,
            children = {
              ui.list_item({
                icon = "outlined.wifi",
                headline = net.ssid,
                supporting = subtitle,
              }),
              ui.text({ text = pw_text, monospace = has_pw and is_revealed }),
              ui.flow_row({ spacing_dp = 6, children = actions }),
            },
          }),
        })
      end
    end

    local dialog = nil
    if state.dialog ~= nil then
      if state.dialog.kind == "export_password" then
        dialog = ui.name_dialog({
          id = "export_pw",
          title = kiri.i18n("wifi_backup_export"),
          label = kiri.i18n("wifi_backup_password"),
          initial = "",
        })
      elseif state.dialog.kind == "import_password" then
        dialog = ui.name_dialog({
          id = "import_pw",
          title = kiri.i18n("wifi_backup_import"),
          label = kiri.i18n("wifi_backup_password"),
          initial = "",
        })
      elseif state.dialog.kind == "forget" then
        dialog = ui.confirm_dialog({
          id = "forget",
          title = kiri.i18n("wifi_passwords_forget"),
          message = kiri.i18n("wifi_passwords_forget_message", state.dialog.ssid),
          confirm_label = kiri.i18n("wifi_passwords_forget"),
        })
      elseif state.dialog.kind == "forget_all" then
        dialog = ui.confirm_dialog({
          id = "forget_all",
          title = kiri.i18n("wifi_passwords_forget_all"),
          message = kiri.i18n("wifi_passwords_forget_all_message"),
          confirm_label = kiri.i18n("wifi_passwords_forget"),
        })
      end
    end

    return ui.screen({
      top_bar = ui.top_bar({
        title = kiri.i18n("tab_wifi_passwords"),
        back = true,
        refresh = true,
        search_id = "search",
        search_query = state.query,
        search_open = state.search_open,
        search_hint = kiri.i18n("wifi_passwords_search_hint"),
        menu = {
          { id = "export", label = kiri.i18n("wifi_backup_export") },
          { id = "import", label = kiri.i18n("wifi_backup_import") },
          { id = "forget_all", label = kiri.i18n("wifi_passwords_forget_all") },
        },
      }),
      body = ui.list({ spacing_dp = 10, items = items }),
      dialog = dialog,
    })
  end,
}
