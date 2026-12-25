local ui = kiri.ui

local function refresh_previews(state)
  local cards = kiri.call("monet", "preview_styles", {
    seed_argb = state.seed_argb,
    dark = state.dark,
    selected = state.style,
  })
  state.style_cards = cards or {}
end

local function load_state()
  kiri.spawn(function()
    local res = kiri.await("monet", "read_state", {}) or {}
    local s = kiri.state()
    s.loading = false
    s.running = res.running == true
    s.dark = res.dark == true
    s.applied_text = res.applied_text or ""
    s.seed_hex = res.seed_hex or "3F51B5"
    s.hex_field = s.seed_hex
    s.seed_argb = res.seed_argb or 0xFF3F51B5
    s.hue = res.hue or 231
    s.saturation = res.saturation or 0.48
    s.value = res.value or 0.71
    s.style = res.style or "TONAL_SPOT"
    refresh_previews(s)
    kiri.commit(s)
  end)
end

return {
  init = function()
    load_state()
    return {
      loading = true,
      running = false,
      busy = false,
      dark = false,
      applied_text = "",
      notice = nil,
      seed_hex = "3F51B5",
      hex_field = "3F51B5",
      seed_argb = 0xFF3F51B5,
      hue = 231,
      saturation = 0.48,
      value = 0.71,
      style = "TONAL_SPOT",
      style_cards = {},
    }
  end,

  update = function(state, event)
    if event.type == "resume" then
      load_state()
      return state
    end

    if event.type == "change" then
      local id = event.id
      if id == "hue" then
        state.hue = tonumber(event.value) or state.hue
        local res = kiri.call("monet", "from_hsv", {
          hue = state.hue,
          saturation = state.saturation,
          value = state.value,
        })
        if res ~= nil then
          state.seed_hex = res.hex
          state.hex_field = res.hex
          state.seed_argb = res.argb
          refresh_previews(state)
        end
      elseif id == "saturation" then
        state.saturation = tonumber(event.value) or state.saturation
        local res = kiri.call("monet", "from_hsv", {
          hue = state.hue,
          saturation = state.saturation,
          value = state.value,
        })
        if res ~= nil then
          state.seed_hex = res.hex
          state.hex_field = res.hex
          state.seed_argb = res.argb
          refresh_previews(state)
        end
      elseif id == "hex_field" then
        state.hex_field = tostring(event.value or "")
        local parsed = kiri.call("monet", "parse_hex", { hex = state.hex_field })
        if parsed ~= nil then
          state.seed_hex = parsed.hex
          state.seed_argb = parsed.argb
          state.hue = parsed.hue
          state.saturation = parsed.saturation
          state.value = parsed.value
          refresh_previews(state)
        end
      elseif id == "style" then
        state.style = tostring(event.value or "TONAL_SPOT")
        refresh_previews(state)
      end
      return state
    end

    if event.type == "click" then
      local id = event.id
      if id == "from_wallpaper" and not state.busy then
        state.busy = true
        kiri.spawn(function()
          local res = kiri.await("monet", "wallpaper_seed", {}) or { found = false }
          local s = kiri.state()
          s.busy = false
          if res.found then
            s.seed_hex = res.hex
            s.hex_field = res.hex
            s.seed_argb = res.argb
            s.hue = res.hue
            s.saturation = res.saturation
            s.value = res.value
            refresh_previews(s)
            local key = res.source == "system" and "monet_wallpaper_system" or "monet_wallpaper_miui"
            s.notice = { text = kiri.i18n(key), error = false }
          else
            s.notice = { text = kiri.i18n("monet_wallpaper_none"), error = true }
          end
          kiri.commit(s)
        end)
      elseif id == "apply" and not state.busy then
        state.busy = true
        local hex = state.seed_hex
        local style = state.style
        kiri.spawn(function()
          local res = kiri.await("monet", "apply_preset", { hex = hex, style = style }) or { outcome = "write_failed" }
          local s = kiri.state()
          s.busy = false
          if res.applied_text ~= nil then
            s.applied_text = res.applied_text
          end
          if res.outcome == "applied" then
            s.notice = { text = kiri.i18n("monet_applied"), error = false }
          elseif res.outcome == "not_confirmed" then
            s.notice = { text = kiri.i18n("monet_not_confirmed"), error = true }
          else
            s.notice = { text = kiri.i18n("monet_write_failed"), error = true }
          end
          kiri.commit(s)
        end)
      elseif id == "use_wallpaper" and not state.busy then
        state.busy = true
        kiri.spawn(function()
          local res = kiri.await("monet", "apply_wallpaper", {}) or { outcome = "write_failed" }
          local s = kiri.state()
          s.busy = false
          if res.applied_text ~= nil then
            s.applied_text = res.applied_text
          end
          if res.outcome == "applied" then
            s.notice = { text = kiri.i18n("monet_applied"), error = false }
          elseif res.outcome == "not_confirmed" then
            s.notice = { text = kiri.i18n("monet_not_confirmed"), error = true }
          else
            s.notice = { text = kiri.i18n("monet_write_failed"), error = true }
          end
          kiri.commit(s)
        end)
      end
    end
    return state
  end,

  view = function(state)
    local items = {
      ui.note({ text = kiri.i18n("monet_description") }),
    }
    if not state.running and not state.loading then
      items[#items + 1] = ui.note({ text = "Start Shizuku to apply palette settings.", error = true })
    end
    items[#items + 1] = ui.segmented_card({
      child = ui.list_item({
        headline = kiri.i18n("monet_applied_now"),
        supporting = state.loading and kiri.i18n("monet_applied_reading") or state.applied_text,
      }),
    })

    items[#items + 1] = ui.section_title({ text = kiri.i18n("monet_seed") })
    items[#items + 1] = ui.segmented_card({
      child = ui.column({
        spacing_dp = 12,
        children = {
          ui.color_bar({
            label = kiri.i18n("monet_seed"),
            hex = "#" .. state.seed_hex,
            argb = state.seed_argb,
          }),
          ui.text_field({
            id = "hex_field",
            value = state.hex_field,
            label = "Hex (RRGGBB)",
            monospace = true,
            single_line = true,
          }),
          ui.slider({
            id = "hue",
            label = kiri.i18n("monet_hue"),
            value = state.hue,
            min = 0,
            max = 359,
          }),
          ui.slider({
            id = "saturation",
            label = kiri.i18n("monet_saturation"),
            value = state.saturation,
            min = 0,
            max = 1,
          }),
          ui.button({
            id = "from_wallpaper",
            label = kiri.i18n("monet_from_wallpaper"),
            quiet = true,
            enabled = state.running and not state.busy,
          }),
        },
      }),
    })

    items[#items + 1] = ui.section_title({ text = kiri.i18n("monet_style") })
    items[#items + 1] = ui.palette_grid({
      id = "style",
      columns = 3,
      items = state.style_cards,
    })

    if state.notice ~= nil then
      items[#items + 1] = ui.note({ text = state.notice.text, error = state.notice.error })
    end

    items[#items + 1] = ui.row({
      spacing_dp = 8,
      children = {
        ui.button({
          id = "apply",
          label = "Apply",
          enabled = state.running and not state.busy,
        }),
        ui.button({
          id = "use_wallpaper",
          label = kiri.i18n("monet_use_wallpaper"),
          quiet = true,
          enabled = state.running and not state.busy,
        }),
      },
    })

    return ui.screen({
      top_bar = ui.top_bar({ title = kiri.i18n("monet_title"), back = true }),
      body = ui.list({ spacing_dp = 12, items = items }),
    })
  end,
}
