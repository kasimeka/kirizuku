/// The starter's exit codes; their numbers are part of what adb reports, so they never change. The forked child's
/// codes reach kirizuku as the server's exit code in the first seconds' watch.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ExitCode {
    Success,
    /// `/proc/self/exe` could not be read, so neither the APK nor the package is known.
    SelfPath,
    /// The child could not set `CLASSPATH` for `app_process`.
    SetClasspath,
    Fork,
    /// The child could not exec `app_process` in any attempt.
    AppProcess,
    WrongUid,
    ApkPath,
    /// Root could not give up its powers, and the server was asked for without them.
    Drop,
}

impl ExitCode {
    pub const fn code(self) -> i32 {
        match self {
            Self::Success => 0,
            Self::SelfPath => 1,
            Self::SetClasspath => 3,
            Self::Fork => 4,
            Self::AppProcess => 5,
            Self::WrongUid => 6,
            Self::ApkPath => 7,
            Self::Drop => 8,
        }
    }

    /// The name a `starter_run` record gives it.
    pub const fn name(self) -> &'static str {
        match self {
            Self::Success => "success",
            Self::SelfPath => "self_path",
            Self::SetClasspath => "set_classpath",
            Self::Fork => "fork",
            Self::AppProcess => "app_process",
            Self::WrongUid => "wrong_uid",
            Self::ApkPath => "apk_path",
            Self::Drop => "drop",
        }
    }
}

#[cfg(test)]
mod tests {
    use super::ExitCode;

    #[test]
    fn every_exit_code_keeps_its_number() {
        let codes = [
            (ExitCode::Success, 0),
            (ExitCode::SelfPath, 1),
            (ExitCode::SetClasspath, 3),
            (ExitCode::Fork, 4),
            (ExitCode::AppProcess, 5),
            (ExitCode::WrongUid, 6),
            (ExitCode::ApkPath, 7),
            (ExitCode::Drop, 8),
        ];
        for (exit, code) in codes {
            assert_eq!(exit.code(), code, "{exit:?}");
        }
    }
}
