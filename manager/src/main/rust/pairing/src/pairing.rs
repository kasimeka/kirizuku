//! The running pairings, by the handle Java holds for each: its SPAKE2 exchange, then its cipher. A handle is never
//! reused, so one Java destroys twice, or uses after a destroy, reaches nothing.

use core::num::NonZeroU64;

use crate::failure::Failure;
use crate::sys::crypto::{Cipher, Exchange, Message, Role, TAG_LEN};

/// Pairings at once: the notification, the accessibility service and the dialog each run one at a time.
pub const MAX_PAIRINGS: usize = 8;

/// The password Java builds: the six-digit code, then 64 bytes of the TLS connection's key material.
pub const PASSWORD_MAX: usize = 128;

/// adb's peer information, the largest message pairing encrypts (`MAX_PEER_INFO_SIZE` in `AdbPairingClient.kt`).
pub const PEER_INFO_MAX: usize = 8192;

/// The largest message pairing decrypts: peer information and its tag.
pub const SEALED_MAX: usize = PEER_INFO_MAX + TAG_LEN;

/// A pairing's handle, which Java holds as a `long`: positive, so never the 0 that means none was made.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Handle(NonZeroU64);

impl Handle {
    /// A handle Java passed back; none when it cannot be one.
    pub fn of(raw: i64) -> Option<Self> {
        u64::try_from(raw).ok().and_then(NonZeroU64::new).map(Self)
    }

    pub fn raw(self) -> i64 {
        i64::try_from(self.0.get()).expect("handles stay below 2^63")
    }
}

/// The length of a Java array of `len` bytes, when it fits `max`.
pub fn fits(len: i32, max: usize) -> Option<usize> {
    usize::try_from(len).ok().filter(|&len| len <= max)
}

enum Stage {
    Exchanging(Exchange),
    Encrypting(Cipher),
    /// The exchange failed, so nothing but the end is left.
    Spent,
}

struct Pairing {
    handle: Handle,
    message: Message,
    stage: Stage,
}

pub struct Pairings {
    running: [Option<Pairing>; MAX_PAIRINGS],
    /// The last handle given out.
    issued: u64,
}

impl Pairings {
    pub const fn new() -> Self {
        Self { running: [const { None }; MAX_PAIRINGS], issued: 0 }
    }

    pub fn begin(&mut self, role: Role, password: &[u8]) -> Result<Handle, Failure> {
        let free = self.running.iter().position(Option::is_none).ok_or(Failure::TooManyPairings)?;
        let (exchange, message) = Exchange::start(role, password)?;
        self.issued += 1;
        let handle = Handle(NonZeroU64::new(self.issued).expect("handles count from 1"));
        assert!(i64::try_from(self.issued).is_ok(), "handles stay below 2^63");
        self.running[free] = Some(Pairing { handle, message, stage: Stage::Exchanging(exchange) });
        Ok(handle)
    }

    /// The slot holding `handle`'s pairing.
    fn slot(&mut self, handle: Handle) -> Result<&mut Option<Pairing>, Failure> {
        self.running
            .iter_mut()
            .find(|slot| slot.as_ref().is_some_and(|pairing| pairing.handle == handle))
            .ok_or(Failure::NotRunning)
    }

    fn find(&mut self, handle: Handle) -> Result<&mut Pairing, Failure> {
        self.slot(handle)?.as_mut().ok_or(Failure::NotRunning)
    }

    /// This side's SPAKE2 message.
    pub fn message(&mut self, handle: Handle) -> Result<Message, Failure> {
        self.find(handle).map(|pairing| pairing.message)
    }

