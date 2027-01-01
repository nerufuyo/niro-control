// SPDX-License-Identifier: GPL-3.0-or-later

//! niro-run: runs a command as it is and shows it in the island: its name, how long it runs, how it ended, and how far along it
//! is when the command says so.
//!
//! The command keeps the terminal, its input and its output: none of it passes through here. It gets every signal sent to
//! niro-run, and niro-run ends as it ended: with its exit code, or by the same signal. island-daemon is told over a socket that is
//! never waited for (see `tell`), so without it the command runs all the same.
//!
//! What is told is a name, never the arguments, which can hold a password: the program, with the subcommand of a few well-known
//! ones ("cargo build", "npm run dev"), or what `--name` says.

// Rust's own start sets SIGPIPE aside before `main`, and the command would inherit that.
#![cfg_attr(not(test), no_main)]

use std::ffi::{CString, OsStr, OsString};
use std::io::{Error, ErrorKind};
use std::mem::zeroed;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::net::UnixDatagram;
use std::path::{Path, PathBuf};
use std::ptr::null_mut;
use std::time::{SystemTime, UNIX_EPOCH};

#[cfg_attr(test, allow(dead_code))]
const USAGE: &str = "usage: niro-run [--name NAME] COMMAND [ARGS...]
       niro-run --percent N     from inside the command: how far along it is, 0 to 100

Runs COMMAND as it is and shows it in the island: its name, how long it runs and how it ended.
Only the program's name is shown, never its arguments; --name says it in your words.";

/// Set for the command: who `niro-run --percent` inside it speaks for.
const SELF: &str = "NIRO_RUN";
const LONGEST_NAME: usize = 120;

/// Programs whose first word says what they do; of any other only its own name is shown.
const WITH_SUBCOMMAND: [&str; 36] = [
    "apt", "bun", "cargo", "composer", "deno", "dnf", "docker", "dotnet", "flatpak", "flutter", "gh", "git", "go", "gradle", "gradlew",
    "helm", "just", "kubectl", "make", "meson", "mvn", "nix", "npm", "npx", "pip", "pip3", "pnpm", "podman", "poetry", "rustup", "snap",
    "systemctl", "terraform", "uv", "yarn", "zypper",
];
/// Of these, `run` and `compose` say nothing yet: the word after them does.
const WITH_SECOND: [&str; 9] = ["bun", "composer", "deno", "docker", "npm", "pnpm", "podman", "uv", "yarn"];

#[derive(Debug, PartialEq)]
enum Ask {
    Run { name: String, command: Vec<OsString> },
    Percent(u8),
    Help,
    Wrong(String),
}

#[cfg(not(test))]
#[unsafe(no_mangle)]
pub extern "C" fn main(_argc: libc::c_int, _argv: *const *const libc::c_char) -> libc::c_int {
    match ask(std::env::args_os().skip(1).collect()) {
        Ask::Run { name, command } => run(&name, &command),
        Ask::Percent(percent) => {
            // Outside niro-run there is nobody to tell: a script may say it either way.
            if let Ok(pid) = std::env::var(SELF) {
                tell(&["percent", &pid, &percent.to_string()]);
            }
            0
        }
        Ask::Help => {
            println!("{USAGE}");
            0
        }
        Ask::Wrong(why) => {
            eprintln!("niro-run: {why}\n{USAGE}");
            2
        }
    }
}

/// What the arguments ask for. Options end at the first word that is none: the rest is the command's, as it is.
fn ask(args: Vec<OsString>) -> Ask {
    let mut args = args.into_iter().peekable();
    let mut name = None;
    while let Some(option) = args.next_if(|a| a.as_bytes().starts_with(b"-")) {
        match option.to_str() {
            Some("--") => break,
            Some("--help" | "-h") => return Ask::Help,
            Some("--name") => match args.next() {
                Some(said) => name = Some(said.to_string_lossy().into_owned()),
                None => return Ask::Wrong("--name needs a name".into()),
            },
            Some("--percent") => {
                let said = args.next().and_then(|n| n.to_str()?.trim_end_matches('%').parse::<f64>().ok()).filter(|n| n.is_finite());
                return match said {
                    Some(n) => Ask::Percent(n.clamp(0.0, 100.0) as u8),
                    None => Ask::Wrong("--percent needs a number from 0 to 100".into()),
                };
            }
            _ => return Ask::Wrong(format!("unknown option {}", option.to_string_lossy())),
        }
    }
    let command: Vec<OsString> = args.collect();
    if command.is_empty() {
        return Ask::Wrong("no command to run".into());
    }
    let name = name.filter(|n| !n.trim().is_empty()).unwrap_or_else(|| name_of(&command));
    Ask::Run { name: name.chars().take(LONGEST_NAME).collect(), command }
}

