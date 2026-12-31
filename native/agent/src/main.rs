mod app;
mod hub;
mod input;
mod markdown;
mod mcp;
mod model;
mod model_info;
mod terminal;
mod text;
mod theme;
mod ui;

use std::env;
use std::io;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use tokio::signal::unix::{signal, SignalKind};

use crate::app::{Action, App, HELP};
use crate::hub::{AgentOutcome, Hub};
use crate::mcp::{McpCalls, McpManager};
use crate::model::{AgentEvent, Message};
use crate::terminal::Terminal;
use crate::ui::UiState;

#[tokio::main(flavor = "current_thread")]
async fn main() {
    let args: Vec<_> = env::args_os().skip(1).collect();
    if args.len() == 1 && (args[0] == "--help" || args[0] == "-h") {
        println!("{HELP}");
        return;
    }
    if !args.is_empty() {
        eprintln!("Usage: agent [--help]");
        std::process::exit(2);
    }
    if let Err(error) = run().await {
        eprintln!("agent: {error}");
        std::process::exit(2);
    }
}

#[derive(Clone, Copy)]
enum TaskKind {
    Chat,
    Compact,
}

async fn run() -> io::Result<()> {
    arm_parent_death_signal()?;
    let hub = Hub::connect().await?;
    let config = hub.ai_config().await.map_err(io::Error::other)?;
    let initial_provider = config.provider;
    let initial_model = config.model;
    let initial_effort = config.effort;
    let terminal_id = env::var("HUB_TERMINAL").unwrap_or_default();
    let mut titles = Hub::subscribe_titles().await.ok();
    // Every launch starts a new conversation. Nothing is registered on the
    // hub up front: the session materializes there with the first message.
    let mut session_id = new_session_id(&terminal_id);
    let context = hub.caller.clone();
    let cwd = env::current_dir()
        .map(|path| path.display().to_string())
        .unwrap_or_else(|_| "/".to_owned());
    let capabilities = hub.capabilities(&cwd).await.unwrap_or_default();
    let mcp = Arc::new(McpManager::connect(&capabilities, &cwd).await);
    let mut calls = McpCalls::default();
    let (agent_hub, mut notifications) = Hub::connect_agent().await?;
    let attached = agent_hub
        .agent_attach(
            &session_id,
            &terminal_id,
            &cwd,
            &context,
            &initial_model,
            &initial_effort,
            capabilities.workspace_mcp,
        )
        .await
        .map_err(io::Error::other)?;
    agent_hub
        .agent_set_mcp_tools(&mcp.definitions())
        .await
        .map_err(io::Error::other)?;
    let agent_hub = Arc::new(agent_hub);
    let hub = Arc::new(hub);

    let mut terminate = signal(SignalKind::terminate())?;
    let mut interrupt = signal(SignalKind::interrupt())?;
    let mut hangup = signal(SignalKind::hangup())?;
    let mut quit = signal(SignalKind::quit())?;
    let mut suspend = signal(SignalKind::from_raw(libc::SIGTSTP))?;
    // The input source is a plain fd now, so crossterm no longer turns SIGWINCH
    // into `Event::Resize`. Waking the loop is enough: ratatui re-reads the size
    // on every draw, and the draw is the first thing the loop does.
    let mut resize = signal(SignalKind::window_change())?;

    let (info_sender, mut info_receiver) = tokio::sync::mpsc::unbounded_channel();
    tokio::spawn(async move {
        let catalog = match Hub::connect().await {
            Ok(hub) => hub.catalog().await.unwrap_or_default(),
            Err(_) => Default::default(),
        };
        let _ = info_sender.send(catalog);
    });
    let mut info_pending = true;

    let mut terminal = Terminal::enter()?;
    let mut app = App::new(
        context.clone(),
        initial_provider,
        initial_model,
        initial_effort,
        Vec::new(),
        String::new(),
    );
    app.set_attachment(attached);
    let mut state = UiState::default();
    let mut pending: Option<tokio::task::JoinHandle<Result<AgentOutcome, String>>> = None;
    let mut pending_kind = TaskKind::Chat;
    let mut events: Option<tokio::sync::mpsc::UnboundedReceiver<AgentEvent>> = None;
    let mut ticker = tokio::time::interval(Duration::from_millis(100));
    ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    // Session liveness: one wake-up per second, cheap enough to leave running
    // while idle and fast enough to notice a torn-down session at once.
    let mut liveness = tokio::time::interval(Duration::from_secs(1));
    liveness.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    let mut hub_gone = false;

    loop {
        calls.attach(agent_hub.attachment_id());
        if pending.is_none() && app.begin_resume() {
            let (handle, receiver) = spawn_agent(&app, &agent_hub, None);
            pending = Some(handle);
            events = Some(receiver);
            pending_kind = TaskKind::Chat;
        }
        terminal.draw(|frame| ui::draw(frame, &mut app, &mut state))?;

        tokio::select! {
            _ = terminate.recv() => break,
            _ = interrupt.recv() => break,
            _ = hangup.recv() => break,
            _ = quit.recv() => break,
            _ = suspend.recv() => break,
            _ = resize.recv() => {},

            result = calls.next() => {
                if let Err(error) = agent_hub.mcp_result(result).await { app.push_error(&error); }
            }
            response = notifications.recv() => {
                let Some(response) = response else { break };
                match agent_hub.notification(response) {
                    Some(AgentEvent::McpCall(call)) => calls.start(Arc::clone(&mcp), call),
                    Some(AgentEvent::McpCancel(id)) => calls.cancel(id),
                    Some(event) => {
                        if let Action::Approval { id, allow, remember } = app.agent_event(event) {
                            if let Err(error) = agent_hub.agent_approval(id, allow, remember).await {
                                app.push_error(&error);
                            }
                        }
                    }
                    None => {}
                }
            }

            maybe_event = terminal.next_event() => {
                let Some(event) = maybe_event else { break };
                match app.handle_event(event) {
                    Action::None => {}
                    Action::Quit => break,
                    Action::Cancel => {
                        // Esc must not wait for anything: write the cancel and
                        // drop the local run state in the same tick. The hub
                        // kills the run and its exec process trees on its own
                        // side; the answer is not needed here.
                        if let Err(error) = agent_hub.agent_cancel().await {
                            app.push_error(&format!("cancel could not be sent: {error}"));
                        }
                        // Detach, never abort: aborting a task that is mid-frame
                        // would leave the connection desynced. A detached stream
                        // unwinds on its own, and its frames cannot leak into the
                        // next run (responses are matched by request id).
                        pending = None;
                        events = None;
                    }
                    Action::CancelAndSubmit(text) => {
                        // Esc stopped the run and a prompt typed during it now
                        // starts the next turn, so cancel first and keep going.
                        if let Err(error) = agent_hub.agent_cancel().await {
                            app.push_error(&format!("cancel could not be sent: {error}"));
                        }
                        // Replacing the slot drops the old handles, leaving
                        // the detached stream to unwind like Action::Cancel.
                        let (handle, receiver) =
                            spawn_agent(&app, &agent_hub, Some(text));
                        pending = Some(handle);
                        events = Some(receiver);
                        pending_kind = TaskKind::Chat;
                    }
                    Action::CancelAndPersist(messages) => {
                        if let Err(error) = agent_hub.agent_cancel().await {
                            app.push_error(&format!("cancel could not be sent: {error}"));
                        }
                        pending = None;
                        events = None;
                        let _ = hub.save_history(&session_id, &messages).await;
                        let attached = agent_hub
                            .agent_attach(
                                &session_id,
                                &terminal_id,
                                &cwd,
                                &context,
                                app.model(),
                                app.effort(),
                                capabilities.workspace_mcp,
                            )
                            .await;
                        if let Ok(attached) = attached {
                            app.set_attachment(attached);
                        }
                        let _ = agent_hub
                            .agent_set_mcp_tools(&mcp.definitions())
                            .await;
                    }
                    Action::Submit(text) => {
                        let (handle, receiver) = spawn_agent(
                            &app, &agent_hub, Some(text),
                        );
                        pending = Some(handle);
                        events = Some(receiver);
                        pending_kind = TaskKind::Chat;
                    }
                    Action::Task(action) => {
                        let moving = matches!(action, hub_client::fileagent::agent_task_control::Action::BackgroundExecution(_));
                        match agent_hub.agent_task(action, app.model(), app.effort()).await {
                            Ok(()) if moving => app.backgrounded(),
                            Ok(()) => {}
                            Err(error) => app.push_error(&error),
                        }
                    }
                    Action::Steer(text) => {
                        // Typed while the run is working: hand it over now so the
                        // agent loop splices it in at the next gap (right after the
                        // current turn's tool results) instead of after the run.
                        if let Err(error) = agent_hub.agent_steer(&text).await {
                            app.push_error(&format!("prompt could not be inserted: {error}"));
                        }
                    }
                    Action::Compact => {
                        let (sender, receiver) = tokio::sync::mpsc::unbounded_channel();
                        events = Some(receiver);
                        pending_kind = TaskKind::Compact;
                        let model = app.model().to_owned();
                        let effort = app.effort().to_owned();
                        let hub = Arc::clone(&agent_hub);
                        pending = Some(tokio::spawn(async move {
                            hub.agent_compact(&model, &effort, &sender).await
                        }));
                    }
                    Action::Approval { id, allow, remember } => {
                        if let Err(error) = agent_hub.agent_approval(id, allow, remember).await {
                            app.push_error(&error);
                        }
                    }
                    Action::PersistSelection => {
                        persist_selection(&hub, app.model(), app.effort());
                    }
                    Action::PersistHistory(messages) => {
                        let _ = hub
                            .save_history(&session_id, &messages)
                            .await;
                        let attached = agent_hub
                            .agent_attach(
                                &session_id,
                                &terminal_id,
                                &cwd,
                                &context,
                                app.model(),
                                app.effort(),
                                capabilities.workspace_mcp,
                            )
                            .await;
                        if let Ok(attached) = attached {
                            app.set_attachment(attached);
                        }
                        let _ = agent_hub
                            .agent_set_mcp_tools(&mcp.definitions())
                            .await;
                    }
                    Action::ListSessions => {
                        let sessions = hub.list_sessions().await.unwrap_or_default();
                        app.open_sessions(&sessions, &session_id);
                    }
                    Action::SelectSession { id, title } => {
                        // The UI blocks switching while a request runs; abort any
                        // stray run so its result cannot land on the new session.
                        if let Some(handle) = pending.take() {
                            handle.abort();
                            let _ = handle.await;
                        }
                        events = None;
                        let (history_json, stored_title) = hub
                            .load_history(&id)
                            .await
                            .unwrap_or_default();
                        let history =
                            serde_json::from_str::<Vec<Message>>(&history_json).unwrap_or_default();
                        // Kotlin agent repairs dangling tool calls when it loads the session.
                        let _ = hub.set_active_session(&id).await;
                        let attached = agent_hub
                            .agent_attach(
                                &id,
                                &terminal_id,
                                &cwd,
                                &context,
                                app.model(),
                                app.effort(),
                                capabilities.workspace_mcp,
                            )
                            .await;
                        let attached = attached.map_err(io::Error::other)?;
                        app.set_attachment(attached);
                        let _ = agent_hub
                            .agent_set_mcp_tools(&mcp.definitions())
                            .await;
                        session_id = id;
                        let title = if stored_title.is_empty() {
                            title
                        } else {
                            stored_title
                        };
                        app.switch_session(history, &title);
                    }
                    Action::NewSession => {
                        if let Some(handle) = pending.take() {
                            handle.abort();
                            let _ = handle.await;
                        }
                        events = None;
                        let id = new_session_id(&terminal_id);
                        let _ = hub.set_active_session(&id).await;
                        let attached = agent_hub
                            .agent_attach(
                                &id,
                                &terminal_id,
                                &cwd,
                                &context,
                                app.model(),
                                app.effort(),
                                capabilities.workspace_mcp,
                            )
                            .await;
                        let attached = attached.map_err(io::Error::other)?;
                        session_id = id;
                        app.switch_session(Vec::new(), "New conversation");
                        app.set_attachment(attached);
                        let _ = agent_hub
                            .agent_set_mcp_tools(&mcp.definitions())
                            .await;
                    }
                }
            }
            event = async {
                match events.as_mut() {
                    Some(receiver) => receiver.recv().await,
                    None => None,
                }
            }, if events.is_some() => {
                if let Some(event) = event {
                    app.agent_event(event);
                    if let Some(receiver) = events.as_mut() {
                        while let Ok(event) = receiver.try_recv() {
                            app.agent_event(event);
                        }
                    }
                } else {
                    // The run task dropped its sender. Leaving the stream
                    // installed makes `recv()` resolve immediately on every
                    // iteration, which turns this loop into a busy redraw until
                    // the join handle happens to be polled.
                    events = None;
                }
            }
            result = async { pending.as_mut().unwrap().await }, if pending.is_some() => {
                // The terminal event and final deltas can become ready in the same tick.
                if let Some(receiver) = events.as_mut() {
                    while let Ok(event) = receiver.try_recv() {
                        app.agent_event(event);
                    }
                }
                pending = None;
                events = None;
                match (pending_kind, result) {
                    (TaskKind::Chat, Ok(Ok(outcome))) => {
                        app.complete_success(outcome.messages, outcome.answer)
                    }
                    (TaskKind::Chat, Ok(Err(error))) => {
                        let messages = hub
                            .load_history(&session_id)
                            .await
                            .ok()
                            .and_then(|(json, _)| serde_json::from_str::<Vec<Message>>(&json).ok());
                        app.complete_error(error, messages)
                    }
                    (TaskKind::Compact, Ok(Ok(outcome))) => {
                        app.complete_compact(outcome.messages, outcome.answer, outcome.usage)
                    }
                    (TaskKind::Compact, Ok(Err(error))) => {
                        app.complete_error(error, None)
                    }
                    (_, Err(error)) if error.is_cancelled() => {}
                    (_, Err(_)) => {
                        app.complete_error("Request failed unexpectedly.".to_owned(), None)
                    }
                }
            }
            title = async {
                match titles.as_mut() {
                    Some(stream) => stream.recv().await,
                    None => None,
                }
            }, if titles.is_some() => {
                match title {
                    Some((id, value)) => {
                        if id == session_id {
                            app.set_title(value);
                        }
                    }
                    None => {
                        // A local abstract socket does not drop on its own and
                        // the hub does not evict clients, so a finished title
                        // stream means the hub is gone: every later request on
                        // this connection would fail. Exit instead of leaving a
                        // headless UI behind.
                        titles = None;
                        hub_gone = true;
                    }
                }
            }
            info = info_receiver.recv(), if info_pending => {
                info_pending = false;
                if let Some(catalog) = info {
                    app.set_catalog(catalog);
                    if !app.model().is_empty() {
                        persist_selection(&hub, app.model(), app.effort());
                    }
                }
            }
            _ = ticker.tick(), if pending.is_some() => app.tick(),
            _ = liveness.tick() => {
                // Every way a session can die without telling us shows up here:
                // the controlling terminal hung up (its session leader is gone),
                // or the hub socket closed. An orphaned UI can neither draw nor
                // act, so it exits instead of burning a core for days.
                if hub_gone || crate::terminal::hung_up() {
                    break;
                }
            }
        }
    }

    // Never leave the hub-side session behind: cancelling closes every exec
    // process it started (process tree included), so quitting the UI cannot
    // orphan a build, a test run or a container shell.
    let _ = agent_hub.agent_cancel().await;
    if let Some(handle) = pending.take() {
        handle.abort();
        let _ = handle.await;
    }
    Ok(())
}

