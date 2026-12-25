// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! Who may call what: what reads the user's clipboard or steers the assistant (which can type
//! and open things) answers GNOME Shell, where the extension runs, and no other program on the bus.

use std::borrow::Cow;
use std::collections::HashMap;

use zbus::message::Header;
use zbus::names::{BusName, InterfaceName};
use zbus::object_server::SignalEmitter;
use zbus::proxy::CacheProperties;
use zbus::zvariant::Value;
use zbus::{Connection, fdo};

const SHELL: &str = "org.gnome.Shell";

/// Refuses the call unless it comes from GNOME Shell.
pub async fn shell_only(connection: &Connection, header: &Header<'_>) -> fdo::Result<()> {
    let sender = header.sender().map(|s| s.as_str().to_owned());
    let shell = shell_owner(connection).await;
    if allowed(sender.as_deref(), shell.as_deref()) {
        Ok(())
    } else {
        Err(fdo::Error::AccessDenied(
            "only GNOME Shell may call this".into(),
        ))
    }
}

/// The unique name GNOME Shell has on the bus, if it runs.
pub async fn shell_owner(connection: &Connection) -> Option<String> {
    let dbus = fdo::DBusProxy::builder(connection)
        .cache_properties(CacheProperties::No)
        .build()
        .await
        .ok()?;
    let owner = dbus
        .get_name_owner(BusName::try_from(SHELL).ok()?)
        .await
        .ok()?;
    Some(owner.as_str().to_owned())
}

/// `PropertiesChanged` for a property only the shell may read, sent to it alone: broadcast, it would hand the value
/// to every program on the bus.
pub async fn tell_shell(emitter: &SignalEmitter<'_>, interface: &'static str, property: &str, value: String) -> zbus::Result<()> {
    let Some(shell) = shell_owner(emitter.connection()).await else {
        return Ok(());
    };
    fdo::Properties::properties_changed(
        &emitter.clone().set_destination(BusName::try_from(shell)?),
        InterfaceName::from_static_str_unchecked(interface),
        HashMap::from([(property, Value::from(value))]),
        Cow::Borrowed(&[]),
    )
    .await
}

/// True when the sender is GNOME Shell's own bus name; no shell or no sender never passes.
fn allowed(sender: Option<&str>, shell: Option<&str>) -> bool {
    matches!((sender, shell), (Some(sender), Some(shell)) if sender == shell)
}

/// A private bus for tests of what only shows with real callers. `None` where `dbus-daemon` is missing.
#[cfg(test)]
pub mod test_bus {
    use std::io::{BufRead, BufReader};
    use std::process::{Child, Command, Stdio};

    use zbus::{Connection, connection};

    /// A session bus of its own, stopped with the test.
    pub struct Bus {
        daemon: Child,
        address: String,
    }

    impl Bus {
        pub fn start() -> Option<Self> {
            let mut daemon = Command::new("dbus-daemon")
                .args(["--session", "--nofork", "--print-address=1"])
                .stdout(Stdio::piped())
                .spawn()
                .ok()?;
            let mut address = String::new();
            BufReader::new(daemon.stdout.take()?)
                .read_line(&mut address)
                .ok()?;
            Some(Self {
                daemon,
                address: address.trim().to_owned(),
            })
        }

        pub async fn connect(&self) -> Connection {
            connection::Builder::address(self.address.as_str())
                .unwrap()
                .build()
                .await
                .unwrap()
        }
    }

    impl Drop for Bus {
        fn drop(&mut self) {
            let _ = self.daemon.kill();
            let _ = self.daemon.wait();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_the_shell_gets_in() {
        assert!(allowed(Some(":1.12"), Some(":1.12")));
        assert!(!allowed(Some(":1.40"), Some(":1.12")));
        // No shell (a test session), or a sender the bus did not name: no.
        assert!(!allowed(Some(":1.40"), None));
        assert!(!allowed(None, Some(":1.12")));
    }
}