/// A command's name with nothing in it that could be private.
fn name_of(command: &[OsString]) -> String {
    let base = |word: &OsStr| Path::new(word).file_name().unwrap_or(word).to_string_lossy().into_owned();
    // A word as subcommands and targets are: no option, path, address or assignment.
    let plain = |word: &&OsString| {
        let bytes = word.as_bytes();
        bytes.len() <= 30 && bytes[..].first().is_some_and(u8::is_ascii_alphabetic) && bytes.iter().all(|b| b.is_ascii_alphanumeric() || b"-_:.".contains(b))
    };
    let mut words = command.iter();
    let mut program = words.next().map(|w| base(w)).unwrap_or_default();
    // What runs, not who runs it.
    if ["sudo", "doas", "nice", "time"].contains(&program.as_str())
        && let Some(next) = words.as_slice().first().filter(|w| !w.as_bytes().starts_with(b"-"))
    {
        program = base(next);
        words.next();
    }
    let mut name = program.clone();
    if WITH_SUBCOMMAND.contains(&program.as_str())
        && let Some(word) = words.next().filter(plain)
    {
        name = format!("{name} {}", word.to_string_lossy());
        if WITH_SECOND.contains(&program.as_str())
            && (word == "run" || word == "compose")
            && let Some(word) = words.next().filter(plain)
        {
            name = format!("{name} {}", word.to_string_lossy());
        }
    }
    name
}

/// Tells island-daemon, which listens on a socket only this user can reach; without it, or with it busy, nothing is told and nothing
/// waits. Words end with a zero byte, which no argument can hold.
fn tell(words: &[&str]) {
    let folder = std::env::var_os("XDG_RUNTIME_DIR").map(PathBuf::from);
    // SAFETY: getuid only returns a number.
    let folder = folder.unwrap_or_else(|| format!("/run/user/{}", unsafe { libc::getuid() }).into());
    if let Ok(socket) = UnixDatagram::unbound()
        && socket.set_nonblocking(true).is_ok()
    {
        let _ = socket.send_to(words.join("\0").as_bytes(), folder.join("niro-run.sock"));
    }
}

