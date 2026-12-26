local ui = kiri.ui
local t = require("strings")

-- The dropdown value of an option that is not set.
local DEFAULT = ""

local DEXOPT_MODES = {
  { value = DEFAULT, key = "install_dexopt_default" },
  { value = "verify", key = "install_dexopt_verify" },
  { value = "quicken", key = "install_dexopt_quicken" },
  { value = "speed-profile", key = "install_dexopt_speed_profile" },
  { value = "speed", key = "install_dexopt_speed" },
  { value = "everything", key = "install_dexopt_everything" },
}

local SOURCE_PRESETS = {
  { value = DEFAULT, key = "install_source_none" },
  { value = "com.android.vending", key = "install_source_play_store" },
  { value = "com.android.shell", key = "shell" },
  { value = "com.google.android.packageinstaller", key = "install_source_google_package_installer" },
  { value = "com.android.packageinstaller", key = "install_source_aosp_package_installer" },
}

local function save_opts(opts)
  kiri.spawn(function()
    kiri.installer.save_options(opts)
  end)
end

local function inspect_selected(path)
  if not path then
    local st = kiri.state()
    st.inspect = nil
    kiri.commit(st)
    return
  end
  local st0 = kiri.state()
  st0.inspect = { state = "reading" }
  kiri.commit(st0)
  kiri.spawn(function()
    local details = kiri.value(kiri.installer.inspect({ path = path }))
    local st = kiri.state()
    st.inspect = details and { state = "ready", details = details } or { state = "unreadable" }
    st.perms_expanded = false
    kiri.commit(st)
  end)
end

-- What other apps opened with the installer, staged, or what a file manager handed over; nil when neither did.
local function next_packages()
  local opened = kiri.value(kiri.app.opened())
  if not opened then
    return kiri.value(kiri.installer.take_inbox())
  end
  local uris = {}
  for i, file in ipairs(opened.files) do
    uris[i] = file.uri
  end
  local staged = { packages = {}, unread = {} }
  if #uris > 0 then
    local result = kiri.installer.stage({ uris = uris })
    if result.ok then
      staged = result.value
    else
      kiri.toast(result.error.message)
    end
  end
  for _, name in ipairs(opened.refused) do
    staged.unread[#staged.unread + 1] = name
  end
  return staged
end

local function receive_packages()
  kiri.spawn(function()
    local waiting = next_packages()
    if not waiting then
      return
    end
    local st = kiri.state()
    if #waiting.packages > 0 then
      st.packages = waiting.packages
      st.selected_idx = 1
      st.results = {}
    end
    st.unread = waiting.unread
    kiri.commit(st)
    if #waiting.packages > 0 then
      inspect_selected(st.packages[1].path)
    end
  end)
end

local function load_initial()
  kiri.spawn(function()
    local opts = kiri.value(kiri.installer.options())
    local users = kiri.value(kiri.installer.users(), {})
    local app = kiri.value(kiri.app.status(), { state = "absent" })
    local st = kiri.state()
    st.options = opts or st.options
    st.users = users
    st.opens_from_apps = app.state ~= "absent"
    kiri.commit(st)
  end)
  receive_packages()
end

local function open_from_apps(wanted)
  kiri.spawn(function()
    local result = wanted and kiri.app.add() or kiri.app.remove()
    local app = kiri.value(kiri.app.status(), { state = "absent" })
    local st = kiri.state()
    st.opens_from_apps = app.state ~= "absent"
    kiri.commit(st)
    if not result.ok then
      kiri.toast(result.error.message)
    end
  end)
end

local function pick_packages(append)
  kiri.spawn(function()
    local uris = kiri.pick_open_multiple({ "*/*" })
    if not uris or #uris == 0 then
      return
    end
    local result = kiri.installer.stage({ uris = uris })
    if not result.ok then
      kiri.toast(result.error.message)
      return
    end
    local staged = result.value
    local st = kiri.state()
    if append then
      for _, p in ipairs(staged.packages) do
        st.packages[#st.packages + 1] = p
      end
    else
      st.packages = staged.packages
      st.selected_idx = 1
      st.results = {}
    end
    st.unread = staged.unread
    kiri.commit(st)
    if st.packages[st.selected_idx] then
      inspect_selected(st.packages[st.selected_idx].path)
    end
  end)
end

local function poll_install(job_id)
  kiri.spawn(function()
    while true do
      local job = kiri.value(kiri.installer.job({ job = job_id }))
      local st = kiri.state()
      st.running = job ~= nil and job.state == "running"
      st.results = job and job.results or st.results
      kiri.commit(st)
      if not st.running then
        break
      end
      if not kiri.sleep_ms(250) then
        break
      end
    end
  end)
end

local function render_file_card(state)
  if #state.packages == 0 then
    return ui.segmented_card({
      child = ui.column({
        children = {
          ui.text({ text = t("install_no_file") }),
          ui.note({ text = t("install_choose_hint") }),
          ui.button({ id = "pick_replace", label = t("choose"), enabled = not state.running }),
        },
      }),
    })
  end
  local rows = {}
  for i, pkg in ipairs(state.packages) do
    rows[#rows + 1] = ui.list_item({
      id = "select:" .. i,
      headline = pkg.name,
      supporting = pkg.path,
      icon = "outlined.android",
      action_id = "remove:" .. i,
      action_icon = "filled.close",
      action_label = t("intents_remove_app"),
      enabled = not state.running,
    })
  end
  rows[#rows + 1] = ui.row({
    children = {
      ui.button({ id = "pick_replace", label = t("choose"), quiet = true, enabled = not state.running }),
      ui.button({ id = "pick_add", label = t("install_add"), quiet = true, enabled = not state.running }),
    },
  })
  return ui.segmented_column({ items = rows })
