local M = {}

local function clamp(x, lo, hi)
  if x < lo then return lo end
  if x > hi then return hi end
  return x
end

function M.hsv_to_rgb(h, s, v)
  h = h % 360
  s = clamp(s, 0, 1)
  v = clamp(v, 0, 1)
  local c = v * s
  local x = c * (1 - math.abs(((h / 60) % 2) - 1))
  local m = v - c
  local r, g, b = 0, 0, 0
  if h < 60 then
    r, g, b = c, x, 0
  elseif h < 120 then
    r, g, b = x, c, 0
  elseif h < 180 then
    r, g, b = 0, c, x
  elseif h < 240 then
    r, g, b = 0, x, c
  elseif h < 300 then
    r, g, b = x, 0, c
  else
    r, g, b = c, 0, x
  end
  return math.floor((r + m) * 255 + 0.5),
    math.floor((g + m) * 255 + 0.5),
    math.floor((b + m) * 255 + 0.5)
end

function M.from_hsv(h, s, v)
  local r, g, b = M.hsv_to_rgb(h, s, v)
  local hex = string.format("%02X%02X%02X", r, g, b)
  local argb = 0xFF000000 | (r << 16) | (g << 8) | b
  return { hex = hex, argb = argb }
end

function M.argb_to_hsv(argb)
  local r = ((argb >> 16) & 0xFF) / 255
  local g = ((argb >> 8) & 0xFF) / 255
  local b = (argb & 0xFF) / 255
  local max_c = math.max(r, g, b)
  local min_c = math.min(r, g, b)
  local delta = max_c - min_c
  local h = 0
  if delta > 0 then
    if max_c == r then
      h = 60 * (((g - b) / delta) % 6)
    elseif max_c == g then
      h = 60 * (((b - r) / delta) + 2)
    else
      h = 60 * (((r - g) / delta) + 4)
    end
  end
  local s = max_c == 0 and 0 or (delta / max_c)
  return h, s, max_c
end

function M.parse_hex(raw)
  local clean = tostring(raw or ""):gsub("^#", ""):gsub("%s+", ""):upper()
  if not clean:match("^[0-9A-F][0-9A-F][0-9A-F][0-9A-F][0-9A-F][0-9A-F]$") then return nil end
  local rgb = tonumber(clean, 16)
  local argb = 0xFF000000 | rgb
  local h, s, v = M.argb_to_hsv(argb)
  return { hex = clean, argb = argb, hue = h, saturation = s, value = v }
end

return M
