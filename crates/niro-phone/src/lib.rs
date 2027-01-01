// SPDX-License-Identifier: AGPL-3.0-or-later
// See NOTICE.

//! Niro Phone: the computer side of the direct link to the Niro phone app (a port of Nearside), for Linux. It talks to the
//! Niro phone app in android/ (no Wireless debugging needed): TLS 1.3 with both keys pinned, framed
//! JSON messages, found over mDNS.

pub mod discovery;
pub mod files;
pub mod frame;
pub mod link;
pub mod pair;
pub mod relay;
