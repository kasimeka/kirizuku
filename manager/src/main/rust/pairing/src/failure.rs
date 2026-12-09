//! Why a pairing native failed. Java is told only that it did (0, false or null); the reason goes to the
//! `pairing_native` record.

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Failure {
    TooManyPairings,
    PasswordTooLong,
    ContextNotMade,
    MessageNotMade,
    MessageTooLong,
    MessageNotProcessed,
    KeyNotDerived,
    CipherNotMade,
    InputTooLong,
    NotEncrypted,
    NotDecrypted,
    NotRunning,
    OutOfOrder,
}

impl Failure {
    /// Every failure, in declaration order, which kirizuku's `PairingNativeWhat` mirrors.
    #[cfg(test)]
    pub const ALL: [Self; 13] = [
        Self::TooManyPairings,
        Self::PasswordTooLong,
        Self::ContextNotMade,
        Self::MessageNotMade,
        Self::MessageTooLong,
        Self::MessageNotProcessed,
        Self::KeyNotDerived,
        Self::CipherNotMade,
        Self::InputTooLong,
        Self::NotEncrypted,
        Self::NotDecrypted,
        Self::NotRunning,
        Self::OutOfOrder,
    ];

    /// Its name in the record's `what`.
    pub const fn name(self) -> &'static str {
        match self {
            Self::TooManyPairings => "too_many_pairings",
            Self::PasswordTooLong => "password_too_long",
            Self::ContextNotMade => "context_not_made",
            Self::MessageNotMade => "message_not_made",
            Self::MessageTooLong => "message_too_long",
            Self::MessageNotProcessed => "message_not_processed",
            Self::KeyNotDerived => "key_not_derived",
            Self::CipherNotMade => "cipher_not_made",
            Self::InputTooLong => "input_too_long",
            Self::NotEncrypted => "not_encrypted",
            Self::NotDecrypted => "not_decrypted",
            Self::NotRunning => "not_running",
            Self::OutOfOrder => "out_of_order",
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A failure's place in [`Failure::ALL`]: a new failure fails to compile here until it is listed.
    const fn place(failure: Failure) -> usize {
        match failure {
            Failure::TooManyPairings => 0,
            Failure::PasswordTooLong => 1,
            Failure::ContextNotMade => 2,
            Failure::MessageNotMade => 3,
            Failure::MessageTooLong => 4,
            Failure::MessageNotProcessed => 5,
            Failure::KeyNotDerived => 6,
            Failure::CipherNotMade => 7,
            Failure::InputTooLong => 8,
            Failure::NotEncrypted => 9,
            Failure::NotDecrypted => 10,
            Failure::NotRunning => 11,
            Failure::OutOfOrder => 12,
        }
    }

    #[test]
    fn every_failure_is_listed_once_in_order() {
        for (index, failure) in Failure::ALL.into_iter().enumerate() {
            assert_eq!(place(failure), index);
        }
    }
}
