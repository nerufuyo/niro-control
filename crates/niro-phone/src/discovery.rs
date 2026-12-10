// SPDX-License-Identifier: AGPL-3.0-or-later
// See NOTICE.

//! Finds the phone app's `_niro._tcp` service on this network through Avahi, the desktop's own mDNS
//! daemon (over D-Bus; nothing of ours listens).

use std::time::Duration;

use anyhow::Result;
use futures_util::StreamExt;
use zbus::zvariant::OwnedObjectPath;

pub const SERVICE: &str = "_niro._tcp";

#[derive(Debug, Clone)]
pub struct Service {
    pub name: String,
    pub addr: String,
    pub port: u16,
}

const AVAHI: &str = "org.freedesktop.Avahi";
/// AVAHI_IF_UNSPEC, AVAHI_PROTO_INET: IPv4 on every interface, as Nearside.
const ANY_IF: i32 = -1;
const INET: i32 = 0;

/// The services of `kind` seen within `wait`, resolved to an IPv4 address. Needs avahi-daemon 0.8+.
pub async fn browse(kind: &str, wait: Duration) -> Result<Vec<Service>> {
    let conn = zbus::Connection::system().await?;
    let server = zbus::Proxy::new(&conn, AVAHI, "/", "org.freedesktop.Avahi.Server2").await?;
    // Prepared, subscribed, then started: no service can be announced before we listen.
    let path: OwnedObjectPath = server.call("ServiceBrowserPrepare", &(ANY_IF, INET, kind, "local", 0u32)).await?;
    let browser = zbus::Proxy::new(&conn, AVAHI, path, "org.freedesktop.Avahi.ServiceBrowser").await?;
    let mut items = browser.receive_signal("ItemNew").await?;
    let () = browser.call("Start", &()).await?;
    let mut seen: Vec<(i32, i32, String, String, String)> = Vec::new();
    let _ = tokio::time::timeout(wait, async {
        while let Some(msg) = items.next().await {
            if let Ok((iface, proto, name, ty, domain, _flags)) = msg.body().deserialize::<(i32, i32, String, String, String, u32)>()
                && !seen.iter().any(|s| s.2 == name && s.0 == iface)
            {
                seen.push((iface, proto, name, ty, domain));
            }
        }
    })
    .await;
    let _: zbus::Result<()> = browser.call("Free", &()).await;

    let mut found: Vec<Service> = Vec::new();
    for (iface, proto, name, ty, domain) in seen {
        type Resolved = (i32, i32, String, String, String, String, i32, String, u16, Vec<Vec<u8>>, u32);
        let Ok(r) = server.call::<_, _, Resolved>("ResolveService", &(iface, proto, &name, &ty, &domain, INET, 0u32)).await else {
            continue;
        };
        let service = Service { name, addr: r.7, port: r.8 };
        if !found.iter().any(|f| f.name == service.name && f.addr == service.addr) {
            found.push(service);
        }
    }
    Ok(found)
}
