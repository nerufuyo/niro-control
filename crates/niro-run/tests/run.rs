// SPDX-License-Identifier: GPL-3.0-or-later

//! The program itself: whatever it runs must not be able to tell, and neither must whoever runs it.

use std::fs::File;
use std::io::{BufRead, BufReader, Read, Write};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::os::unix::net::UnixDatagram;
use std::os::unix::process::{CommandExt, ExitStatusExt};
use std::path::PathBuf;
use std::process::{Child, Command, Output, Stdio};
use std::ptr::null_mut;
use std::time::{Duration, Instant};

const NIRO_RUN: &str = env!("CARGO_BIN_EXE_niro-run");

/// A runtime folder of its own, so no test speaks to the island-daemon of this computer.
struct Folder(PathBuf);

impl Folder {
    fn new(name: &str) -> Self {
        let folder = std::env::temp_dir().join(format!("niro-run-{}-{name}", std::process::id()));
        std::fs::create_dir_all(&folder).unwrap();
        Self(folder)
    }

    /// Stands in for island-daemon.
    fn listen(&self) -> UnixDatagram {
        let socket = UnixDatagram::bind(self.0.join("niro-run.sock")).unwrap();
        socket.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
        socket
    }

    fn command(&self, program: &str) -> Command {
        let mut command = Command::new(program);
        command.env("XDG_RUNTIME_DIR", &self.0);
        command
    }

    fn sh(&self, script: &str) -> Command {
        let mut command = self.command(NIRO_RUN);
        command.args(["sh", "-c", script]);
        command
    }
}

impl Drop for Folder {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

fn heard(socket: &UnixDatagram) -> Vec<String> {
    let mut words = [0; 1024];
    let n = socket.recv(&mut words).unwrap();
    String::from_utf8_lossy(&words[..n]).split('\0').map(str::to_owned).collect()
}

fn send(child: &Child, signal: i32) {
    // SAFETY: a signal to a process this test started and has not waited for.
    assert_eq!(unsafe { libc::kill(child.id() as i32, signal) }, 0);
}

fn all(mut command: Command, input: &[u8]) -> Output {
    let mut child = command.stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped()).spawn().unwrap();
    child.stdin.take().unwrap().write_all(input).unwrap();
    child.wait_with_output().unwrap()
}

#[test]
fn input_output_and_exit_code_pass_and_the_daemon_hears_no_arguments() {
    let folder = Folder::new("pass");
    let daemon = folder.listen();
    let out = all(folder.sh("cat; echo private >&2; exit 7"), b"in\0\xff\n");
    assert_eq!((out.status.code(), &out.stdout[..], &out.stderr[..]), (Some(7), &b"in\0\xff\n"[..], &b"private\n"[..]));
    let (start, end) = (heard(&daemon), heard(&daemon));
    assert_eq!((start[0].as_str(), start[3].as_str(), start.len()), ("run", "sh", 4));
    assert_eq!((end[0].as_str(), &end[1..4], end[4].as_str()), ("end", &start[1..4], "7"));
}

#[test]
fn without_a_daemon_it_runs_all_the_same() {
    let folder = Folder::new("alone");
    assert_eq!(folder.sh("exit 3").status().unwrap().code(), Some(3));
    // One that hangs: its socket is there, full, and never read.
    let stuck = folder.listen();
    let flood = UnixDatagram::unbound().unwrap();
    flood.set_nonblocking(true).unwrap();
    while flood.send_to(b"x", folder.0.join("niro-run.sock")).is_ok() {}
    let since = Instant::now();
    assert_eq!(folder.sh("exit 4").status().unwrap().code(), Some(4));
    assert!(since.elapsed() < Duration::from_secs(2));
    drop(stuck);
    let no_folder = folder.sh("exit 5").env("XDG_RUNTIME_DIR", "/nowhere").status().unwrap();
    assert_eq!(no_folder.code(), Some(5));
}

#[test]
fn a_command_that_is_not_there_says_so_as_a_shell_does() {
    let folder = Folder::new("missing");
    assert_eq!(folder.command(NIRO_RUN).arg("no-such-command").output().unwrap().status.code(), Some(127));
    assert_eq!(folder.command(NIRO_RUN).arg("/etc/hostname").output().unwrap().status.code(), Some(126));
}

#[test]
fn ended_by_a_signal_so_is_niro_run() {
    let folder = Folder::new("signal");
    let daemon = folder.listen();
    for signal in [libc::SIGTERM, libc::SIGKILL, libc::SIGINT] {
        let status = folder.sh(&format!("kill -{signal} $$")).status().unwrap();
        assert_eq!(status.signal(), Some(signal));
        heard(&daemon);
        assert_eq!(heard(&daemon)[4], (128 + signal).to_string());
    }
}

#[test]
fn what_is_sent_to_it_reaches_the_command() {
    let folder = Folder::new("sent");
    let mut child = folder
        .sh("trap 'echo usr' USR1; trap 'echo term; exit 9' TERM; echo ready; while :; do sleep 0.05; done")
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut lines = BufReader::new(child.stdout.take().unwrap()).lines().map(Result::unwrap);
    assert_eq!(lines.next().unwrap(), "ready");
    send(&child, libc::SIGUSR1);
    assert_eq!(lines.next().unwrap(), "usr");
    send(&child, libc::SIGTERM);
    assert_eq!(lines.next().unwrap(), "term");
    assert_eq!(child.wait().unwrap().code(), Some(9));
}

