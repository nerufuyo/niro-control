// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from Nearside (DirectPairingOffer in core/Sources/NearsideCore/DirectChannel.swift). See NOTICE.

//! Pairing without Wireless debugging. The computer shows a code linking to Niro's site with a
//! one-time 128-bit secret and this computer's key in the fragment (never sent to the server); the phone
//! app opens from it, asks the user, and waits ten minutes for this computer only. Each side then proves
//! the secret with an HMAC bound to both keys, and pins the other's key.

use hmac::{Hmac, Mac};
use sha2::Sha256;
use subtle::ConstantTimeEq;

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn unhex(s: &str) -> Option<Vec<u8>> {
    if !s.len().is_multiple_of(2) {
        return None;
    }
    (0..s.len()).step_by(2).map(|i| u8::from_str_radix(s.get(i..i + 2)?, 16).ok()).collect()
}

/// HMAC(secret, "niro-pair-<role>:<phone hex>:<computer hex>"), in hex. `role` is "computer" or "phone".
pub fn proof(secret: &[u8], role: &str, phone: &[u8], computer: &[u8]) -> String {
    let mut mac = Hmac::<Sha256>::new_from_slice(secret).expect("HMAC takes any key");
    mac.update(format!("niro-pair-{role}:{}:{}", hex(phone), hex(computer)).as_bytes());
    hex(&mac.finalize().into_bytes())
}

pub fn same(a: &str, b: &str) -> bool {
    a.as_bytes().ct_eq(b.as_bytes()).into()
}

/// Six digits from this computer's key, shown beside the code and by the phone before Pair: the same on
/// both, and the phone pairs with the computer in front of you, not another one named alike ("fedora").
/// The phone app makes them the same way (PendingPairing.code).
pub fn code(computer: &[u8]) -> String {
    let n = u32::from_be_bytes([computer[0], computer[1], computer[2], computer[3]]) % 1_000_000;
    format!("{:03} {:03}", n / 1000, n % 1000)
}

/// What the QR code shows. The name is percent-encoded as Swift's `.alphanumerics + "-._~"`.
pub fn link(secret: &[u8], computer: &[u8], name: &str) -> String {
    let name: String = name
        .bytes()
        .map(|b| match b {
            b'a'..=b'z' | b'A'..=b'Z' | b'0'..=b'9' | b'-' | b'.' | b'_' | b'~' => (b as char).to_string(),
            _ => format!("%{b:02X}"),
        })
        .collect();
    format!("https://nerufuyo.github.io/niro-control/pair/#s={}&c={}&n={name}", hex(secret), hex(computer))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn proof_matches_the_phone_formula() {
        // Computed independently: Python's hmac over the same string the phone's DirectServer.pair builds.
        let secret: Vec<u8> = (0..16).collect();
        assert_eq!(
            proof(&secret, "computer", &[0xab; 32], &[0xcd; 32]),
            "d8e08a2c0491f91f1b6037c9a0da04e62312229f2d49e486f14c27841460ce6e"
        );
        assert!(same("ab", "ab") && !same("ab", "ac") && !same("ab", "abc"));
    }

    #[test]
    fn the_code_to_compare() {
        assert_eq!(code(&[2; 32]), "686 018", "0x02020202 % 1000000, as the phone app counts it");
        assert_eq!(code(&[0; 32]), "000 000");
    }

    #[test]
    fn link_and_hex() {
        assert_eq!(
            link(&[1, 2], &[0xff], "Niro's PC"),
            "https://nerufuyo.github.io/niro-control/pair/#s=0102&c=ff&n=Niro%27s%20PC"
        );
        assert_eq!(unhex("0aff"), Some(vec![10, 255]));
        assert_eq!(unhex("0g"), None);
        assert_eq!(unhex("abc"), None);
    }
}