/// Runs `command` and returns its exit code; ended by a signal, so does this.
#[cfg_attr(test, allow(dead_code))]
fn run(name: &str, command: &[OsString]) -> i32 {
    let me = std::process::id().to_string();
    let started = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |t| t.as_millis()).to_string();
    // No argument can hold a zero byte.
    let words: Vec<CString> = command.iter().map(|w| CString::new(w.as_bytes()).unwrap_or_default()).collect();
    let mut argv: Vec<*const libc::c_char> = words.iter().map(|w| w.as_ptr()).collect();
    argv.push(std::ptr::null());

    // SAFETY: one thread, so the environment and, after the fork, everything else is this function's alone; every pointer is to a
    // live local.
    unsafe {
        std::env::set_var(SELF, &me);
        // Held from before the fork, so none is lost; the command gets them back as they were.
        let (mut all, mut before): (libc::sigset_t, libc::sigset_t) = (zeroed(), zeroed());
        libc::sigfillset(&mut all);
        libc::sigprocmask(libc::SIG_SETMASK, &all, &mut before);
        let on_child = libc::signal(libc::SIGCHLD, libc::SIG_DFL);

        let child = libc::fork();
        if child <= 0 {
            // Killed outright, niro-run can pass nothing on: the command goes with it. (-1: no room for another process, so the
            // command takes this one's place.)
            if child == 0 {
                libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGKILL);
            }
            libc::signal(libc::SIGCHLD, on_child);
            libc::sigprocmask(libc::SIG_SETMASK, &before, null_mut());
            libc::execvp(argv[0], argv.as_ptr());
            let why = Error::last_os_error();
            eprintln!("niro-run: {}: {why}", command[0].to_string_lossy());
            libc::_exit(if why.kind() == ErrorKind::NotFound { 127 } else { 126 });
        }
        tell(&["run", &me, &started, name]);
        let ended = |code: i32| tell(&["end", &me, &started, name, &code.to_string()]);

        // Open here too, a pipe the command closes early would not end for who reads it.
        let nothing = libc::open(c"/dev/null".as_ptr(), libc::O_RDWR);
        for fd in 0..3 {
            libc::dup2(nothing, fd);
        }
        libc::close_range(3, libc::c_uint::MAX, 0);

        loop {
            let mut about: libc::siginfo_t = zeroed();
            let signal = libc::sigwaitinfo(&all, &mut about);
            if signal > 0 && signal != libc::SIGCHLD {
                // The terminal sends Ctrl+C and the like to the command as well; what `kill` sent here only this has.
                // shortcut: a `kill` to the whole group reaches the command twice, as with sudo or a container's init.
                if about.si_code <= 0 && about.si_pid() != child {
                    libc::kill(child, signal);
                }
                continue;
            }
            let mut status = 0;
            while libc::waitpid(child, &mut status, libc::WNOHANG | libc::WUNTRACED | libc::WCONTINUED) > 0 {
                if libc::WIFEXITED(status) {
                    ended(libc::WEXITSTATUS(status));
                    return libc::WEXITSTATUS(status);
                }
                if libc::WIFSIGNALED(status) {
                    let signal = libc::WTERMSIG(status);
                    ended(128 + signal);
                    // The same way, so a shell or a script sees what it would have seen; the command left the core dump, if any.
                    let none = libc::rlimit { rlim_cur: 0, rlim_max: 0 };
                    libc::setrlimit(libc::RLIMIT_CORE, &none);
                    libc::signal(signal, libc::SIG_DFL);
                    libc::raise(signal);
                    libc::sigprocmask(libc::SIG_SETMASK, &before, null_mut());
                    libc::_exit(128 + signal);
                }
                // Ctrl+Z: the shell watches niro-run, so it has to stop as well. `fg` continues both.
                if libc::WIFSTOPPED(status) {
                    libc::raise(libc::SIGSTOP);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn words(line: &str) -> Vec<OsString> {
        line.split(' ').map(OsString::from).collect()
    }

    #[test]
    fn a_name_holds_nothing_private() {
        for (line, name) in [
            ("make test", "make test"),
            ("/usr/bin/make -j8 test", "make"),
            ("npm run build:prod --with=private", "npm run build:prod"),
            ("docker compose up -d", "docker compose up"),
            ("sudo dnf upgrade", "dnf upgrade"),
            ("sudo -u someone ./deploy.sh", "sudo"),
            ("git push https://private@example.com/x", "git push"),
            ("git https://private@example.com/x", "git"),
            ("cargo run private", "cargo run"),
            ("./backup.sh private", "backup.sh"),
            ("curl private", "curl"),
            ("env WITH=private ./x", "env"),
        ] {
            assert_eq!(name_of(&words(line)), name, "{line}");
        }
    }

    #[test]
    fn options_end_where_the_command_starts() {
        assert_eq!(ask(words("--name Backup rsync --name x")), Ask::Run { name: "Backup".into(), command: words("rsync --name x") });
        assert_eq!(ask(words("-- --odd")), Ask::Run { name: "--odd".into(), command: words("--odd") });
        assert_eq!(ask(words("--percent 41.9")), Ask::Percent(41));
        assert_eq!(ask(words("--percent 300%")), Ask::Percent(100));
        for wrong in ["--percent", "--percent nan", "--name", "--name x", "--nope ls"] {
            assert!(matches!(ask(words(wrong)), Ask::Wrong(_)), "{wrong}");
        }
        assert!(matches!(ask(Vec::new()), Ask::Wrong(_)));
    }
}
