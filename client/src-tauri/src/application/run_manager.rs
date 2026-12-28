use super::{
    backoff, Activity, MessageProjection, Projection, SseParser, TimelineEntry, ToolExecution,
    WorkingSetItem,
};
use crate::{domain::*, ports::*};
use futures_util::StreamExt;
use serde::Serialize;
use std::{
    collections::{HashMap, HashSet},
    sync::{Arc, Mutex},
    time::Duration,
};
use tokio::task::JoinHandle;

/// Explicit UI boundary DTO, independent of event envelopes and internal state.
#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RunView {
    pub mode: RunMode,
    pub cancel_requested: bool,
    pub revision: u64,
    pub server_id: String,
    pub conversation_id: String,
    pub project_id: String,
    pub run_id: String,
    #[serde(serialize_with = "serialize_ownership")]
    pub session_id: String,
    #[serde(serialize_with = "serialize_ownership")]
    pub turn_id: String,
    pub prompt: String,
    pub status: RunStatus,
    pub stream_state: StreamState,
    pub assistant_text: String,
    pub last_sequence: Option<String>,
    pub incomplete: bool,
    pub error: Option<AppError>,
    pub failure: Option<String>,
    pub tools: Vec<ToolExecution>,
    pub messages: Vec<MessageProjection>,
    pub activities: Vec<Activity>,
    pub timeline: Vec<TimelineEntry>,
    pub working_set: Vec<WorkingSetItem>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub checkpoint_recovery: Option<CheckpointRecovery>,
}
fn serialize_ownership<S: serde::Serializer>(
    id: &str,
    serializer: S,
) -> std::result::Result<S::Ok, S::Error> {
    if id.is_empty() {
        serializer.serialize_none()
    } else {
        serializer.serialize_str(id)
    }
}
impl From<&Projection> for RunView {
    fn from(p: &Projection) -> Self {
        Self {
            mode: p.mode,
            cancel_requested: p.cancel_requested,
            revision: p.revision,
            server_id: p.server_id.clone(),
            conversation_id: p.conversation_id.clone(),
            project_id: p.project_id.clone(),
            run_id: p.run_id.clone(),
            session_id: p.session_id.clone(),
            turn_id: p.turn_id.clone(),
            prompt: p.prompt.clone(),
            status: p.status,
            stream_state: p.stream_state,
            assistant_text: p.assistant_text(),
            last_sequence: p.last_sequence.map(|v| v.to_string()),
            incomplete: p.incomplete,
            error: p.error,
            failure: p.failure.clone(),
            tools: p.tools.values().cloned().collect(),
            messages: p.messages.clone(),
            activities: p.activities.clone(),
            timeline: p.timeline.clone(),
            working_set: p.working_set.values().cloned().collect(),
            checkpoint_recovery: None,
        }
    }
}
type Key = (String, String);
pub struct RunManager {
    runs: Mutex<HashMap<Key, Projection>>,
    tasks: Mutex<HashMap<Key, JoinHandle<()>>>,
    notified: Mutex<HashSet<Key>>,
    observer: Arc<dyn RunObserver>,
    notifications: Arc<dyn NotificationPort>,
    retry_unit: Duration,
}
impl RunManager {
    pub fn new(
        observer: Arc<dyn RunObserver>,
        notifications: Arc<dyn NotificationPort>,
        retry_unit: Duration,
    ) -> Self {
        Self {
            runs: Mutex::new(HashMap::new()),
            tasks: Mutex::new(HashMap::new()),
            notified: Mutex::new(HashSet::new()),
            observer,
            notifications,
            retry_unit,
        }
    }
    pub fn register(&self, p: Projection) -> Result<()> {
        self.register_projection(p, false).map(|_| ())
    }
    /// Join a Run already followed by a recovery view. Returns true for a new projection.
    pub(super) fn register_recovered_chat(&self, p: Projection) -> Result<bool> {
        self.register_projection(p, true)
    }
    fn register_projection(&self, mut p: Projection, recovering_chat: bool) -> Result<bool> {
        let key = (p.server_id.clone(), p.run_id.clone());
        let mut runs = self.runs.lock().unwrap();
        if let Some(existing) = runs.get_mut(&key) {
            if !recovering_chat
                || existing.project_id != p.project_id
                || existing.session_id != p.session_id
                || existing.turn_id != p.turn_id
                || (!existing.conversation_id.is_empty()
                    && existing.conversation_id != p.conversation_id)
            {
                return Err(AppError::Busy);
            }
            if existing.conversation_id.is_empty() {
                existing.conversation_id = p.conversation_id;
                existing.prompt = p.prompt;
                existing.mode = p.mode;
                existing.revision += 1;
                let view = RunView::from(&*existing);
                drop(runs);
                self.observer.changed(view);
            }
            return Ok(false);
        }
        p.registered_order = runs.len();
        let view = RunView::from(&p);
        runs.insert(key, p);
        drop(runs);
        self.observer.changed(view);
        Ok(true)
    }
    pub fn get(&self, server: &str, run: &str) -> Result<RunView> {
        self.runs
            .lock()
            .unwrap()
            .get(&(server.into(), run.into()))
            .map(RunView::from)
            .ok_or(AppError::RunNotFound)
    }
    pub fn all(&self) -> Vec<RunView> {
        self.views(false)
    }
    pub fn active(&self) -> Vec<RunView> {
        self.views(true)
    }
    fn views(&self, active_only: bool) -> Vec<RunView> {
        let runs = self.runs.lock().unwrap();
        let mut ordered = runs
            .values()
            .filter(|p| !active_only || !p.status.terminal())
            .collect::<Vec<_>>();
        ordered.sort_by_key(|p| p.registered_order);
        ordered.into_iter().map(RunView::from).collect()
    }
    fn terminal(&self, key: &Key) -> Result<bool> {
        self.runs
            .lock()
            .unwrap()
            .get(key)
            .map(|p| p.status.terminal())
            .ok_or(AppError::RunNotFound)
    }
    fn update(&self, key: &Key, f: impl FnOnce(&mut Projection) -> Result<()>) -> Result<()> {
        self.update_projection(key, true, f)
    }
    fn update_projection(
        &self,
        key: &Key,
        emit: bool,
        f: impl FnOnce(&mut Projection) -> Result<()>,
    ) -> Result<()> {
        let mut runs = self.runs.lock().unwrap();
        let p = runs.get_mut(key).ok_or(AppError::RunNotFound)?;
        f(p)?;
        p.revision += 1;
        if !emit && !p.status.terminal() {
            return Ok(());
        }
        let view = RunView::from(&*p);
        drop(runs);
        self.notify(key, view);
        Ok(())
    }
    fn emit_current(&self, key: &Key) -> Result<()> {
        let view = self
            .runs
            .lock()
            .unwrap()
            .get(key)
            .map(RunView::from)
            .ok_or(AppError::RunNotFound)?;
        self.notify(key, view);
        Ok(())
    }
    fn notify(&self, key: &Key, view: RunView) {
        if view.status.terminal() && self.notified.lock().unwrap().insert(key.clone()) {
            let _ = self.notifications.notify(&view);
        }
        self.observer.changed(view);
    }
    pub async fn refresh(
        &self,
        server: &str,
        run: &str,
        api: Arc<dyn ReiClient>,
    ) -> Result<RunView> {
        self.get(server, run)?;
        let snapshot = api.run(run).await?;
        self.update(&(server.into(), run.into()), |p| {
            if snapshot.status.terminal() && !p.status.terminal() {
                p.incomplete = true;
            }
            p.recover(snapshot)
        })?;
        self.get(server, run)
    }
    pub async fn cancel(&self, server: &str, run: &str, api: Arc<dyn ReiClient>) -> Result<()> {
        self.get(server, run)?;
        let receipt = api.cancel_receipt(run).await?;
        self.update(&(server.into(), run.into()), |p| {
            if receipt.accepted {
                if receipt.snapshot.run_id != p.run_id
                    || receipt.snapshot.project_id != p.project_id
                    || receipt.snapshot.session_id != p.session_id
                    || receipt.snapshot.turn_id != p.turn_id
                {
                    return Err(AppError::InvalidResponse);
                }
                if !p.status.terminal() {
                    p.cancel_requested = true;
                }
                Ok(())
            } else {
                p.recover(receipt.snapshot)
            }
        })?;
        if self.terminal(&(server.into(), run.into()))? {
            self.unsubscribe(server, run)?;
        }
        Ok(())
    }
    pub fn unsubscribe(&self, server: &str, run: &str) -> Result<()> {
        let key = (server.into(), run.into());
        if let Some(task) = self.tasks.lock().unwrap().remove(&key) {
            task.abort();
        }
        self.update(&key, |p| {
            p.stream_state = StreamState::Closed;
            Ok(())
        })
    }
    pub fn subscribe(
        self: &Arc<Self>,
        server: &str,
        run: &str,
        api: Arc<dyn ReiClient>,
    ) -> Result<()> {
        if self.get(server, run)?.status.terminal() {
            return Ok(());
        }
        let key = (server.into(), run.into());
        let mut tasks = self.tasks.lock().unwrap();
        if tasks.get(&key).is_some_and(|task| !task.is_finished()) {
            return Ok(());
        }
        let manager = self.clone();
        let task_key = key.clone();
        tasks.insert(
            key,
            tokio::spawn(async move {
                manager.drive(task_key, api).await;
            }),
        );
        Ok(())
    }
    async fn drive(self: Arc<Self>, key: Key, api: Arc<dyn ReiClient>) {
        let mut attempt = 0usize;
        let mut gap = false;
        loop {
            if self.terminal(&key).unwrap_or(true) {
                break;
            }
            if gap {
                match api.run(&key.1).await {
                    Ok(snapshot) => {
                        let _ = self.update(&key, |p| p.recover(snapshot));
                    }
                    Err(error) => {
                        let _ = self.update(&key, |p| {
                            p.error = Some(error);
                            Ok(())
                        });
                    }
                }
            } else {
                let last = self
                    .runs
                    .lock()
                    .unwrap()
                    .get(&key)
                    .and_then(|p| p.last_sequence);
                let _ = self.update(&key, |p| {
                    p.stream_state = if attempt == 0 {
                        StreamState::Connecting
                    } else {
                        StreamState::Reconnecting
                    };
                    Ok(())
                });
                match api.events(&key.1, last).await {
                    Ok(mut stream) => {
                        let _ = self.update(&key, |p| {
                            p.stream_state = StreamState::Connected;
                            p.error = None;
                            Ok(())
                        });
                        let mut parser = SseParser::default();
                        let mut ui_dirty = false;
                        let mut ui_deadline =
                            tokio::time::Instant::now() + Duration::from_millis(33);
                        let mut receive_deadline =
                            tokio::time::Instant::now() + Duration::from_secs(45);
                        loop {
                            if self.terminal(&key).unwrap_or(true) {
                                return;
                            }
                            let received = tokio::select! {
                                received = tokio::time::timeout_at(receive_deadline, stream.next()) => received,
                                _ = tokio::time::sleep_until(ui_deadline), if ui_dirty => {
                                    let _ = self.emit_current(&key);
                                    ui_dirty = false;
                                    ui_deadline = tokio::time::Instant::now() + Duration::from_millis(33);
                                    continue;
                                }
                            };
                            match received {
                                Ok(Some(Ok(bytes))) => {
                                    receive_deadline =
                                        tokio::time::Instant::now() + Duration::from_secs(45);
                                    match parser.push(&bytes) {
                                        Ok(frames) => {
                                            for frame in frames {
                                                let coalesce = matches!(
                                                    frame.event.as_str(),
                                                    "message.delta" | "thinking.delta"
                                                );
                                                if self
                                                    .update_projection(&key, !coalesce, |p| {
                                                        p.apply(frame)?;
                                                        Ok(())
                                                    })
                                                    .is_err()
                                                {
                                                    gap = true;
                                                    break;
                                                }
                                                ui_dirty = coalesce;
                                                if !coalesce {
                                                    ui_deadline = tokio::time::Instant::now()
                                                        + Duration::from_millis(33);
                                                }
                                            }
                                            if gap {
                                                break;
                                            }
                                            if self
                                                .runs
                                                .lock()
                                                .unwrap()
                                                .get(&key)
                                                .and_then(|p| p.last_sequence)
                                                != last
                                            {
                                                attempt = 0;
                                            }
                                        }
                                        Err(_) => {
                                            gap = true;
                                            break;
                                        }
                                    }
                                }
                                _ => break,
                            }
                        }
                    }
                    Err(AppError::ReplayGap) => gap = true,
                    Err(
                        error @ (AppError::AuthenticationFailed
                        | AppError::PermissionDenied
                        | AppError::RunNotFound
                        | AppError::InvalidResponse),
                    ) => {
                        let _ = self.update(&key, |p| {
                            p.error = Some(error);
                            p.stream_state = StreamState::Closed;
                            Ok(())
                        });
                        return;
                    }
                    Err(_) => {}
                }
            }
            if self.terminal(&key).unwrap_or(true) {
                break;
            }
            let _ = self.update(&key, |p| {
                p.stream_state = StreamState::Reconnecting;
                p.error = Some(if gap {
                    AppError::ReplayGap
                } else {
                    AppError::StreamDisconnected
                });
                p.incomplete |= gap;
                Ok(())
            });
            // If replay is unavailable, poll status without pretending to reconstruct lost text.
            // Also detect completion during a sustained connection outage.
            if !gap && attempt >= 2 {
                if let Ok(snapshot) = api.run(&key.1).await {
                    if snapshot.status.terminal() {
                        let _ = self.update(&key, |p| {
                            p.incomplete = true;
                            p.recover(snapshot)
                        });
                        break;
                    }
                }
            }
            let delay = self.retry_unit.mul_f64(backoff(attempt) as f64);
            tokio::time::sleep(delay).await;
            attempt = attempt.saturating_add(1);
        }
    }
}
impl Drop for RunManager {
    fn drop(&mut self) {
        for task in self.tasks.get_mut().unwrap().values() {
            task.abort();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Default)]
    struct Observer(Mutex<Vec<RunView>>);
    impl RunObserver for Observer {
        fn changed(&self, view: RunView) {
            self.0.lock().unwrap().push(view);
        }
    }
    impl NotificationPort for Observer {
        fn notify(&self, _: &RunView) -> Result<()> {
            Ok(())
        }
    }