    /// Ends the exchange with the other side's message; a failure leaves only the end.
    pub fn start_cipher(&mut self, handle: Handle, theirs: &[u8]) -> Result<(), Failure> {
        let pairing = self.find(handle)?;
        let (stage, result) = match core::mem::replace(&mut pairing.stage, Stage::Spent) {
            Stage::Exchanging(exchange) => match exchange.finish(theirs) {
                Ok(cipher) => (Stage::Encrypting(cipher), Ok(())),
                Err(failure) => (Stage::Spent, Err(failure)),
            },
            Stage::Encrypting(cipher) => (Stage::Encrypting(cipher), Err(Failure::OutOfOrder)),
            Stage::Spent => (Stage::Spent, Err(Failure::OutOfOrder)),
        };
        pairing.stage = stage;
        result
    }

    fn cipher(&mut self, handle: Handle) -> Result<&mut Cipher, Failure> {
        match &mut self.find(handle)?.stage {
            Stage::Encrypting(cipher) => Ok(cipher),
            Stage::Exchanging(_) | Stage::Spent => Err(Failure::OutOfOrder),
        }
    }

    /// Encrypts the first `len` bytes of `buffer` in place, and returns the encrypted length.
    pub fn seal(&mut self, handle: Handle, buffer: &mut [u8; SEALED_MAX], len: usize) -> Result<usize, Failure> {
        assert!(len <= PEER_INFO_MAX);
        self.cipher(handle)?.seal(buffer, len)
    }

    /// Decrypts the first `len` bytes of `buffer` in place, and returns the decrypted length.
    pub fn open(&mut self, handle: Handle, buffer: &mut [u8; SEALED_MAX], len: usize) -> Result<usize, Failure> {
        self.cipher(handle)?.open(buffer, len)
    }

