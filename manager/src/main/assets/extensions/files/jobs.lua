local ui = kiri.ui
local path_mod = require("path")

local M = {}

M.JobState = kiri.union("FileJobState", {
  Idle = {},
  Running = { "op", "done_count", "total_count", "bytes_done", "bytes_total", "current_name" },
  Conflict = { "op", "source", "dest", "kind", "can_merge" },
  Done = { "op", "changed_count", "skipped_count" },
  Failed = { "op", "message" },
})

function M.idle()
  return M.JobState.Idle()
end

function M.from_wire(res)
  if not res or not res.state or res.state == "idle" then
    return M.JobState.Idle()
  elseif res.state == "running" then
    return M.JobState.Running({
      op = res.op or "copy",
      done_count = res.done_count or 0,
      total_count = res.total_count or 0,
      bytes_done = res.bytes_done or 0,
      bytes_total = res.bytes_total or 0,
      current_name = res.current_name or "",
    })
  elseif res.state == "conflict" then
    return M.JobState.Conflict({
      op = res.op or "copy",
      source = res.source or "",
      dest = res.dest or "",
      kind = res.kind or "file_on_file",
      can_merge = res.can_merge == true,
    })
  elseif res.state == "done" then
    return M.JobState.Done({
      op = res.op or "copy",
      changed_count = res.changed_count or 0,
      skipped_count = res.skipped_count or 0,
    })
  elseif res.state == "failed" then
    return M.JobState.Failed({
      op = res.op or "copy",
      message = res.message or "Operation failed",
    })
  end
  return M.JobState.Idle()
end

local function op_title(op)
  if op == "move" then
    return "Moving"
  elseif op == "delete" then
    return "Deleting"
  end
  return "Copying"
end

function M.render_progress(job_state)
  return kiri.match(job_state, {
    Idle = function()
      return nil
    end,
    Running = function(s)
      local frac = nil
      if s.total_count and s.total_count > 0 then
        frac = s.done_count / s.total_count
      end
      local label = s.current_name ~= "" and s.current_name or "Working..."
      if s.total_count and s.total_count > 0 then
        label = label .. " (" .. s.done_count .. "/" .. s.total_count .. ")"
      end
      return ui.progress_dialog({
        id = "job_dlg",
        title = op_title(s.op),
        message = label,
        fraction = frac,
        cancel_id = "job_cancel",
      })
    end,
    Conflict = function()
      return nil
    end,
    Done = function()
      return nil
    end,
    Failed = function(s)
      return ui.done_dialog({
        id = "job_err_dlg",
        title = op_title(s.op) .. " failed",
        body = path_mod.basename(s.message or ""),
      })
    end,
  })
end

return M