    fn chat(server: &str, conversation: &str) -> Projection {
        Projection::new(
            server,
            conversation,
            "project",
            ChatReceipt {
                run_id: "run".into(),
                session_id: "session".into(),
                turn_id: "turn".into(),
            },
            "request",
        )
    }

    #[test]
    fn recovered_chat_reuses_only_matching_owners_and_keeps_normal_busy() {
        let observer = Arc::new(Observer::default());
        let manager = RunManager::new(observer.clone(), observer.clone(), Duration::from_secs(1));
        let mut tracked = chat("server", "");
        tracked.status = RunStatus::Completed;
        manager.register(tracked).unwrap();
        assert_eq!(
            manager.register(chat("server", "conversation")),
            Err(AppError::Busy)
        );

        for (project, session, turn) in [
            ("other", "session", "turn"),
            ("project", "other", "turn"),
            ("project", "session", "other"),
        ] {
            let mut receipt = chat("server", "conversation");
            receipt.project_id = project.into();
            receipt.session_id = session.into();
            receipt.turn_id = turn.into();
            assert_eq!(
                manager.register_recovered_chat(receipt),
                Err(AppError::Busy)
            );
        }
        assert!(manager
            .get("server", "run")
            .unwrap()
            .conversation_id
            .is_empty());
        assert_eq!(observer.0.lock().unwrap().len(), 1);

        let mut receipt = chat("server", "conversation");
        receipt.mode = RunMode::ReadOnly;
        assert!(!manager.register_recovered_chat(receipt).unwrap());
        assert!(!manager
            .register_recovered_chat(chat("server", "conversation"))
            .unwrap());
        assert_eq!(
            manager.register_recovered_chat(chat("server", "other-conversation")),
            Err(AppError::Busy)
        );
        let reused = manager.get("server", "run").unwrap();
        assert_eq!(reused.conversation_id, "conversation");
        assert_eq!(reused.status, RunStatus::Completed);
        assert_eq!(reused.mode, RunMode::ReadOnly);
        assert_eq!(observer.0.lock().unwrap().len(), 2);

        assert!(manager
            .register_recovered_chat(chat("other-server", "conversation"))
            .unwrap());
        assert_eq!(
            manager.get("server", "run").unwrap().revision,
            reused.revision
        );
        assert_eq!(
            manager.get("other-server", "run").unwrap().status,
            RunStatus::Queued
        );
        let mut other_run = chat("server", "conversation");
        other_run.run_id = "other-run".into();
        assert!(manager.register_recovered_chat(other_run).unwrap());
        assert_eq!(
            manager.get("server", "run").unwrap().revision,
            reused.revision
        );
        assert_eq!(
            manager.get("server", "other-run").unwrap().status,
            RunStatus::Queued
        );
    }