    /// Ends the pairing, freeing its exchange or cipher.
    pub fn end(&mut self, handle: Handle) -> Result<(), Failure> {
        *self.slot(handle)? = None;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const CODE: &[u8] = b"123456 and the connection's key material";

    /// A client and a server, each past the exchange with the other's message.
    fn paired(client_password: &[u8], server_password: &[u8]) -> (Pairings, Handle, Handle) {
        let mut pairings = Pairings::new();
        let client = pairings.begin(Role::Client, client_password).expect("a client");
        let server = pairings.begin(Role::Server, server_password).expect("a server");
        let to_server = pairings.message(client).expect("the client's message");
        let to_client = pairings.message(server).expect("the server's message");
        pairings.start_cipher(client, to_client.as_bytes()).expect("the client's cipher");
        pairings.start_cipher(server, to_server.as_bytes()).expect("the server's cipher");
        (pairings, client, server)
    }

    /// `text` sealed by `from` and opened by `to`.
    fn send(pairings: &mut Pairings, from: Handle, to: Handle, text: &[u8]) -> Result<Vec<u8>, Failure> {
        let mut buffer = [0; SEALED_MAX];
        buffer[..text.len()].copy_from_slice(text);
        let sealed = pairings.seal(from, &mut buffer, text.len())?;
        assert_eq!(sealed, text.len() + TAG_LEN);
        let opened = pairings.open(to, &mut buffer, sealed)?;
        Ok(buffer[..opened].to_vec())
    }

    #[test]
    fn the_same_password_pairs_both_ways() {
        let (mut pairings, client, server) = paired(CODE, CODE);
        let peer_info = [7; PEER_INFO_MAX];
        assert_eq!(send(&mut pairings, client, server, &peer_info), Ok(peer_info.to_vec()));
        assert_eq!(send(&mut pairings, server, client, b"theirs"), Ok(b"theirs".to_vec()));
        assert_eq!(send(&mut pairings, client, server, b"and again"), Ok(b"and again".to_vec()));
    }

    #[test]
    fn a_different_password_fails_at_the_cipher() {
        let (mut pairings, client, server) = paired(CODE, b"654321 and the connection's key material");
        assert_eq!(send(&mut pairings, client, server, b"peer info"), Err(Failure::NotDecrypted));
    }

    #[test]
    fn tampered_ciphertext_does_not_open() {
        let (mut pairings, client, server) = paired(CODE, CODE);
        let mut buffer = [0; SEALED_MAX];
        buffer[..4].copy_from_slice(b"text");
        let sealed = pairings.seal(client, &mut buffer, 4).expect("sealed");
        buffer[1] ^= 1;
        assert_eq!(pairings.open(server, &mut buffer, sealed), Err(Failure::NotDecrypted));
    }

    #[test]
    fn a_replayed_message_does_not_open() {
        let (mut pairings, client, server) = paired(CODE, CODE);
        let mut buffer = [0; SEALED_MAX];
        let sealed = pairings.seal(client, &mut buffer, 4).expect("sealed");
        let copy = buffer;
        assert!(pairings.open(server, &mut buffer, sealed).is_ok());
        buffer = copy;
        assert_eq!(pairings.open(server, &mut buffer, sealed), Err(Failure::NotDecrypted));
    }

    #[test]
    fn ending_twice_reaches_nothing_the_second_time() {
        let (mut pairings, client, server) = paired(CODE, CODE);
        assert_eq!(pairings.end(client), Ok(()));
        assert_eq!(pairings.end(client), Err(Failure::NotRunning));
        assert_eq!(pairings.message(client), Err(Failure::NotRunning));
        assert_eq!(pairings.seal(client, &mut [0; SEALED_MAX], 1), Err(Failure::NotRunning));
        assert_eq!(pairings.end(server), Ok(()));
    }

    #[test]
    fn a_pairing_cancelled_before_its_cipher_ends_cleanly() {
        let mut pairings = Pairings::new();
        let client = pairings.begin(Role::Client, CODE).expect("a client");
        assert_eq!(pairings.end(client), Ok(()));
        assert_eq!(pairings.start_cipher(client, &[0; 32]), Err(Failure::NotRunning));
        assert_eq!(pairings.end(client), Err(Failure::NotRunning));
    }

    #[test]
    fn steps_out_of_order_are_refused() {
        let mut pairings = Pairings::new();
        let client = pairings.begin(Role::Client, CODE).expect("a client");
        assert_eq!(pairings.seal(client, &mut [0; SEALED_MAX], 1), Err(Failure::OutOfOrder));
        assert_eq!(pairings.start_cipher(client, &[1; 7]), Err(Failure::MessageNotProcessed));
        assert_eq!(pairings.start_cipher(client, &[1; 32]), Err(Failure::OutOfOrder));
        let (mut pairings, client, _) = paired(CODE, CODE);
        assert_eq!(pairings.start_cipher(client, &[1; 32]), Err(Failure::OutOfOrder));
    }

    #[test]
    fn pairings_are_bounded_and_handles_never_reused() {
        let mut pairings = Pairings::new();
        let handles: Vec<Handle> =
            (0..MAX_PAIRINGS).map(|_| pairings.begin(Role::Client, CODE).expect("room")).collect();
        assert_eq!(pairings.begin(Role::Client, CODE), Err(Failure::TooManyPairings));
        pairings.end(handles[3]).expect("ended");
        let next = pairings.begin(Role::Client, CODE).expect("room again");
        assert!(!handles.contains(&next));
        assert_eq!(pairings.message(handles[3]), Err(Failure::NotRunning));
    }

    #[test]
    fn handles_from_java_are_positive() {
        assert_eq!(Handle::of(0), None);
        assert_eq!(Handle::of(-1), None);
        assert_eq!(Handle::of(5).map(Handle::raw), Some(5));
    }

    #[test]
    fn java_arrays_fit_their_buffers_or_are_refused() {
        assert_eq!(fits(-1, PASSWORD_MAX), None);
        assert_eq!(fits(0, PASSWORD_MAX), Some(0));
        assert_eq!(fits(128, PASSWORD_MAX), Some(PASSWORD_MAX));
        assert_eq!(fits(129, PASSWORD_MAX), None);
        assert_eq!(fits(8208, SEALED_MAX), Some(SEALED_MAX));
        assert_eq!(fits(8209, SEALED_MAX), None);
    }
}
