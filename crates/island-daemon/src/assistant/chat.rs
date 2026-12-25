// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! The conversation the island shows: what the user said, the commands that ran, and the answers. Only the
//! current one is kept (chat.json), deleted with the AI's copy at midnight or once quiet as long as Settings says.

use chrono::{Local, TimeZone};
use serde::{Deserialize, Serialize};

/// The island shows this many of the newest messages; older ones are let go.
const SHOWN: usize = 50;

/// Who a message is from; a command is its own kind.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Role {
    User,
    Assistant,
    Command,
}

/// One message, as the island draws it.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Item {
    pub role: Role,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub text: String,
    /// Said rather than typed (the user's own words).
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub spoken: bool,
    /// A command that ran, or was asked for: the command and how it went (done, failed, denied, stopped).
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub command: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub status: String,
    /// When, in milliseconds since 1970.
    pub at: i64,
}

impl Item {
    /// The user's words, typed or spoken.
    pub fn said(text: &str, spoken: bool, at: i64) -> Self {
        Self {
            role: Role::User,
            text: text.to_owned(),
            spoken,
            command: String::new(),
            status: String::new(),
            at,
        }
    }

    /// The AI's reply.
    pub fn answer(text: &str, at: i64) -> Self {
        Self {
            role: Role::Assistant,
            text: text.to_owned(),
            spoken: false,
            command: String::new(),
            status: String::new(),
            at,
        }
    }

    /// A command and how it went.
    pub fn command(command: &str, status: &str, at: i64) -> Self {
        Self {
            role: Role::Command,
            text: String::new(),
            spoken: false,
            command: command.to_owned(),
            status: status.to_owned(),
            at,
        }
    }
}

/// How long a quiet conversation is kept, from Settings ("day", "idle-30m", "idle-2h"); never past midnight.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Keep {
    Day,
    Idle(i64),
}

impl Keep {
    /// Anything not known keeps it for the day.
    pub fn parse(setting: &str) -> Self {
        match setting {
            "idle-30m" => Keep::Idle(30 * 60_000),
            "idle-2h" => Keep::Idle(2 * 3_600_000),
            _ => Keep::Day,
        }
    }
}

/// The current conversation, as saved: its messages, and the AI conversation that goes with it, so a
/// restart of island-daemon resumes it rather than starting over.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct Chat {
    pub items: Vec<Item>,
    /// The AI it is had with ("claude", "codex", "agy") and its id there.
    pub provider: String,
    pub conversation: String,
    /// A file was read or a command ran in it: its AI keeps its web tools off.
    pub offline: bool,
    /// The last time anything was said, in milliseconds since 1970.
    pub last: i64,
}

impl Chat {
    /// Adds a message, letting go of the oldest past `SHOWN`.
    pub fn push(&mut self, item: Item) {
        self.last = self.last.max(item.at);
        self.items.push(item);
        if self.items.len() > SHOWN {
            self.items.drain(..self.items.len() - SHOWN);
        }
    }

    /// Nothing said and no AI conversation to resume.
    pub fn is_empty(&self) -> bool {
        self.items.is_empty() && self.conversation.is_empty()
    }

    /// Whether, at `now` (ms), it has ended: it began on an earlier day, or has been quiet longer than `keep`.
    pub fn expired(&self, now: i64, keep: Keep) -> bool {
        if self.is_empty() {
            return false;
        }
        let day = |ms: i64| {
            Local
                .timestamp_millis_opt(ms)
                .single()
                .map(|time| time.date_naive())
        };
        if day(self.last) != day(now) {
            return true;
        }
        match keep {
            Keep::Day => false,
            Keep::Idle(quiet) => now - self.last > quiet,
        }
    }

    /// The island's view: the messages as JSON.
    pub fn history(&self) -> String {
        serde_json::to_string(&self.items).unwrap_or_else(|_| "[]".into())
    }
}

/// Now, in milliseconds since 1970.
pub fn now_ms() -> i64 {
    Local::now().timestamp_millis()
}

/// `text` with what looks like a secret blanked out (private keys, tokens, passwords in the clear), before
/// it goes to the AI or into the conversation: a command's output can print them.
pub fn mask_secrets(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut in_key = false;
    for line in text.lines() {
        if line.contains("-----BEGIN") && line.contains("PRIVATE KEY") {
            in_key = true;
            out.push_str("[private key hidden]\n");
            continue;
        }
        if in_key {
            in_key = !(line.contains("-----END") && line.contains("PRIVATE KEY"));
            continue;
        }
        out.push_str(&mask_line(line));
        out.push('\n');
    }
    if !text.ends_with('\n') {
        out.pop();
    }
    out
}

