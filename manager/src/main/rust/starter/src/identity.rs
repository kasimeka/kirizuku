//! Who runs the starter, and who the server it starts is to be.

use core::ffi::CStr;

use log::Errno;

pub const ROOT_UID: u32 = 0;
pub const SHELL_UID: u32 = 2000;

/// Whom the starter works for: nobody else gives a server powers worth having.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Caller {
    /// `adb shell`.
    Shell,
    /// `su`.
    Root,
}

impl Caller {
    pub const fn of(uid: u32) -> Option<Self> {
        match uid {
            ROOT_UID => Some(Self::Root),
            SHELL_UID => Some(Self::Shell),
            _ => None,
        }
    }
}

/// What the server runs with.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Powers {
    /// What adbd gives a shell, which is also the caller.
    Shell,
    /// The same, for the server that a dropped one leaves its place to when kirizuku is updated.
    ShellFromRoot,
    Root,
    /// Root's starter gives up everything that adbd's shell does not have, before any of the server's code runs.
    DroppedToShell,
}

impl Powers {
    pub const fn of(caller: Caller, drop: bool) -> Self {
        match (caller, drop) {
            (Caller::Shell, false) => Self::Shell,
            (Caller::Shell, true) => Self::ShellFromRoot,
            (Caller::Root, false) => Self::Root,
            (Caller::Root, true) => Self::DroppedToShell,
        }
    }

    /// What the server needs in place of what its starter has: an app's shell keeps its temporary files, here-documents
    /// among them, in the app's own cache. Those of root's go where only root may write, or a process of the shell's
    /// could put other commands in their place.
    pub const fn environment(self) -> &'static [(&'static CStr, &'static CStr)] {
        match self {
            Self::Shell | Self::ShellFromRoot => &[],
            Self::Root => &[(c"TMPDIR", c"/data/local")],
            Self::DroppedToShell => &[
                (c"TMPDIR", c"/data/local/tmp"),
                (c"HOME", c"/"),
                (c"LOGNAME", c"shell"),
                (c"SHELL", c"/bin/sh"),
                (c"USER", c"shell"),
            ],
        }
    }
}

/// The groups adbd gives a shell, by number (`android_filesystem_config.h`): input, log, adb, `sdcard_rw`, `sdcard_r`,
/// `ext_data_rw`, `ext_obb_rw`, `net_bt_admin`, `net_bt`, inet, `net_bw_stats`, readproc, uhid, readtracefs. A group
/// that an older Android does not know gives nothing there.
pub const SHELL_GROUPS: [u32; 14] =
    [1004, 1007, 1011, 1015, 1028, 1078, 1079, 3001, 3002, 3003, 3006, 3009, 3011, 3012];

/// The domain of adbd's shells, as `/proc/self/attr/exec` takes it.
pub const SHELL_CONTEXT: &[u8] = b"u:r:shell:s0";

const CAP_SETGID: u32 = 6;
const CAP_SETUID: u32 = 7;

/// Whether adbd leaves a capability within a shell's reach: only the two that make `run-as` work.
pub const fn shell_may_regain(capability: u32) -> bool {
    matches!(capability, CAP_SETGID | CAP_SETUID)
}

/// The steps of the drop, in their order: each needs what the later ones give up.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DropStep {
    Context,
    BoundingSet,
    Groups,
    Gid,
    Uid,
    Capabilities,
}

impl DropStep {
    const ALL: [Self; 6] = [Self::Context, Self::BoundingSet, Self::Groups, Self::Gid, Self::Uid, Self::Capabilities];

    /// The call behind it, as the starter's record names it.
    pub const fn name(self) -> &'static str {
        match self {
            Self::Context => "setexeccon",
            Self::BoundingSet => "prctl",
            Self::Groups => "setgroups",
            Self::Gid => "setresgid",
            Self::Uid => "setresuid",
            Self::Capabilities => "capset",
        }
    }

    /// Its place in [`Self::ALL`], which is how the child reports it.
    pub fn index(self) -> u32 {
        (0..).zip(Self::ALL).find_map(|(index, step)| (step == self).then_some(index)).expect("ALL has every step")
    }

    pub fn from_index(index: u32) -> Option<Self> {
        Self::ALL.get(usize::try_from(index).ok()?).copied()
    }
}

/// Takes every step of the drop with `take`, up to the first that fails.
pub fn drop_powers(mut take: impl FnMut(DropStep) -> Result<(), Errno>) -> Result<(), (DropStep, Errno)> {
    DropStep::ALL.into_iter().try_for_each(|step| take(step).map_err(|errno| (step, errno)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_root_and_the_shell_may_start_a_server() {
        assert_eq!(Caller::of(0), Some(Caller::Root));
        assert_eq!(Caller::of(2000), Some(Caller::Shell));
        assert_eq!(Caller::of(1000), None);
        assert_eq!(Caller::of(10_123), None);
    }

    #[test]
    fn only_root_drops_and_what_it_started_stays_known() {
        assert_eq!(Powers::of(Caller::Shell, false), Powers::Shell);
        assert_eq!(Powers::of(Caller::Shell, true), Powers::ShellFromRoot);
        assert_eq!(Powers::of(Caller::Root, false), Powers::Root);
        assert_eq!(Powers::of(Caller::Root, true), Powers::DroppedToShell);
    }

    #[test]
    fn the_drop_ends_at_the_step_that_fails() {
        let mut taken = Vec::new();
        let result = drop_powers(|step| {
            taken.push(step);
            if step == DropStep::Groups { Err(Errno(1)) } else { Ok(()) }
        });
        assert_eq!(result, Err((DropStep::Groups, Errno(1))));
        assert_eq!(taken, [DropStep::Context, DropStep::BoundingSet, DropStep::Groups]);
    }

    #[test]
    fn roots_temporary_files_are_out_of_the_shells_reach() {
        let folder =
            |powers: Powers| powers.environment().iter().find(|(name, _)| *name == c"TMPDIR").map(|&(_, at)| at);
        assert_eq!(folder(Powers::Root), Some(c"/data/local"));
        assert_eq!(folder(Powers::DroppedToShell), Some(c"/data/local/tmp"));
        assert_eq!(folder(Powers::Shell), None);
    }

    #[test]
    fn a_step_survives_the_report() {
        for step in DropStep::ALL {
            assert_eq!(DropStep::from_index(step.index()), Some(step));
        }
        assert_eq!(DropStep::from_index(6), None);
    }

    #[test]
    fn a_shell_can_regain_only_what_run_as_needs() {
        assert_eq!((0..64).filter(|&capability| shell_may_regain(capability)).collect::<Vec<_>>(), [6, 7]);
    }
}
