// SPDX-License-Identifier: AGPL-3.0-or-later
// Ported from Nearside (core/Sources/NearsideCore/DirectChannel.swift). See NOTICE.

//! The direct link's frames: a 4-byte big-endian length, a kind byte, then the bytes. Kind 0 is a
//! JSON message; kind 1 is a piece of a file: a 4-byte stream id, then the bytes.

use anyhow::{Result, bail};
use serde_json::Value;

/// A frame may be this big; a longer one ends the connection.
pub const MAX_FRAME: usize = 16 * 1024 * 1024;

#[derive(Debug, PartialEq)]
pub enum Frame {
    Message(Value),
    Data(u32, Vec<u8>),
}

/// A message as a frame; None if it is over `MAX_FRAME`.
pub fn message(msg: &Value) -> Option<Vec<u8>> {
    let json = serde_json::to_vec(msg).ok()?;
    if json.len() > MAX_FRAME {
        return None;
    }
    let mut out = Vec::with_capacity(json.len() + 5);
    out.extend_from_slice(&(json.len() as u32).to_be_bytes());
    out.push(0);
    out.extend_from_slice(&json);
    Some(out)
}

/// A piece of file `stream` as a frame.
pub fn data(stream: u32, bytes: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(bytes.len() + 9);
    out.extend_from_slice(&(bytes.len() as u32 + 4).to_be_bytes());
    out.push(1);
    out.extend_from_slice(&stream.to_be_bytes());
    out.extend_from_slice(bytes);
    out
}

/// Frames out of bytes as they arrive.
#[derive(Default)]
pub struct Reader {
    pending: Vec<u8>,
}

impl Reader {
    /// The whole frames `data` completes. Errors on a frame over `MAX_FRAME`.
    pub fn push(&mut self, data: &[u8]) -> Result<Vec<Frame>> {
        self.pending.extend_from_slice(data);
        let mut frames = Vec::new();
        let mut start = 0;
        while self.pending.len() - start >= 5 {
            let p = &self.pending[start..];
            let length = u32::from_be_bytes([p[0], p[1], p[2], p[3]]) as usize;
            if length > MAX_FRAME {
                bail!("frame of {length} bytes");
            }
            if p.len() < 5 + length {
                break;
            }
            let body = &p[5..5 + length];
            match p[4] {
                // As Nearside: a message that isn't a JSON object is skipped, not fatal.
                0 => {
                    if let Ok(v @ Value::Object(_)) = serde_json::from_slice(body) {
                        frames.push(Frame::Message(v));
                    }
                }
                1 if body.len() >= 4 => {
                    let id = u32::from_be_bytes([body[0], body[1], body[2], body[3]]);
                    frames.push(Frame::Data(id, body[4..].to_vec()));
                }
                _ => {}
            }
            start += 5 + length;
        }
        self.pending.drain(..start);
        Ok(frames)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn round_trip_split_anywhere() {
        let a = message(&json!({"t": "clip", "text": "héllo"})).unwrap();
        let mut b = data(9, &[1, 2, 3]);
        assert_eq!(b, [0, 0, 0, 7, 1, 0, 0, 0, 9, 1, 2, 3]);
        let mut all = a.clone();
        all.append(&mut b);
        for cut in 0..all.len() {
            let mut r = Reader::default();
            let mut got = r.push(&all[..cut]).unwrap();
            got.extend(r.push(&all[cut..]).unwrap());
            assert_eq!(
                got,
                vec![Frame::Message(json!({"t": "clip", "text": "héllo"})), Frame::Data(9, vec![1, 2, 3])]
            );
        }
    }

    #[test]
    fn oversized_frame_fails_and_junk_is_skipped() {
        assert!(Reader::default().push(&[0x01, 0, 0, 1, 0]).is_err());
        let mut junk = vec![0, 0, 0, 2, 0, b'[', b']', 0, 0, 0, 0, 9];
        junk.extend(message(&json!({"t": "x"})).unwrap());
        assert_eq!(Reader::default().push(&junk).unwrap(), vec![Frame::Message(json!({"t": "x"}))]);
    }
}