/// The names a secret goes by.
const SECRET_KEYS: [&str; 11] = [
    "password",
    "passwd",
    "passphrase",
    "pass",
    "_pwd",
    "secret",
    "token",
    "api_key",
    "apikey",
    "api-key",
    "authorization",
];

/// Where each secret's name ends in `lower` (lowercased text), but for the words that only look like one:
/// "secretary", "secretariat", a count ("Tokens used"), and a "pass" that names no value ("12 tests pass", "compass").
fn key_ends(lower: &str) -> impl Iterator<Item = usize> {
    SECRET_KEYS.iter().flat_map(move |&key| {
        lower
            .match_indices(key)
            .map(move |(at, _)| at + key.len())
            .filter(move |&end| {
                let (before, rest) = (&lower[..end - key.len()], &lower[end..]);
                match key {
                    "secret" => !(rest.starts_with("ary") || rest.starts_with("ari")),
                    "token" => !rest.starts_with("s "),
                    "pass" => names_a_password(before, rest),
                    _ => true,
                }
            })
    })
}

/// Whether the "pass" between `before` and `rest` is a password's name: `DB_PASS=x`, `"pass": "x"`, `--sftp-pass x`, or a
/// table's `db_pass`.
fn names_a_password(before: &str, rest: &str) -> bool {
    let option = before.rsplit(' ').next().is_some_and(|word| word.starts_with("--"));
    !before.ends_with(|c: char| c.is_ascii_alphabetic())
        && (rest.trim_start_matches(['"', '\'', ' ']).starts_with([':', '='])
            || option && rest.starts_with(' ')
            || rest.is_empty() && before.ends_with(['_', '-']))
}

/// Whether a table (CSV) has a password, secret or token column: its values carry no name on their own lines,
/// so `mask_secrets` cannot find them.
// shortcut: looks for the column names in the first five lines.
pub fn has_secret_column(text: &str) -> bool {
    text.lines().take(5).any(|line| {
        let line = line.to_ascii_lowercase();
        line.contains([',', ';', '\t'])
            && line.split([',', ';', '\t']).any(|field| key_ends(field).next().is_some())
    })
}

/// One line of `mask_secrets`: the value after a secret-sounding key, the logins, and the keys known by their start.
fn mask_line(line: &str) -> String {
    // A unit's processes (`systemctl status`): the programs only, as check.rs has `ps` show them.
    let process = line.split_once("├─").or_else(|| line.split_once("└─")).map_or("", |(_, rest)| rest.trim_start());
    if let Some((pid, command)) = process.split_once(' ')
        && !pid.is_empty()
        && pid.bytes().all(|b| b.is_ascii_digit())
    {
        let program = command.split(' ').next().unwrap_or_default();
        return line[..line.len() - command.len() + program.len()].to_owned();
    }
    // ASCII-only, so offsets in `lower` stay valid in `line` (İ grows when lowercased).
    let lower = line.to_ascii_lowercase();
    // "password=…", "token: …", "Authorization: Bearer …": what follows the first one is hidden.
    // "--password …" too: an option's value may be the next word; so is a setting's ("vnc-password 'x'").
    let cut = key_ends(&lower)
        .filter_map(|end| {
            let option = line[..end].rsplit(' ').next().is_some_and(|word| word.starts_with("--"))
                && line[end..].starts_with(' ')
                || lower[..end].ends_with("password") && line[end..].starts_with(" '");
            let cut = if option { end } else { end + line[end..].find([':', '='])? + 1 };
            (!line[cut..].trim().is_empty()).then_some(cut)
        })
        .min();
    let (line, hidden) = cut.map_or((line, ""), |cut| (line[..cut].trim_end(), " [hidden]"));
    // Keys that announce themselves (GitHub, GitLab, OpenAI, Anthropic, AWS, Slack), wherever they start.
    let outside = |c: char| !c.is_ascii_alphanumeric() && c != '_' && c != '-';
    let mut masked: String = mask_commands(&mask_addresses(line))
        .split_inclusive(outside)
        .map(|word| {
            let token = word.trim_end_matches(outside);
            let known = [
                "ghp_",
                "gho_",
                "ghu_",
                "ghs_",
                "ghr_",
                "github_pat_",
                "glpat-",
                "sk-",
                "xoxa-",
                "xoxb-",
                "xoxp-",
                "AKIA",
                "ASIA",
            ]
            .iter()
            .any(|prefix| token.starts_with(prefix) && token.len() >= 20);
            if known {
                format!("[hidden]{}", &word[token.len()..])
            } else {
                word.to_owned()
            }
        })
        .collect();
    masked.push_str(hidden);
    masked
}