end

local function render_details_card(state)
  local ins = state.inspect
  if not ins then
    return nil
  end
  if ins.state == "reading" then
    return ui.segmented_card({
      child = ui.progress({ caption = t("install_details_reading") }),
    })
  elseif ins.state ~= "ready" then
    return ui.segmented_card({
      child = ui.note({ text = t("install_details_unreadable"), error = true }),
    })
  end
  local d = ins.details
  local sdk_line = d.android_name and (tostring(d.target_sdk) .. " · Android " .. d.android_name)
    or tostring(d.target_sdk)
  local installed_text = t("install_details_not_installed")
  local compare_note = t("install_details_not_installed_note")
  if d.installed then
    local installed_code = d.installed.version_code or 0
    installed_text = (d.installed.version_name or "-") .. " (" .. tostring(installed_code) .. ")"
    if d.version_code > installed_code then
      compare_note = t("install_details_update")
    elseif d.version_code < installed_code then
      compare_note = t("install_details_downgrade", installed_text)
    else
      compare_note = t("install_details_same")
    end
  end
  local perms = d.permissions
  local children = {
    ui.text({ text = d.title }),
    ui.note({ text = d.package_name }),
    ui.list_item({
      headline = t("version"),
      trailing_text = (d.version_name or "-") .. " (" .. tostring(d.version_code) .. ")",
    }),
    ui.list_item({ headline = t("target_sdk"), trailing_text = sdk_line }),
    ui.list_item({ headline = t("installed"), supporting = compare_note, trailing_text = installed_text }),
  }
  if #perms > 0 then
    children[#children + 1] = ui.list_item({
      id = "toggle_perms",
      headline = t("install_details_permissions", #perms),
      trailing_chevron = true,
    })
    if state.perms_expanded then
      children[#children + 1] = ui.text({
        text = table.concat(perms, "\n"),
        monospace = true,
        scrollable = true,
      })
    end
  end
  return ui.segmented_column({ items = children })
end

local function user_key(user)
  return user.kind == "one" and tostring(user.id) or user.kind
end

local function user_of(key)
  local id = math.tointeger(tonumber(key))
  if id then
    return { kind = "one", id = id }
  end
  return { kind = key }
end

local function user_label(choice)
  if choice.user.kind == "current" then
    return t("install_user_current")
  elseif choice.user.kind == "all" then
    return t("install_user_all")
  end
  return choice.name or tostring(choice.user.id)
end

