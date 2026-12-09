use core::ffi::CStr;

/// A C string in a fixed buffer of `N` bytes: at most `N - 1` bytes, no NUL among them, and one after them.
#[derive(Clone)]
pub struct CText<const N: usize> {
    buf: [u8; N],
    len: usize,
}

impl<const N: usize> CText<N> {
    /// The parts joined, or none when they hold a NUL or do not fit.
    pub fn concat(parts: &[&[u8]]) -> Option<Self> {
        let mut buf = [0; N];
        let mut len = 0;
        for part in parts {
            let end = len + part.len();
            if end >= N || part.contains(&0) {
                return None;
            }
            buf[len..end].copy_from_slice(part);
            len = end;
        }
        Some(Self { buf, len })
    }

    pub fn as_bytes(&self) -> &[u8] {
        &self.buf[..self.len]
    }

    pub fn as_cstr(&self) -> &CStr {
        // `concat` let no NUL in and left one at `len`.
        CStr::from_bytes_with_nul(&self.buf[..=self.len]).expect("one NUL, at the end")
    }
}

#[cfg(test)]
mod tests {
    use super::CText;

    #[test]
    fn joined_within_the_bound() {
        let text = CText::<8>::concat(&[b"abc", b"def"]).expect("fits");
        assert_eq!(text.as_cstr().to_bytes(), b"abcdef");
        assert!(CText::<8>::concat(&[b"abcd", b"efgh"]).is_none(), "no room for the NUL");
        assert!(CText::<8>::concat(&[b"a\0b"]).is_none());
        assert_eq!(CText::<8>::concat(&[]).expect("empty fits").as_bytes(), b"");
    }
}