    #[test]
    fn competing_checkpoint_and_receipt_registrations_leave_one_bound_projection() {
        let observer = Arc::new(Observer::default());
        let manager = RunManager::new(observer.clone(), observer.clone(), Duration::from_secs(1));
        let start = std::sync::Barrier::new(2);
        let (checkpoint, receipt_registered) = std::thread::scope(|scope| {
            let checkpoint = scope.spawn(|| {
                start.wait();
                manager.register(chat("server", ""))
            });
            start.wait();
            let receipt = manager
                .register_recovered_chat(chat("server", "conversation"))
                .unwrap();
            (checkpoint.join().unwrap(), receipt)
        });
        assert_eq!(
            checkpoint,
            if receipt_registered {
                Err(AppError::Busy)
            } else {
                Ok(())
            }
        );
        assert_eq!(manager.all().len(), 1);
        assert_eq!(
            manager.get("server", "run").unwrap().conversation_id,
            "conversation"
        );
        let mut revisions = observer
            .0
            .lock()
            .unwrap()
            .iter()
            .map(|view| view.revision)
            .collect::<Vec<_>>();
        revisions.sort_unstable();
        assert_eq!(
            revisions,
            if receipt_registered {
                vec![0]
            } else {
                vec![0, 1]
            }
        );
    }
}
