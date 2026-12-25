// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

//! What a session is called in its own AI, for where there is no terminal to tell two of them apart by (the Niro Device). Read
//! from what each AI keeps itself, when one reports: the hooks do not say it.

use std::io::{Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::time::Duration;

use serde_json::Value;

use crate::assistant::Provider;

/// The end of a file that is searched: Claude Code writes the title again every few turns.
const TAIL: u64 = 1024 * 1024;
/// `opencode export` takes about a second.
const EXPORT: Duration = Duration::from_secs(8);

#[derive(Debug, Default, PartialEq)]
pub struct Session {
    /// "" when the AI has given it none.
    pub name: String,
    /// What it said last, where its hook does not tell (opencode).
    pub said: String,
    /// The model behind it (opencode runs many).
    pub model: String,
}

/// Looks up the session `id` of `provider`.
pub async fn look(provider: &str, id: &str) -> Session {
    // It becomes part of a path and an argument.
    if id.is_empty() || id.starts_with('-') || !id.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_')) {
        return Session::default();
    }
    let id = id.to_owned();
    let read = |name: Box<dyn FnOnce() -> Option<String> + Send>| async {
        let name = tokio::task::spawn_blocking(name).await.ok().flatten().unwrap_or_default();
        Session { name, ..Session::default() }
    };
    match provider {
        "claude" => read(Box::new(move || claude(&crate::assistant::claude_config_dir().join("projects"), &id))).await,
        "codex" => read(Box::new(move || codex(&crate::usage::codex_homes(), &id))).await,
        "opencode" => opencode(&id).await.unwrap_or_default(),
        _ => Session::default(),
    }
}

/// The last lines of the file at `path`.
fn tail(path: &Path) -> Option<String> {
    let mut file = std::fs::File::open(path).ok()?;
    let start = file.metadata().ok()?.len().saturating_sub(TAIL);
    file.seek(SeekFrom::Start(start)).ok()?;
    let mut bytes = Vec::new();
    file.take(TAIL).read_to_end(&mut bytes).ok()?;
    Some(String::from_utf8_lossy(&bytes).into_owned())
}

fn text(value: &Value) -> Option<String> {
    value.as_str().map(str::trim).filter(|text| !text.is_empty()).map(str::to_owned)
}

/// The name the user gave it, else the one Claude Code did, in its transcript.
fn claude(projects: &Path, id: &str) -> Option<String> {
    let file = format!("{id}.jsonl");
    let transcript = std::fs::read_dir(projects).ok()?.flatten().map(|dir| dir.path().join(&file)).find(|path| path.is_file())?;
    let lines = tail(&transcript)?;
    let titles = || lines.lines().rev().filter(|line| line.contains("-title\"")).filter_map(|line| serde_json::from_str::<Value>(line).ok());
    let named = |kind: &str, key: &str| titles().filter(|line| line["type"] == kind).find_map(|line| text(&line[key]));
    named("custom-title", "customTitle").or_else(|| named("ai-title", "aiTitle"))
}

/// Its name in the list Codex keeps in each of its homes.
fn codex(homes: &[PathBuf], id: &str) -> Option<String> {
    homes.iter().find_map(|home| {
        tail(&home.join("session_index.jsonl"))?
            .lines()
            .rev()
            .filter(|line| line.contains(id))
            .filter_map(|line| serde_json::from_str::<Value>(line).ok())
            .filter(|line| line["id"] == id)
            .find_map(|line| text(&line["thread_name"]))
    })
}

async fn opencode(id: &str) -> Option<Session> {
    let mut export = tokio::process::Command::new(Provider::Opencode.program()?);
    export.args(["export", id]).stdin(std::process::Stdio::null()).stderr(std::process::Stdio::null()).kill_on_drop(true);
    let output = tokio::time::timeout(EXPORT, export.output()).await.ok()?.ok()?;
    exported(&serde_json::from_slice(&output.stdout).ok()?)
}

