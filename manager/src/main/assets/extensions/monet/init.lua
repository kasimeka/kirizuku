local ui = kiri.ui
local color = require("lib.color")
local t = require("strings")

local function format_applied(res)
  if res.source == "unavailable" then
    return t("monet_unavailable")
  elseif res.source == "absent" then
    return t("monet_not_set")
  elseif res.source == "preset" then
    return "#" .. res.hex .. (res.style and (" · " .. res.style) or "")
  elseif res.source == "wallpaper" then
    return t("monet_home_wallpaper") .. (res.style and (" · " .. res.style) or "")
  end
  return t("monet_unreadable", res.raw)
end

local function apply_notice(result)
  if not result.ok then
    return { text = t("monet_write_failed"), error = true }
  elseif result.value.confirmed then
    return { text = t("monet_applied"), error = false }
  end
  return { text = t("monet_not_confirmed"), error = true }
end

local function refresh_previews()
  kiri.latest("previews", function()
    local shown = kiri.state()
    local styles = kiri.monet.styles { hex = shown.seed_hex, dark = shown.dark }
    local s = kiri.state()
    s.style_cards = kiri.value(styles, {})
    kiri.commit(s)
  end)
end

local function load_state()
  kiri.spawn(function()
    local res = kiri.value(kiri.monet.theme(), { source = "unavailable", dark = false })
    local s = kiri.state()
    s.loading = false
    s.running = res.source ~= "unavailable"
    s.dark = res.dark
    s.applied_text = format_applied(res)
    if not s.chosen then
      local hex = res.hex or "3F51B5"
      local parsed = assert(color.parse_hex(hex) or color.parse_hex("3F51B5"))
      s.seed_hex = parsed.hex
      s.hex_field = parsed.hex
      s.seed_argb = parsed.argb
      s.hue = parsed.hue
      s.saturation = parsed.saturation
      s.value = parsed.value
      s.style = res.style or "TONAL_SPOT"
    end
    kiri.commit(s)
    refresh_previews()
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
      -- Whether the color or the style below is the user's, which the applied theme then leaves alone.
      chosen = false,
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
      state.chosen = true
      if id == "hue" then
        state.hue = tonumber(event.value) or state.hue
        local res = color.from_hsv(state.hue, state.saturation, state.value)
        state.seed_hex = res.hex
        state.hex_field = res.hex
        state.seed_argb = res.argb
        refresh_previews()
      elseif id == "saturation" then
        state.saturation = tonumber(event.value) or state.saturation
        local res = color.from_hsv(state.hue, state.saturation, state.value)
        state.seed_hex = res.hex
        state.hex_field = res.hex
        state.seed_argb = res.argb
        refresh_previews()
      elseif id == "hex_field" then
        state.hex_field = tostring(event.value or "")
        local parsed = color.parse_hex(state.hex_field)
        if parsed ~= nil then
          state.seed_hex = parsed.hex
          state.seed_argb = parsed.argb
          state.hue = parsed.hue
          state.saturation = parsed.saturation
          state.value = parsed.value
          refresh_previews()
        end
      elseif id == "style" then
        state.style = tostring(event.value or "TONAL_SPOT")
        refresh_previews()
      end
      return state
    end

    if event.type == "click" then
      local id = event.id
      if id == "from_wallpaper" and not state.busy then
        state.busy = true
        kiri.spawn(function()
          local found = kiri.value(kiri.monet.wallpaper_seed())
          local s = kiri.state()
          s.busy = false
          if found then
            local parsed = color.parse_hex(found.hex)
            if parsed ~= nil then
              s.chosen = true
              s.seed_hex = parsed.hex
              s.hex_field = parsed.hex
              s.seed_argb = parsed.argb
              s.hue = parsed.hue
              s.saturation = parsed.saturation
              s.value = parsed.value
            end
            refresh_previews()
            local key = found.source == "system" and "monet_wallpaper_system"
              or "monet_wallpaper_miui"
            s.notice = { text = t(key), error = false }
          else
            s.notice = { text = t("monet_wallpaper_none"), error = true }
          end
          kiri.commit(s)
        end)
      elseif id == "apply" and not state.busy then
        state.busy = true
        local hex = state.seed_hex
        local style = state.style
        kiri.spawn(function()
          local result = kiri.monet.apply_preset { hex = hex, style = style }
          local s = kiri.state()
          s.busy = false
          s.notice = apply_notice(result)
          if not s.notice.error then
            s.applied_text = format_applied { source = "preset", hex = hex, style = style }
          end
          kiri.commit(s)
        end)
      elseif id == "use_wallpaper" and not state.busy then
        state.busy = true
        kiri.spawn(function()
          local result = kiri.monet.apply_wallpaper()
          local s = kiri.state()
          s.busy = false
          s.notice = apply_notice(result)
          if not s.notice.error then s.applied_text = format_applied { source = "wallpaper" } end
          kiri.commit(s)
        end)
      end
    end
    return state
  end,

  view = function(state)
    local items = {
      ui.note { text = t("monet_description") },
    }
    if not state.running and not state.loading then
      items[#items + 1] = ui.note { text = t("monet_needs_shizuku"), error = true }
    end
    items[#items + 1] = ui.segmented_card {
      child = ui.list_item {
        headline = t("monet_applied_now"),
        supporting = state.loading and t("monet_applied_reading") or state.applied_text,
      },
    }

    items[#items + 1] = ui.section_title { text = t("monet_seed") }
    items[#items + 1] = ui.segmented_card {
      child = ui.column {
        spacing_dp = 12,
        children = {
          ui.swatch_strip { argbs = { state.seed_argb }, height_dp = 40, radius_dp = 12 },
          ui.row {
            spacing_dp = 8,
            children = {
              ui.text { text = t("monet_seed"), style = "title_small" },
              ui.text {
                text = "#" .. state.seed_hex,
                style = "body_medium",
                monospace = true,
                muted = true,
              },
            },
          },
          ui.text_field {
            id = "hex_field",
            value = state.hex_field,
            label = t("monet_hex"),
            monospace = true,
            single_line = true,
          },
          ui.slider {
            id = "hue",
            label = t("monet_hue"),
            value = state.hue,
            min = 0,
            max = 359,
          },
          ui.slider {
            id = "saturation",
            label = t("monet_saturation"),
            value = state.saturation,
            min = 0,
            max = 1,
          },
          ui.button {
            id = "from_wallpaper",
            label = t("monet_from_wallpaper"),
            quiet = true,
            enabled = state.running and not state.busy,
          },
        },
      },
    }

    local preview_tones = { "90", "70", "50", "30" }
    local palette_order = { "primary", "secondary", "tertiary", "neutral", "neutral_variant" }
    local cards = {}
    for _, style in ipairs(state.style_cards or {}) do
      local roles = style.roles
      local palettes = style.palettes
      local selected = style.style == state.style
      local card_children = {
        ui.text { text = style.label, style = "label_medium" },
      }
      for _, pname in ipairs(palette_order) do
        local pal = palettes[pname]
        if pal ~= nil then
          local argbs = {}
          for _, tone in ipairs(preview_tones) do
            if pal[tone] ~= nil then argbs[#argbs + 1] = pal[tone] end
          end
          if #argbs > 0 then
            card_children[#card_children + 1] = ui.swatch_strip {
              argbs = argbs,
              height_dp = 10,
              radius_dp = 4,
            }
          end
        end
      end
      card_children[#card_children + 1] = ui.badge {
        text = "Aa",
        bg_argb = roles.primary_container,
        fg_argb = roles.on_primary_container,
        radius_dp = 8,
        full_width = true,
      }
      cards[#cards + 1] = ui.surface {
        id = "style",
        value = style.style,
        selected = selected,
        color_argb = roles.surface_container,
        content_color_argb = roles.on_surface,
        border_color_argb = selected and roles.primary or nil,
        border_width_dp = selected and 2 or 0,
        radius_dp = 12,
        padding_dp = 8,
        child = ui.column {
          spacing_dp = 4,
          children = card_children,
        },
      }
    end
    items[#items + 1] = ui.section_title { text = t("monet_style") }
    items[#items + 1] = ui.grid {
      columns = 3,
      spacing_dp = 8,
      children = cards,
    }

    if state.notice ~= nil then
      items[#items + 1] = ui.note { text = state.notice.text, error = state.notice.error }
    end

    items[#items + 1] = ui.row {
      spacing_dp = 8,
      children = {
        ui.button {
          id = "apply",
          label = t("apply"),
          enabled = state.running and not state.busy,
        },
        ui.button {
          id = "use_wallpaper",
          label = t("monet_use_wallpaper"),
          quiet = true,
          enabled = state.running and not state.busy,
        },
      },
    }

    return ui.screen {
      top_bar = ui.top_bar { title = t("monet_title"), back = true },
      body = ui.list { spacing_dp = 12, items = items },
    }
  end,
}