/// Exit together with the shell that started this UI.
///
/// A daemon that dies without tearing its session down leaves this process as an
/// orphan of init, and the pty may still be open in the app, so nothing else ever
/// ends it. `PR_SET_PDEATHSIG` makes the kernel deliver SIGHUP (already handled
/// as "quit") the moment the parent dies; the re-check closes the window where
/// the parent was already gone before the signal could be armed.
fn arm_parent_death_signal() -> io::Result<()> {
    let parent = unsafe { libc::getppid() };
    if unsafe { libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGHUP, 0, 0, 0) } != 0 {
        return Err(io::Error::last_os_error());
    }
    if parent <= 1 || unsafe { libc::getppid() } != parent {
        return Err(io::Error::new(
            io::ErrorKind::BrokenPipe,
            "parent process is gone",
        ));
    }
    Ok(())
}

fn new_session_id(terminal: &str) -> String {
    let base = if terminal.is_empty() {
        "agent"
    } else {
        terminal
    };
    let millis = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis())
        .unwrap_or(0);
    format!("{base}-{}-{millis}", std::process::id())
}

fn spawn_agent(
    app: &App,
    agent_hub: &Arc<Hub>,
    text: Option<String>,
) -> (
    tokio::task::JoinHandle<Result<AgentOutcome, String>>,
    tokio::sync::mpsc::UnboundedReceiver<AgentEvent>,
) {
    let (sender, receiver) = tokio::sync::mpsc::unbounded_channel();
    let hub = Arc::clone(agent_hub);
    let model = app.model().to_owned();
    let effort = app.effort().to_owned();
    // The connection is shared, not owned: steering and cancel have to reach
    // the hub while this run is streaming, so nothing may hold a lock for the
    // lifetime of a request.
    let handle = tokio::spawn(async move {
        hub.agent_run(text.as_deref(), &model, &effort, &sender)
            .await
    });
    (handle, receiver)
}

fn persist_selection(hub: &Arc<Hub>, model: &str, effort: &str) {
    if model.is_empty() {
        return;
    }
    let hub = Arc::clone(hub);
    let model = model.to_owned();
    let effort = effort.to_owned();
    tokio::spawn(async move {
        let _ = hub.set_ai_selection(&model, &effort).await;
    });
}