fn exported(session: &Value) -> Option<Session> {
    let last = session["messages"].as_array()?.iter().rev().find(|message| message["info"]["role"] == "assistant");
    let said = last
        .and_then(|message| message["parts"].as_array())
        .into_iter()
        .flatten()
        .filter(|part| part["type"] == "text")
        .filter_map(|part| text(&part["text"]))
        .next_back();
    let model = last.map(|message| &message["info"]).map(|info| {
        format!("{}/{}", info["providerID"].as_str().unwrap_or_default(), info["modelID"].as_str().unwrap_or_default())
    });
    Some(Session {
        // Until it has made a title, opencode calls it by its date.
        name: text(&session["info"]["title"]).filter(|name| !name.starts_with("New session")).unwrap_or_default(),
        said: said.map(|text| super::hook::said(&text)).unwrap_or_default(),
        model: model.unwrap_or_default(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::agents::file::tests::scratch;

    #[test]
    fn claude_code_s_title_is_the_last_one_and_the_users_own_wins() {
        let dir = scratch("session-claude");
        let project = dir.join("-home-a-niro");
        std::fs::create_dir_all(&project).unwrap();
        let file = project.join("abc-1.jsonl");
        let ai = |title: &str| format!("{{\"type\":\"ai-title\",\"aiTitle\":\"{title}\",\"sessionId\":\"abc-1\"}}\n");
        let said = "{\"type\":\"user\",\"message\":\"an \\\"ai-title\\\" in words\"}\n";
        std::fs::write(&file, format!("{}{said}{}{said}", ai("First"), ai("Update over Wi-Fi"))).unwrap();
        assert_eq!(claude(&dir, "abc-1").unwrap(), "Update over Wi-Fi");
        std::fs::write(&file, format!("{{\"type\":\"custom-title\",\"customTitle\":\"Mine\"}}\n{}", ai("Later"))).unwrap();
        assert_eq!(claude(&dir, "abc-1").unwrap(), "Mine");
        std::fs::write(&file, said).unwrap();
        assert_eq!(claude(&dir, "abc-1"), None);
        assert_eq!(claude(&dir, "abc-2"), None);
    }

    #[test]
    fn codex_s_name_is_found_in_any_home() {
        let dir = scratch("session-codex");
        let (own, orca) = (dir.join("own"), dir.join("orca"));
        std::fs::create_dir_all(&orca).unwrap();
        let line = |id: &str, name: &str| format!("{{\"id\":\"{id}\",\"thread_name\":\"{name}\",\"updated_at\":\"x\"}}\n");
        std::fs::write(orca.join("session_index.jsonl"), line("t1", "Old") + &line("t2", "Other") + &line("t1", "Fix the header")).unwrap();
        assert_eq!(codex(&[own.clone(), orca.clone()], "t1").unwrap(), "Fix the header");
        assert_eq!(codex(&[own, orca], "t"), None);
    }

    #[test]
    fn opencode_tells_its_name_its_words_and_its_model() {
        let session = serde_json::json!({"info": {"title": "Tidy the docs"}, "messages": [
            {"info": {"role": "assistant", "providerID": "deepseek", "modelID": "deepseek-chat"}, "parts": [
                {"type": "text", "text": "Looking."}, {"type": "tool"}, {"type": "text", "text": "\nAll links work.\n\nDetails…"}]},
            {"info": {"role": "user"}, "parts": [{"type": "text", "text": "Thanks"}]}]});
        let found = exported(&session).unwrap();
        assert_eq!((found.name.as_str(), found.said.as_str(), found.model.as_str()), ("Tidy the docs", "All links work.", "deepseek/deepseek-chat"));
        let young = serde_json::json!({"info": {"title": "New session - 2026-12-25T10:00:00.000Z"}, "messages": []});
        assert_eq!(exported(&young).unwrap(), Session::default());
    }

    #[tokio::test]
    async fn an_id_that_is_not_one_is_looked_up_nowhere() {
        for id in ["", "../../etc/passwd", "a b", "--help"] {
            assert_eq!(look("claude", id).await, Session::default());
            assert_eq!(look("opencode", id).await, Session::default());
        }
    }
}
