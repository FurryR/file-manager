use std::time::Duration;

use serde::{Deserialize, Serialize};

#[derive(Clone, Serialize, Deserialize)]
pub struct Message {
    pub role: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub content: Option<String>,
    /// Provider-visible chain of thought. Kept in session history so resuming
    /// a conversation preserves the model's reasoning context instead of
    /// dropping whole intermediate turns.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reasoning_content: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tool_calls: Option<Vec<ToolCall>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tool_call_id: Option<String>,
    /// Starts a compacted context. Everything before this message stays in the
    /// transcript for display but is no longer sent to the provider.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub compaction_summary: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub task: Option<TaskBlock>,
    /// Image data URIs returned by a tool call (the `read` tool on an image).
    /// The provider adapters turn them into image input; undo/redo keeps them.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub images: Option<Vec<String>>,
}

impl Message {
    pub fn report(task: TaskBlock, content: String) -> Self {
        Self {
            role: "background".into(),
            content: Some(content),
            task: Some(task),
            reasoning_content: None,
            tool_calls: None,
            tool_call_id: None,
            compaction_summary: None,
            images: None,
        }
    }
}

#[derive(Clone, Serialize, Deserialize)]
pub struct ToolCall {
    pub id: String,
    #[serde(rename = "type", default = "function_type")]
    pub kind: String,
    pub function: FunctionCall,
}

#[derive(Clone, Serialize, Deserialize)]
pub struct FunctionCall {
    pub name: String,
    #[serde(default)]
    pub arguments: String,
}

fn function_type() -> String {
    "function".to_owned()
}

pub use hub_client::fileagent::AgentUsage as Usage;

/// Progress emitted by the tool loop for the terminal UI.
#[derive(Clone)]
pub enum AgentEvent {
    TurnStarted,
    Retry(hub_client::fileagent::AgentRetry),
    ReasoningDelta(String),
    AnswerDelta(String),
    ToolCalling,
    ToolRunning(u64),
    McpCall(hub_client::fileagent::AgentMcpCall),
    McpCancel(u64),
    ToolCall {
        name: String,
        detail: String,
        description: Option<String>,
        command: Option<String>,
    },
    ToolWrite {
        path: String,
        content: String,
        diff: Option<String>,
    },
    ToolOutput(Vec<u8>),
    ToolResult {
        ok: bool,
    },
    Usage(Usage),
    Task(hub_client::fileagent::AgentTask),
    BackgroundReady,
    ControlError(String),
    ApprovalExpired(u64),
    ApprovalRequest(hub_client::fileagent::AgentApprovalRequest),
    /// A previously queued mid-run prompt has entered the conversation.
    AcceptedPrompt(String),
    /// The agent summarized its context. Older messages stay visible.
    Compaction(String),
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Role {
    User,
    Assistant,
    Reasoning,
    Tool,
    Notice,
    Error,
    /// A row after an undo, showing how many messages went away.
    Reverted,
    /// The horizontal `Compaction` divider plus the model's summary.
    Compaction,
    Task,
}

/// Live view of an exec tool call rendered as a shell-style block.
#[derive(Clone)]
pub struct ToolBlock {
    pub description: Option<String>,
    pub command: String,
    pub output: Vec<u8>,
    pub failed: bool,
}

#[derive(Clone)]
pub struct WriteBlock {
    pub path: String,
    pub content: String,
    pub diff: Option<String>,
    pub failed: bool,
}

#[derive(Clone)]
pub struct Entry {
    pub role: Role,
    pub content: String,
    pub expanded: bool,
    pub duration: Option<Duration>,
    pub started: Option<std::time::Instant>,
    pub tool: Option<ToolBlock>,
    pub write: Option<WriteBlock>,
    pub task: Option<TaskBlock>,
}

#[derive(Clone, Serialize, Deserialize)]
pub struct TaskBlock {
    pub id: String,
    pub title: String,
    pub kind: String,
    pub state: String,
    pub delegated: bool,
}

impl TaskBlock {
    pub fn status(&self) -> &'static str {
        match self.state.as_str() {
            "running" => "Running",
            "cancelled" => "Stopped",
            "completed" => "Done",
            _ => "Failed",
        }
    }
}

impl Entry {
    fn new(role: Role, content: impl Into<String>) -> Self {
        Self {
            role,
            content: content.into(),
            expanded: false,
            duration: None,
            started: None,
            tool: None,
            write: None,
            task: None,
        }
    }

    pub fn user(content: impl Into<String>) -> Self {
        Self::new(Role::User, content)
    }

    pub fn assistant(content: impl Into<String>) -> Self {
        Self::new(Role::Assistant, content)
    }

    pub fn reasoning() -> Self {
        Self {
            started: Some(std::time::Instant::now()),
            ..Self::new(Role::Reasoning, "")
        }
    }

    /// A reasoning block restored from session history. It has no live timer,
    /// so the header renders as a completed thought.
    pub fn saved_reasoning(content: impl Into<String>) -> Self {
        Self {
            duration: None,
            started: None,
            ..Self::new(Role::Reasoning, content)
        }
    }

    pub fn tool(content: impl Into<String>) -> Self {
        Self {
            started: Some(std::time::Instant::now()),
            ..Self::new(Role::Tool, content)
        }
    }

    pub fn exec(description: Option<String>, command: impl Into<String>) -> Self {
        Self {
            started: Some(std::time::Instant::now()),
            tool: Some(ToolBlock {
                description,
                command: command.into(),
                output: Vec::new(),
                failed: false,
            }),
            ..Self::new(Role::Tool, "")
        }
    }

    pub fn notice(content: impl Into<String>) -> Self {
        Self::new(Role::Notice, content)
    }

    pub fn error(content: impl Into<String>) -> Self {
        Self::new(Role::Error, content)
    }

    pub fn reverted(count: usize) -> Self {
        let label = if count == 1 { "message" } else { "messages" };
        Self::new(
            Role::Reverted,
            format!("{count} {label} reverted\nuse /redo to redo"),
        )
    }

    pub fn compaction(summary: impl Into<String>) -> Self {
        Self::new(Role::Compaction, summary)
    }

    pub fn task(task: TaskBlock, content: String) -> Self {
        Self {
            started: (task.state == "running").then(std::time::Instant::now),
            task: Some(task),
            ..Self::new(Role::Task, content)
        }
    }
}