local function render_target_card(state)
  local opts = state.options
  local user_opts = {}
  for _, choice in ipairs(state.users) do
    user_opts[#user_opts + 1] = { value = user_key(choice.user), label = user_label(choice) }
  end
  if #user_opts == 0 then
    user_opts = {
      { value = "current", label = t("install_user_current") },
      { value = "all", label = t("install_user_all") },
    }
  end
  local dexopt_opts = {}
  for _, d in ipairs(DEXOPT_MODES) do
    dexopt_opts[#dexopt_opts + 1] = { value = d.value, label = t(d.key) }
  end
  return ui.segmented_card({
    child = ui.column({
      spacing_dp = 12,
      children = {
        ui.dropdown({
          id = "opt_user",
          label = t("install_user"),
          selected = user_key(opts.user),
          options = user_opts,
        }),
        ui.dropdown({
          id = "opt_location",
          label = t("install_location"),
          selected = opts.location,
          options = {
            { value = "auto", label = t("automatic") },
            { value = "internal", label = t("install_location_internal") },
            { value = "shared", label = t("install_location_shared") },
          },
        }),
        ui.dropdown({
          id = "opt_dexopt",
          label = t("install_dexopt"),
          selected = opts.dexopt_filter or DEFAULT,
          options = dexopt_opts,
        }),
      },
    }),
  })
end

local function render_options(state)
  local opts = state.options
  local source_opts = {}
  local matched_preset = false
  for _, preset in ipairs(SOURCE_PRESETS) do
    source_opts[#source_opts + 1] = { value = preset.value, label = t(preset.key) }
    if (opts.installer_package or DEFAULT) == preset.value then
      matched_preset = true
    end
  end
  local selected_source = opts.installer_package or DEFAULT
  if not matched_preset then
    source_opts[#source_opts + 1] = { value = "__custom__", label = selected_source }
    selected_source = "__custom__"
  end
  return {
    ui.segmented_column({
      items = {
        ui.switch({
          id = "opt_replace",
          label = t("install_replace"),
          supporting = t("install_replace_desc"),
          checked = opts.replace == true,
        }),
        ui.switch({
          id = "opt_grant_all",
          label = t("install_grant_all"),
          supporting = t("install_grant_all_desc"),
          checked = opts.grant_all == true,
        }),
        ui.switch({
          id = "opt_allow_test",
          label = t("install_allow_test"),
          supporting = t("install_allow_test_desc"),
          checked = opts.allow_test == true,
        }),
        ui.switch({
          id = "opt_keep_running",
          label = t("install_keep_running"),
          supporting = t("install_keep_running_desc"),
          checked = opts.keep_running == true,
        }),
        ui.switch({
          id = "opt_skip_verification",
          label = t("install_skip_verification"),
          supporting = t("install_skip_verification_desc"),
          checked = opts.skip_verification == true,
        }),
        ui.switch({
          id = "opt_bypass_low_target_sdk",
          label = t("install_bypass_sdk"),
          supporting = t("install_bypass_sdk_desc"),
          checked = opts.bypass_low_target_sdk == true,
        }),
        ui.switch({
          id = "opt_instant",
          label = t("install_instant"),
          supporting = t("install_instant_desc"),
          checked = opts.instant == true,
        }),
        ui.switch({
          id = "opt_rollback",
          label = t("install_rollback"),
          supporting = t("install_rollback_desc"),
          checked = opts.rollback == true,
        }),
        ui.switch({
          id = "opt_ignore_dexopt_profile",
          label = t("install_ignore_dexopt"),
          supporting = t("install_ignore_dexopt_desc"),
          checked = opts.ignore_dexopt_profile == true,
        }),
      },
    }),
    ui.segmented_card({
      child = ui.column({
        spacing_dp = 12,
        children = {
          ui.dropdown({
            id = "opt_source_preset",
            label = t("install_spoof_source"),
            selected = selected_source,
            options = source_opts,
          }),
          ui.text_field({
            id = "opt_installer_package",
            value = opts.installer_package or DEFAULT,
            label = t("install_spoof_source"),
            placeholder = t("install_spoof_source_desc"),
          }),
          ui.text_field({
            id = "opt_referrer",
            value = opts.referrer or "",
            label = t("install_referrer"),
            placeholder = t("install_referrer_desc"),
          }),
        },
      }),
    }),
  }
end

local function set_option(options, key, value)
  if key == "user" then
    options.user = user_of(value)
  elseif key == "dexopt" then
    options.dexopt_filter = value ~= DEFAULT and value or nil
  elseif key == "installer_package" or key == "referrer" then
    options[key] = value ~= "" and value or nil
  else
    options[key] = value
  end
end

return {
  init = function()
    load_initial()
    return {
      packages = {},
      selected_idx = 1,
      unread = {},
      inspect = nil,
      perms_expanded = false,
      options_open = false,
      opens_from_apps = false,
      users = {},
      options = {
        replace = true,
        grant_all = false,
        allow_test = false,
        keep_running = false,
        skip_verification = false,
        bypass_low_target_sdk = false,
        instant = false,
        rollback = false,
        ignore_dexopt_profile = false,
        user = { kind = "current" },
        location = "auto",
      },
      running = false,
      job_id = nil,
      results = {},
    }
  end,

  update = function(state, ev)
    if ev.type == "change" then
      local id = ev.id
      if id == "opt_source_preset" then
        if ev.value ~= "__custom__" then
          state.options.installer_package = ev.value ~= DEFAULT and ev.value or nil
          save_opts(state.options)
        end
      elseif id == "open_from_apps" then
        open_from_apps(ev.value == true)
      elseif id:sub(1, 4) == "opt_" then
        set_option(state.options, id:sub(5), ev.value)
        save_opts(state.options)
      end
      return state
    end

    if ev.type == "resume" and not state.running then
      receive_packages()
      return state
    end

    if ev.type == "click" then
      local id = ev.id
      if id == "pick_replace" then
        pick_packages(false)
      elseif id == "pick_add" then
        pick_packages(true)
      elseif id:sub(1, 7) == "select:" then
        local idx = tonumber(id:sub(8))
        if idx and state.packages[idx] then
          state.selected_idx = idx
          inspect_selected(state.packages[idx].path)
        end
      elseif id:sub(1, 7) == "remove:" then
        local idx = tonumber(id:sub(8))
        if idx and state.packages[idx] then
          table.remove(state.packages, math.tointeger(idx))
          if state.selected_idx > #state.packages then
            state.selected_idx = math.max(1, #state.packages)
          end
          inspect_selected(state.packages[state.selected_idx] and state.packages[state.selected_idx].path or nil)
        end
      elseif id == "toggle_perms" then
        state.perms_expanded = not state.perms_expanded
      elseif id == "toggle_options" then
        state.options_open = not state.options_open
      elseif id == "start_shizuku" then
        kiri.spawn(function()
          kiri.installer.start_server()
        end)
      elseif id == "install_go" then
        if #state.packages > 0 and not state.running then
          state.running = true
          state.results = {}
          local pkgs = state.packages
          local opts = state.options
          kiri.spawn(function()
            local result = kiri.installer.start({ packages = pkgs, options = opts })
            if result.ok then
              local st = kiri.state()
              st.job_id = result.value.job
              kiri.commit(st)
              poll_install(result.value.job)
            else
              kiri.toast(result.error.message)
              local st = kiri.state()
              st.running = false
              kiri.commit(st)
            end
          end)
        end
      elseif id == "install_cancel" and state.job_id then
        local jid = state.job_id
        kiri.spawn(function()
          kiri.installer.cancel({ job = jid })
        end)
      elseif id:sub(1, 5) == "open:" then
        local pkg_name = id:sub(6)
        kiri.spawn(function()
          if not kiri.installer.open_app({ package_name = pkg_name }).ok then
            kiri.toast(t("install_open_failed"))
          end
        end)
      end
    end

    return state
  end,

  view = function(state)
    local shizuku = kiri.shizuku_status()
    local shell_ok = shizuku and shizuku.running == true

    local items = { render_file_card(state), render_target_card(state) }
    if #(state.unread or {}) > 0 then
      items[#items + 1] = ui.note({ text = t("install_unread", table.concat(state.unread, ", ")), error = true })
    end
    local details = render_details_card(state)
    if details then
      items[#items + 1] = details
    end
    items[#items + 1] = ui.segmented_card({
      child = ui.list_item({
        id = "toggle_options",
        headline = t("install_options_heading"),
        trailing_chevron = true,
      }),
    })
    if state.options_open then
      for _, node in ipairs(render_options(state)) do
        items[#items + 1] = node
      end
    end
    items[#items + 1] = ui.segmented_card({
      child = ui.switch({
        id = "open_from_apps",
        label = t("install_from_apps"),
        supporting = t("install_from_apps_desc"),
        checked = state.opens_from_apps,
      }),
    })
    if not shell_ok then
      items[#items + 1] = ui.segmented_card({
        child = ui.column({
          children = {
            ui.note({ text = t("install_needs_shizuku"), error = true }),
            ui.button({ id = "start_shizuku", label = t("start") }),
          },
        }),
      })
    end
    items[#items + 1] = ui.button({
      id = "install_go",
      label = t("install"),
      enabled = #state.packages > 0 and not state.running and shell_ok,
    })
    if state.running then
      items[#items + 1] = ui.segmented_card({
        child = ui.column({
          children = {
            ui.progress({ caption = t("install_running") }),
            ui.button({ id = "install_cancel", label = t("install_cancel"), quiet = true }),
          },
        }),
      })
    end
    for _, res in ipairs(state.results or {}) do
      local installed = res.state == "installed"
      local children = {
        ui.text({ text = res.name }),
        ui.note({
          text = installed and t("install_done") or t("install_failed", res.message),
          error = not installed,
        }),
      }
      if res.can_open and res.package_name then
        children[#children + 1] = ui.button({ id = "open:" .. res.package_name, label = t("install_open") })
      end
      if res.output ~= "" then
        children[#children + 1] = ui.text({ text = res.output, monospace = true, scrollable = true })
      end
      items[#items + 1] = ui.segmented_card({ child = ui.column({ children = children }) })
    end

    return ui.screen({
      top_bar = ui.top_bar({ title = t("tab_install"), back = true }),
      body = ui.list({ items = items, spacing_dp = 13 }),
    })
  end,
}
