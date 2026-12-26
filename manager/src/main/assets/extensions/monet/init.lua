local ui = kiri.ui
local color = require("lib.color")

local function format_applied(res)
  if res == nil or res.source == "unavailable" then
    return "Unavailable"
  elseif res.source == "absent" then
    return "Not set"
  elseif res.source == "preset" then
    if res.style ~= nil and res.style ~= "" then
      return "#" .. (res.seed_hex or "") .. " · " .. res.style
    end
    return "#" .. (res.seed_hex or "")
  elseif res.source == "wallpaper" then
    if res.style ~= nil and res.style ~= "" then
      return "Home wallpaper · " .. res.style
    end
    return "Home wallpaper"
  elseif res.source == "unreadable" then
    return "Unreadable: " .. tostring(res.raw or "")
  end
  return ""
end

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
    local res = kiri.await("monet", "read_setting", {}) or {}
    local s = kiri.state()
    s.loading = false
    s.running = res.running == true
    s.dark = res.dark == true
    s.applied_text = format_applied(res)
    local hex = res.seed_hex or "3F51B5"
    local parsed = color.parse_hex(hex) or color.parse_hex("3F51B5")
    s.seed_hex = parsed.hex
    s.hex_field = parsed.hex
    s.seed_argb = parsed.argb
    s.hue = parsed.hue
    s.saturation = parsed.saturation
    s.value = parsed.value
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
        local res = color.from_hsv(state.hue, state.saturation, state.value)
        state.seed_hex = res.hex
        state.hex_field = res.hex
        state.seed_argb = res.argb
        refresh_previews(state)
      elseif id == "saturation" then
        state.saturation = tonumber(event.value) or state.saturation
        local res = color.from_hsv(state.hue, state.saturation, state.value)
        state.seed_hex = res.hex
        state.hex_field = res.hex
        state.seed_argb = res.argb
        refresh_previews(state)
      elseif id == "hex_field" then
        state.hex_field = tostring(event.value or "")
        local parsed = color.parse_hex(state.hex_field)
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
            local parsed = color.parse_hex(res.hex)
            if parsed ~= nil then
              s.seed_hex = parsed.hex
              s.hex_field = parsed.hex
              s.seed_argb = parsed.argb
              s.hue = parsed.hue
              s.saturation = parsed.saturation
              s.value = parsed.value
            end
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
          if res.outcome == "applied" then
            s.applied_text = format_applied({ source = "preset", seed_hex = hex, style = style })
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
          if res.outcome == "applied" then
            s.applied_text = format_applied({ source = "wallpaper" })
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
          ui.row({
            spacing_dp = 12,
            children = {
              ui.surface({
                color_argb = state.seed_argb,
                radius_dp = 8,
                padding_dp = 0,
                child = ui.swatch_strip({ argbs = { state.seed_argb }, height_dp = 32, radius_dp = 8 }),
              }),
              ui.column({
                spacing_dp = 2,
                children = {
                  ui.text({ text = kiri.i18n("monet_seed"), style = "title_small" }),
                  ui.text({ text = "#" .. state.seed_hex, style = "body_small", monospace = true, muted = true }),
                },
              }),
            },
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

    local preview_tones = { "90", "70", "50", "30" }
    local palette_order = { "primary", "secondary", "tertiary", "neutral", "neutral_variant" }
    local cards = {}
    for _, style in ipairs(state.style_cards or {}) do
      local roles = style.roles or {}
      local palettes = style.palettes or {}
      local card_children = {
        ui.text({ text = style.label or style.value, style = "label_medium" }),
      }
      for _, pname in ipairs(palette_order) do
        local pal = palettes[pname]
        if pal ~= nil then
          local argbs = {}
          for _, tone in ipairs(preview_tones) do
            if pal[tone] ~= nil then
              argbs[#argbs + 1] = pal[tone]
            end
          end
          if #argbs > 0 then
            card_children[#card_children + 1] = ui.swatch_strip({
              argbs = argbs,
              height_dp = 10,
              radius_dp = 4,
            })
          end
        end
      end
      card_children[#card_children + 1] = ui.badge({
        text = "Aa",
        bg_argb = roles.primary_container,
        fg_argb = roles.on_primary_container,
        radius_dp = 8,
        full_width = true,
      })
      cards[#cards + 1] = ui.surface({
        id = "style",
        value = style.value,
        selected = style.selected == true,
        color_argb = roles.surface_container,
        content_color_argb = roles.on_surface,
        border_color_argb = style.selected == true and roles.primary or nil,
        border_width_dp = style.selected == true and 2 or 0,
        radius_dp = 12,
        padding_dp = 8,
        child = ui.column({
          spacing_dp = 4,
          children = card_children,
        }),
      })
    end
    items[#items + 1] = ui.section_title({ text = kiri.i18n("monet_style") })
    items[#items + 1] = ui.grid({
      columns = 3,
      spacing_dp = 8,
      children = cards,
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
