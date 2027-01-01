//! `--on-shutdown=<command>`: waits until Android starts to shut the phone down, then becomes `sh -c <command>` as the
//! shell user. Android 17 takes a broadcast receiver from apps alone, which the server is not.

use core::ffi::CStr;

/// What Android's `ShutdownThread` sets before anything else, to `0` or `1` and a reason.
pub const PROPERTY: &CStr = c"sys.shutdown.requested";

/// The command after `--on-shutdown=`, unless it is empty.
pub fn command<'a>(mut args: impl Iterator<Item = &'a CStr>) -> Option<&'a CStr> {
    args.find_map(|arg| {
        let value = arg.to_bytes_with_nul().strip_prefix(b"--on-shutdown=")?;
        CStr::from_bytes_with_nul(value).ok().filter(|value| !value.is_empty())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_command_is_found_with_or_without_it() {
        let args = [c"libshizuku.so", c"--on-shutdown=svc wifi disable"];
        assert_eq!(command(args.into_iter()), Some(c"svc wifi disable"));
        assert_eq!(command([c"libshizuku.so", c"--apk=--on-shutdown=x"].into_iter()), None);
        assert_eq!(command([c"--on-shutdown="].into_iter()), None);
    }
}