/// `line` without the logins of its addresses: `https://ana:pw@host`, or one long token before the host.
fn mask_addresses(line: &str) -> String {
    let mut parts = line.split("://");
    let mut masked = parts.next().unwrap_or_default().to_owned();
    for part in parts {
        let end = part.find(|c: char| "/?#\"'".contains(c) || c.is_whitespace()).unwrap_or(part.len());
        let login = part[..end].rfind('@').filter(|&at| at >= 20 || part[..at].contains(':'));
        masked.push_str(if login.is_some() { "://[hidden]" } else { "://" });
        masked.push_str(&part[login.unwrap_or(0)..]);
    }
    masked
}

/// `line` without the passwords its commands are given: in a login after `-u` or `--user` (`curl -u ana:pw`), and after
/// `-p` for the programs that take one there (`sshpass -p pw`, `mysql -ppw`).
// shortcut: a word ends at a space, so of a quoted password with one in it only the first word is hidden.
fn mask_commands(line: &str) -> String {
    let (mut option, mut takes_password) = ("", false);
    let words = line.split(' ').map(|word| {
        let program = word.rsplit('/').next().unwrap_or(word);
        takes_password |= ["sshpass", "mysql", "mariadb"].iter().any(|name| program.starts_with(name));
        let (flag, value) = match std::mem::replace(&mut option, word) {
            flag @ ("-u" | "--user" | "-p") => (flag, word),
            _ => ["--user=", "-u", "-p"]
                .into_iter()
                .find_map(|flag| Some((flag, word.strip_prefix(flag)?)))
                .unwrap_or_default(),
        };
        let given = match flag {
            "" => false,
            "-p" => takes_password && !value.is_empty(),
            _ => value.contains(':'),
        };
        if given { format!("{}[hidden]", &word[..word.len() - value.len()]) } else { word.to_owned() }
    });
    words.collect::<Vec<_>>().join(" ")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(day: u32, hour: u32, minute: u32) -> i64 {
        Local
            .with_ymd_and_hms(2026, 10, day, hour, minute, 0)
            .single()
            .unwrap()
            .timestamp_millis()
    }

    #[test]
    fn a_conversation_never_outlives_its_day() {
        let mut chat = Chat::default();
        assert!(!chat.expired(at(23, 12, 0), Keep::Day));
        chat.push(Item::said("halo", false, at(23, 9, 0)));
        assert!(!chat.expired(at(23, 23, 59), Keep::Day));
        assert!(chat.expired(at(24, 0, 1), Keep::Day));
        // Quiet for 31 minutes with the 30-minute setting; 29 is fine.
        assert!(chat.expired(at(23, 9, 31), Keep::parse("idle-30m")));
        assert!(!chat.expired(at(23, 9, 29), Keep::parse("idle-30m")));
        assert!(!chat.expired(at(23, 10, 59), Keep::parse("idle-2h")));
        assert!(chat.expired(at(24, 0, 1), Keep::parse("idle-2h")));
    }

    #[test]
    fn keeps_the_newest_messages() {
        let mut chat = Chat::default();
        for n in 0..SHOWN + 7 {
            chat.push(Item::answer(&n.to_string(), n as i64));
        }
        assert_eq!(chat.items.len(), SHOWN);
        assert_eq!(chat.items[0].text, "7");
        assert_eq!(chat.last, (SHOWN + 6) as i64);
        let json: serde_json::Value = serde_json::from_str(&chat.history()).unwrap();
        assert_eq!(
            json[0],
            serde_json::json!({"role": "assistant", "text": "7", "at": 7})
        );
    }

    #[test]
    fn hides_secrets_in_output() {
        let output = "ok\nexport GITHUB_TOKEN=ghp_abcdefghijklmnopqrstuvwxyz0123\nAuthorization: Bearer abc.def\n\
                      -----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----\nkey sk-ant-api03-abcdefghijklmnop done\npassword: hunter2";
        let masked = mask_secrets(output);
        for secret in ["ghp_abc", "abc.def", "AAAA", "sk-ant", "hunter2"] {
            assert!(!masked.contains(secret), "{secret} left in:\n{masked}");
        }
        assert!(masked.starts_with("ok\n") && masked.contains("[private key hidden]"));
        assert!(masked.contains("key [hidden] done"));
        assert_eq!(
            mask_secrets("Unpacking libreoffice-core ..."),
            "Unpacking libreoffice-core ..."
        );
    }

    #[test]
    fn hides_only_what_follows_a_key_name() {
        for plain in ["Meeting with secretary at 10:30", "Tokens used = 500"] {
            assert_eq!(mask_secrets(plain), plain);
        }
        for secret in [
            "secret_key=abc",
            "\"password\": \"abc\"",
            "passwords are: abc",
            "Password (admin): abc",
            "SecretAccessKey: abc",
            "\"SecretAccessKey\": \"abc\"",
            "clientSecretValue=abc",
            "passwordHash=abc",
            "password2=abc",
            "Your password is: abc",
            "/usr/bin/mysqldump --user app --password abc shop",
            "tool --api-key=abc",
        ] {
            assert!(!mask_secrets(secret).contains("abc"), "{secret}");
        }
        assert!(has_secret_column("My export\nname,login_password\nmail,abc\n"));
        assert!(has_secret_column("user;Client Secret\nana;abc"));
        assert!(!has_secret_column("name,secretary,Tokens used\nana,bo,500"));
        assert!(has_secret_column("host,db_pass\nnas,abc"));
        assert!(!has_secret_column("test,result\nlogin,pass"));
    }

    #[test]
    fn hides_the_passwords_of_command_lines() {
        for (line, masked) in [
            ("mysql -uroot -p<pw> shop", "mysql -uroot -p[hidden] shop"),
            ("COMMAND=/usr/bin/sshpass -p <pw> ssh me@nas", "COMMAND=/usr/bin/sshpass -p [hidden] ssh me@nas"),
            ("curl -u admin:<pw> https://nas.local/api", "curl -u [hidden] https://nas.local/api"),
            ("curl --user=admin:<pw> nas.local", "curl --user=[hidden] nas.local"),
            ("rclone --sftp-pass <pw> ls nas:", "rclone --sftp-pass [hidden]"),
            ("Environment=LANG=C DB_PASS=<pw>", "Environment=LANG=C DB_PASS= [hidden]"),
            ("{\"pass\": \"<pw>\"}", "{\"pass\": [hidden]"),
            ("org.gnome.Vino vnc-password '<pw>'", "org.gnome.Vino vnc-password [hidden]"),
            ("open postgres://ana:<pw>@db:5432/shop", "open postgres://[hidden]@db:5432/shop"),
            ("curl -u ana:<pw> -H 'Authorization: Basic x'", "curl -u [hidden] -H 'Authorization: [hidden]"),
            // A unit's processes, in `systemctl status`.
            ("     ├─ 812 /usr/bin/backup --to <pw>", "     ├─ 812 /usr/bin/backup"),
        ] {
            // (put together here: a scanner of the repository takes a whole one for a real login)
            assert_eq!(mask_secrets(&line.replace("<pw>", "Hunter2")), masked);
        }
        for plain in [
            "docker run -p 3306:3306 mysql:8",
            "12 tests pass",
            "compass: north, bypass=1",
            "origin ssh://git@example.com/a.git (fetch)",
            "https://example.com/a:b@c",
            "     ├─app.slice",
            "SyntaxError: Unexpected token '<' at line 3",
            "{\"url\":\"https://example.com\",\"mail\":\"ana@example.com\"}",
        ] {
            assert_eq!(mask_secrets(plain), plain);
        }
    }

    #[test]
    fn hides_known_keys_wherever_they_start() {
        // Built at run time: a literal in the shape of a real key would trip a secret scanner on push.
        for prefix in ["ghp_", "ghs_", "github_pat_", "glpat-", "sk-"] {
            let key = format!("{prefix}{}", "FAKE".repeat(5));
            assert_eq!(mask_secrets(&format!("open(\"{key}\")")), "open(\"[hidden]\")");
        }
        let key = "f4ke".repeat(10);
        assert_eq!(mask_secrets(&format!("https://{key}@example.com/a.git")), "https://[hidden]@example.com/a.git");
        assert_eq!(mask_secrets("task-force-with-a-long-name"), "task-force-with-a-long-name");
    }

    #[test]
    fn hides_secrets_after_letters_that_grow_when_lowercased() {
        assert_eq!(mask_secrets("İİİİİİİİtoken"), "İİİİİİİİtoken");
        assert_eq!(
            mask_secrets("İstanbul token: abc"),
            "İstanbul token: [hidden]"
        );
        assert_eq!(
            mask_secrets("ẞ \u{212A}EY Password=x"),
            "ẞ \u{212A}EY Password= [hidden]"
        );
    }
}
