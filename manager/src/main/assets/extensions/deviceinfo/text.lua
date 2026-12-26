local t = require("strings")

local M = {}

M.MISSING = "—"

local STATUS_KEY = {
  charging = "battery_charging",
  discharging = "battery_discharging",
  full = "battery_full",
  not_charging = "battery_not_charging",
}
local PLUG_KEY = {
  ac = "plug_ac",
  usb = "plug_usb",
  wireless = "plug_wireless",
}
local HEALTH_KEY = {
  good = "battery_health_good",
  overheat = "battery_health_overheat",
  dead = "battery_health_dead",
  over_voltage = "battery_health_over_voltage",
  cold = "battery_health_cold",
  failure = "battery_health_failure",
}

-- The battery statistics write "scrn" and "blue".
local DRAIN_KEY = {
  scrn = "drain_screen",
  screen = "drain_screen",
  cpu = "drain_cpu",
  blue = "drain_bluetooth",
  bluetooth = "drain_bluetooth",
  mobile_radio = "drain_mobile_radio",
  radio = "drain_mobile_radio",
  gnss = "drain_location",
  wifi = "drain_wifi",
  wakelock = "drain_wake_locks",
}

local MB_PER_GB = 1024
local MINUTES_PER_DAY = 24 * 60

function M.status(status)
  local key = STATUS_KEY[status]
  return key and t(key) or M.MISSING
end

function M.plug(plug)
  return t(PLUG_KEY[plug] or "plug_none")
end

function M.health(health)
  local key = HEALTH_KEY[health]
  return key and t(key) or M.MISSING
end

function M.drain_label(component)
  local key = DRAIN_KEY[component]
  return key and t(key) or component:sub(1, 1):upper() .. component:sub(2):gsub("_", " ")
end

function M.number(format, number)
  return number and string.format(format, number) or M.MISSING
end

function M.with_unit(number, unit)
  return number and (tostring(number) .. unit) or M.MISSING
end

function M.celsius(degrees)
  return M.number("%.1f °C", degrees)
end

function M.volts(millivolts)
  return M.number("%.3f V", millivolts and millivolts / 1000)
end

-- One decimal: an idle phone on the charger draws a milliamp or three.
function M.milliamps(microamps)
  return M.number("%.1f mA", microamps and microamps / 1000)
end

function M.gigabytes(megabytes)
  return M.number("%.1f GB", megabytes and megabytes / MB_PER_GB)
end

function M.capacity_range(min_mah, max_mah)
  return min_mah and max_mah and (min_mah .. " – " .. max_mah .. " mAh") or M.MISSING
end

function M.uptime(milliseconds)
  local minutes = milliseconds // 60000
  local days = minutes // MINUTES_PER_DAY
  local hours = minutes % MINUTES_PER_DAY // 60
  local parts = {}
  if days > 0 then
    parts[#parts + 1] = days .. " d"
  end
  if days > 0 or hours > 0 then
    parts[#parts + 1] = hours .. " h"
  end
  parts[#parts + 1] = (minutes % 60) .. " m"
  return table.concat(parts, " ")
end

-- The averages over one, five and fifteen minutes.
function M.load_average(load)
  if #load < 3 then
    return M.MISSING
  end
  return string.format("%.2f / %.2f / %.2f", load[1], load[2], load[3])
end

function M.server(running, uid)
  if not running then
    return t("server_stopped")
  end
  return uid and t("server_running_as", uid) or t("server_running")
end

-- How full something is, from 0 to 1, or nil when that is not known.
function M.share(part, whole)
  if not part or not whole or whole <= 0 then
    return nil
  end
  return math.max(0, math.min(1, part / whole))
end

function M.first(list, count)
  return table.move(list, 1, math.min(#list, count), 1, {})
end

function M.series(history)
  local levels, temperatures = {}, {}
  for _, sample in ipairs(history) do
    levels[#levels + 1] = sample.level
    temperatures[#temperatures + 1] = sample.temperature_c
  end
  return levels, temperatures
end

return M