#[test]
fn killed_outright_it_takes_the_command_along() {
    let folder = Folder::new("killed");
    let mut child = folder.sh("echo $$; exec sleep 60").stdout(Stdio::piped()).spawn().unwrap();
    let mut out = BufReader::new(child.stdout.take().unwrap());
    let mut pid = String::new();
    out.read_line(&mut pid).unwrap();
    send(&child, libc::SIGKILL);
    child.wait().unwrap();
    // The pipe ends once the command, which holds its other end, is gone.
    let since = Instant::now();
    out.read_to_string(&mut String::new()).unwrap();
    assert!(since.elapsed() < Duration::from_secs(5), "{pid} still runs");
}

#[test]
fn the_command_finds_its_signals_as_they_were_left() {
    let folder = Folder::new("left");
    let sees = |through: &str| {
        let script = format!("trap '' PIPE HUP; exec {through} grep -E '^Sig(Blk|Ign)' /proc/self/status");
        String::from_utf8(folder.command("sh").args(["-c", &script]).output().unwrap().stdout).unwrap()
    };
    assert_eq!(sees(NIRO_RUN), sees("env"));
}

#[test]
fn a_pipe_the_command_closes_ends_at_once() {
    let folder = Folder::new("pipe");
    let mut child = folder.sh("echo all; exec >&- sleep 4").stdout(Stdio::piped()).spawn().unwrap();
    let since = Instant::now();
    let mut out = String::new();
    child.stdout.take().unwrap().read_to_string(&mut out).unwrap();
    assert_eq!(out, "all\n");
    assert!(since.elapsed() < Duration::from_secs(3));
    send(&child, libc::SIGTERM);
    child.wait().unwrap();
}

#[test]
fn a_script_says_how_far_it_is() {
    let folder = Folder::new("percent");
    let daemon = folder.listen();
    assert!(folder.sh(&format!("{NIRO_RUN} --percent 42")).status().unwrap().success());
    let start = heard(&daemon);
    assert_eq!(heard(&daemon), ["percent", &start[1], "42"]);
    heard(&daemon);
    // Run by itself, the same script has nobody to tell.
    assert!(folder.command(NIRO_RUN).args(["--percent", "42"]).env_remove("NIRO_RUN").status().unwrap().success());
    daemon.set_nonblocking(true).unwrap();
    assert!(daemon.recv(&mut [0; 9]).is_err());
}

/// `script` under niro-run on a terminal of its own; the terminal's other end.
fn on_terminal(folder: &Folder, script: &str) -> (Child, File) {
    let (mut ours, mut theirs) = (0, 0);
    // SAFETY: openpty fills in two descriptors, each owned once from here on.
    let (ours, theirs) = unsafe {
        assert_eq!(libc::openpty(&mut ours, &mut theirs, null_mut(), null_mut(), null_mut()), 0);
        (File::from_raw_fd(ours), OwnedFd::from_raw_fd(theirs))
    };
    let mut command = folder.sh(script);
    command.stdin(theirs.try_clone().unwrap()).stdout(theirs.try_clone().unwrap()).stderr(theirs);
    // SAFETY: only calls that are safe between fork and exec.
    unsafe {
        command.pre_exec(|| {
            libc::setsid();
            libc::ioctl(0, libc::TIOCSCTTY, 0);
            Ok(())
        });
    }
    (command.spawn().unwrap(), ours)
}

#[test]
fn ctrl_c_reaches_the_command_once() {
    let folder = Folder::new("ctrl-c");
    let script = "trap 'n=$((n+1))' INT; echo ready; i=0; while [ $i -lt 12 ]; do sleep 0.05; i=$((i+1)); done; echo \"heard $n\"; exit 6";
    let (mut child, terminal) = on_terminal(&folder, script);
    let mut lines = BufReader::new(terminal.try_clone().unwrap()).lines().map(Result::unwrap);
    assert!(lines.next().unwrap().starts_with("ready"));
    (&terminal).write_all(b"\x03").unwrap();
    assert!(lines.any(|line| line.contains("heard 1")));
    assert_eq!(child.wait().unwrap().code(), Some(6));
}

#[test]
fn ctrl_z_stops_it_and_fg_goes_on() {
    let folder = Folder::new("ctrl-z");
    // (A session's only process group is an orphan, which the terminal's own stop passes by: SIGSTOP, as `kill -STOP` sends.)
    let (mut child, terminal) = on_terminal(&folder, "echo ready; kill -STOP $$; echo back; exit 8");
    let mut lines = BufReader::new(terminal).lines().map(Result::unwrap);
    assert!(lines.next().unwrap().starts_with("ready"));
    let mut status = 0;
    // SAFETY: waits for this test's own child.
    unsafe { libc::waitpid(child.id() as i32, &mut status, libc::WUNTRACED) };
    assert!(libc::WIFSTOPPED(status));
    // As a shell's `fg` does: the whole job goes on.
    // SAFETY: a signal to the group this test made.
    unsafe { libc::killpg(child.id() as i32, libc::SIGCONT) };
    assert!(lines.next().unwrap().starts_with("back"));
    assert_eq!(child.wait().unwrap().code(), Some(8));
}

#[test]
fn it_keeps_the_terminal() {
    let folder = Folder::new("tty");
    let (mut child, terminal) = on_terminal(&folder, "test -t 0 && test -t 1 && test -t 2 && stty size > /dev/null && exit 11");
    assert!(terminal.as_raw_fd() > 2);
    assert_eq!(child.wait().unwrap().code(), Some(11));
}
