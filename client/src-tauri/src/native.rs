use crate::dto::*;
use crate::ipc::TaskControlCommand;
use crate::{application::*, domain::*, ports::*};
use serde::Serialize;
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc,
};
use tauri::{Emitter, Manager, State};
use tauri_plugin_notification::NotificationExt;

struct NativeObserver(tauri::AppHandle);
impl RunObserver for NativeObserver {
    fn changed(&self, run: RunView) {
        let _ = self.0.emit("rei://run-state", run);
    }
}
struct NativeNotifications {
    app: tauri::AppHandle,
    enabled: Arc<AtomicBool>,
}
impl NotificationPort for NativeNotifications {
    fn notify(&self, run: &RunView) -> Result<()> {
        if !self.enabled.load(Ordering::Relaxed) {
            return Ok(());
        }
        if self.app.notification().permission_state().ok()
            != Some(tauri::plugin::PermissionState::Granted)
        {
            return Ok(());
        }
        let title = match run.status {
            RunStatus::Completed => "Rei: Run completed",
            RunStatus::Failed => "Rei: Run failed",
            _ => return Ok(()),
        };
        self.app
            .notification()
            .builder()
            .title(title)
            .body("Rei Client で結果を確認してください。")
            .show()
            .map_err(|_| AppError::Cancelled)
    }
}
type App<'a> = State<'a, Arc<Application>>;
#[tauri::command]
async fn workflow_definitions(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
) -> Result<Vec<WorkflowDefinition>> {
    app.api(&server_id, true)?
        .workflow_definitions(&project_id, session_id.as_deref())
        .await
}
#[tauri::command]
async fn workflow_propose(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
    purpose: String,
) -> Result<WorkflowDefinition> {
    app.api(&server_id, true)?
        .workflow_propose(&project_id, session_id.as_deref(), &purpose)
        .await
}
#[tauri::command]
async fn workflow_save(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
    source_json: String,
) -> Result<WorkflowDefinition> {
    app.api(&server_id, true)?
        .workflow_save(&project_id, session_id.as_deref(), &source_json)
        .await
}
#[tauri::command]
async fn workflow_approve(
    app: App<'_>,
    server_id: String,
    id: String,
    by: String,
) -> Result<WorkflowDefinition> {
    app.api(&server_id, true)?.workflow_approve(&id, &by).await
}
#[tauri::command]
async fn workflow_reject(
    app: App<'_>,
    server_id: String,
    id: String,
    by: String,
) -> Result<WorkflowDefinition> {
    app.api(&server_id, true)?.workflow_reject(&id, &by).await
}
#[tauri::command]
async fn workflow_run(
    app: App<'_>,
    server_id: String,
    id: String,
    session_id: Option<String>,
) -> Result<WorkflowRun> {
    app.api(&server_id, true)?
        .workflow_run(&id, session_id.as_deref())
        .await
}
#[tauri::command]
async fn workflow_runs(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
) -> Result<Vec<WorkflowRun>> {
    app.api(&server_id, true)?
        .workflow_runs(&project_id, session_id.as_deref())
        .await
}
#[tauri::command]
async fn workflow_run_get(app: App<'_>, server_id: String, id: String) -> Result<WorkflowRun> {
    app.api(&server_id, true)?.workflow_run_get(&id).await
}
#[tauri::command]
async fn workflow_retry(app: App<'_>, server_id: String, id: String) -> Result<WorkflowRun> {
    app.api(&server_id, true)?.workflow_retry(&id).await
}
#[tauri::command]
async fn workflow_cancel(app: App<'_>, server_id: String, id: String) -> Result<WorkflowRun> {
    app.api(&server_id, true)?.workflow_cancel(&id).await
}
#[tauri::command]
async fn goal_track(
    app: App<'_>,
    server_id: String,
    project_id: String,
    goal_id: String,
) -> Result<RunView> {
    app.goal_track(&server_id, &project_id, &goal_id).await
}
#[tauri::command]
async fn schedule_track(
    app: App<'_>,
    server_id: String,
    project_id: String,
    schedule_id: String,
) -> Result<RunView> {
    app.schedule_track(&server_id, &project_id, &schedule_id)
        .await
}
#[tauri::command]
async fn checkpoint_resume(
    app: App<'_>,
    server_id: String,
    project_id: String,
    task_id: String,
    expected_revision: u64,
) -> Result<RunView> {
    app.checkpoint(&server_id, &project_id, &task_id, Some(expected_revision))
        .await
}
#[tauri::command]
async fn checkpoint_track(
    app: App<'_>,
    server_id: String,
    project_id: String,
    task_id: String,
) -> Result<RunView> {
    app.checkpoint(&server_id, &project_id, &task_id, None)
        .await
}
#[tauri::command]
async fn workspace_execute(
    app: App<'_>,
    server_id: String,
    operation: WorkspaceOperation,
) -> Result<WorkspaceResult> {
    app.workspace(&server_id, operation).await
}
#[tauri::command]
async fn background_submit(
    app: App<'_>,
    server_id: String,
    project_id: String,
    operation: BackgroundOperation,
) -> Result<RunView> {
    app.background(&server_id, &project_id, operation).await
}
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConversationDto {
    local_id: String,
    server_profile_id: String,
    project_id: String,
    session_id: Option<String>,
    title: String,
    created_at: u64,
    last_accessed_at: u64,
}
impl From<Conversation> for ConversationDto {
    fn from(c: Conversation) -> Self {
        Self {
            local_id: c.local_id,
            server_profile_id: c.server_profile_id,
            project_id: c.project_id,
            session_id: c.session_id,
            title: c.title,
            created_at: c.created_at,
            last_accessed_at: c.last_accessed_at,
        }
    }
}
#[derive(Serialize)]
struct ProjectDto {
    id: String,
    name: String,
    path: String,
}
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SnapshotDto {
    servers: Vec<ServerView>,
    selected_server: Option<String>,
    conversations: Vec<ConversationDto>,
    runs: Vec<RunView>,
    unlocked: bool,
    notifications: bool,
}

#[tauri::command]
fn app_snapshot(app: App<'_>) -> Result<SnapshotDto> {
    let data = app.conversations.store.snapshot();
    Ok(SnapshotDto {
        servers: app.servers()?,
        selected_server: data.selected_server,
        conversations: app
            .conversations
            .list()
            .into_iter()
            .map(Into::into)
            .collect(),
        runs: app.runs.all(),
        unlocked: app.unlocked(),
        notifications: data.notifications,
    })
}
#[tauri::command]
async fn vault_unlock(app: App<'_>, password: String) -> Result<()> {
    let app = app.inner().clone();
    let password = Secret::new(password);
    tauri::async_runtime::spawn_blocking(move || app.unlock(password))
        .await
        .map_err(|_| AppError::Storage)?
}
#[tauri::command]
fn server_list(app: App<'_>) -> Result<Vec<ServerView>> {
    app.servers()
}
#[tauri::command]
fn server_save(app: App<'_>, id: Option<String>, name: String, base_url: String) -> Result<String> {
    app.save_server(id.as_deref(), &name, &base_url)
}
#[tauri::command]
fn server_remove(app: App<'_>, server_id: String) -> Result<()> {
    app.remove_server(&server_id)
}
#[tauri::command]
fn server_select(app: App<'_>, server_id: String) -> Result<()> {
    app.select_server(&server_id)
}
#[tauri::command]
async fn server_test(
    app: App<'_>,
    handle: tauri::AppHandle,
    server_id: String,
) -> Result<ConnectionView> {
    let _ = handle.emit(
        "rei://connection-state",
        ConnectionView {
            server_id: server_id.clone(),
            state: ConnectionState::Connecting,
            reachable: false,
            authenticated: false,
            error: None,
        },
    );
    let result = app.test_server(&server_id).await?;
    let _ = handle.emit("rei://connection-state", result.clone());
    Ok(result)
}
#[tauri::command]
fn credential_set(app: App<'_>, server_id: String, credential: String) -> Result<()> {
    app.set_credential(&server_id, Secret::new(credential))
}
#[tauri::command]
fn credential_delete(app: App<'_>, server_id: String) -> Result<()> {
    app.delete_credential(&server_id)
}
#[tauri::command]
async fn projects_list(app: App<'_>, server_id: String) -> Result<Vec<ProjectDto>> {
    Ok(app
        .api(&server_id, true)?
        .projects()
        .await?
        .into_iter()
        .map(|p| ProjectDto {
            id: p.id,
            name: p.name,
            path: p.path,
        })
        .collect())
}
#[tauri::command]
async fn run_diagnostic_list(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
) -> Result<RunDiagnosticList> {
    app.api(&server_id, true)?
        .run_diagnostic_list(&project_id, session_id.as_deref())
        .await
}
#[tauri::command]
async fn run_diagnostic_detail(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
    run_id: String,
) -> Result<RunDiagnosticDetail> {
    app.api(&server_id, true)?
        .run_diagnostic_detail(&project_id, session_id.as_deref(), &run_id)
        .await
}
#[tauri::command]
async fn session_list(
    app: App<'_>,
    server_id: String,
    project_id: Option<String>,
    limit: Option<i32>,
    cursor: Option<String>,
) -> Result<SessionPageDto> {
    Ok(app
        .session_list(&server_id, project_id.as_deref(), limit, cursor)
        .await?
        .into())
}
#[tauri::command]
async fn session_get(
    app: App<'_>,
    server_id: String,
    session_id: String,
) -> Result<SessionSummaryDto> {
    Ok(app.session_get(&server_id, &session_id).await?.into())
}
#[tauri::command]
async fn session_turns(
    app: App<'_>,
    server_id: String,
    session_id: String,
    limit: Option<i32>,
    cursor: Option<String>,
) -> Result<TurnPageDto> {
    Ok(app
        .session_turns(&server_id, &session_id, limit, cursor)
        .await?
        .into())
}
#[tauri::command]
async fn session_open(
    app: App<'_>,
    server_id: String,
    session_id: String,
) -> Result<ConversationDto> {
    Ok(app.resume_session(&server_id, &session_id).await?.into())
}
#[tauri::command]
fn conversation_list(app: App<'_>) -> Vec<ConversationDto> {
    app.conversations
        .list()
        .into_iter()
        .map(Into::into)
        .collect()
}
#[tauri::command]
fn conversation_create(
    app: App<'_>,
    server_id: String,
    project_id: String,
    title: String,
) -> Result<ConversationDto> {
    Ok(app
        .conversations
        .create(&server_id, &project_id, &title)?
        .into())
}
#[tauri::command]
fn conversation_continue_new(app: App<'_>, conversation_id: String) -> Result<ConversationDto> {
    Ok(app.conversations.continue_as_new(&conversation_id)?.into())
}
#[tauri::command]
fn conversation_select(app: App<'_>, conversation_id: String) -> Result<()> {
    app.conversations.touch(&conversation_id)
}
#[tauri::command]
fn conversation_delete(app: App<'_>, conversation_id: String) -> Result<()> {
    app.delete_conversation(&conversation_id)
}
#[tauri::command]
async fn chat_submit(
    app: App<'_>,
    conversation_id: String,
    message: String,
    mode: Option<RunMode>,
) -> Result<RunView> {
    app.submit_mode(&conversation_id, &message, mode.unwrap_or_default())
        .await
}
#[tauri::command]
async fn chat_guidance_targets(app: App<'_>, conversation_id: String) -> Result<Vec<String>> {
    app.intervention_targets(&conversation_id).await
}
#[tauri::command]
async fn chat_guidance(
    app: App<'_>,
    conversation_id: String,
    run_id: String,
    message: String,
    automatic: Option<bool>,
) -> Result<()> {
    app.intervene_selected(
        &conversation_id,
        &run_id,
        &message,
        automatic.unwrap_or(false),
    )
    .await
}
#[tauri::command]
async fn run_get(app: App<'_>, server_id: String, run_id: String) -> Result<RunView> {
    app.runs
        .refresh(&server_id, &run_id, app.api(&server_id, true)?)
        .await
}
#[tauri::command]
async fn run_input(app: App<'_>, server_id: String, run_id: String, message: String) -> Result<()> {
    app.intervene(&server_id, &run_id, &message).await
}
#[tauri::command]
async fn run_subscribe(app: App<'_>, server_id: String, run_id: String) -> Result<()> {
    app.runs
        .subscribe(&server_id, &run_id, app.api(&server_id, true)?)
}
#[tauri::command]
fn run_unsubscribe(app: App<'_>, server_id: String, run_id: String) -> Result<()> {
    app.runs.unsubscribe(&server_id, &run_id)
}
#[tauri::command]
async fn run_cancel(app: App<'_>, server_id: String, run_id: String) -> Result<()> {
    app.runs
        .cancel(&server_id, &run_id, app.api(&server_id, true)?)
        .await
}
#[tauri::command]
fn run_list_active(app: App<'_>) -> Vec<RunView> {
    app.runs.active()
}
#[tauri::command]
fn notification_settings(
    app: App<'_>,
    handle: tauri::AppHandle,
    enabled: bool,
    flag: State<'_, Arc<AtomicBool>>,
) -> Result<bool> {
    let granted = !enabled
        || handle.notification().request_permission().ok()
            == Some(tauri::plugin::PermissionState::Granted);
    app.notifications(enabled && granted)?;
    flag.store(enabled && granted, Ordering::Relaxed);
    Ok(granted)
}

#[tauri::command]
async fn tasks_list(
    app: App<'_>,
    server_id: String,
    project_id: Option<String>,
    session_id: Option<String>,
    limit: Option<i32>,
    cursor: Option<String>,
) -> Result<TaskPage> {
    app.tasks_list(
        &server_id,
        project_id.as_deref(),
        session_id.as_deref(),
        limit,
        cursor,
    )
    .await
}

#[tauri::command]
async fn llm_endpoints(app: App<'_>, server_id: String) -> Result<Vec<LlmEndpoint>> {
    app.llm_endpoints(&server_id).await
}
#[tauri::command]
async fn llm_select(app: App<'_>, server_id: String, endpoint: String) -> Result<LlmEndpoint> {
    app.llm_select(&server_id, &endpoint).await
}
#[tauri::command]
async fn llm_models(app: App<'_>, server_id: String) -> Result<LlmModels> {
    app.llm_models(&server_id).await
}
#[tauri::command]
async fn llm_select_model(
    app: App<'_>,
    server_id: String,
    endpoint: String,
    model: String,
) -> Result<LlmModels> {
    app.llm_select_model(&server_id, &endpoint, &model).await
}
#[tauri::command]
async fn task_get(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
    task_id: String,
) -> Result<ManagedTask> {
    app.task_get(&server_id, &project_id, session_id.as_deref(), &task_id)
        .await
}
#[tauri::command]
async fn task_submit(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
    message: String,
) -> Result<ManagedTask> {
    app.task_submit(&server_id, &project_id, session_id.as_deref(), &message)
        .await
}
#[tauri::command]
async fn task_control(app: App<'_>, command: TaskControlCommand) -> Result<ManagedTask> {
    app.task_control(
        &command.server_id,
        TaskControl {
            project: &command.project_id,
            session: command.session_id.as_deref(),
            id: &command.task_id,
            run: command.expected_run_id.as_deref(),
            revision: command.expected_revision,
            action: command.action,
            message: command.message.as_deref(),
        },
    )
    .await
}

#[tauri::command]
async fn artifacts_list(
    app: App<'_>,
    server_id: String,
    project_id: Option<String>,
    session_id: Option<String>,
    run_id: Option<String>,
    limit: Option<i32>,
    cursor: Option<String>,
) -> Result<ArtifactPage> {
    app.artifacts_list(
        &server_id,
        project_id.as_deref(),
        session_id.as_deref(),
        run_id.as_deref(),
        limit,
        cursor,
    )
    .await
}
#[tauri::command]
async fn artifact_preview(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
    artifact_id: String,
) -> Result<ArtifactPreview> {
    app.artifact_preview(&server_id, &project_id, session_id.as_deref(), &artifact_id)
        .await
}
#[tauri::command]
async fn artifact_get(
    app: App<'_>,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
    artifact_id: String,
) -> Result<DeliveryArtifact> {
    app.artifact_get(&server_id, &project_id, session_id.as_deref(), &artifact_id)
        .await
}
#[tauri::command]
async fn artifact_save(
    app: App<'_>,
    handle: tauri::AppHandle,
    server_id: String,
    project_id: String,
    session_id: Option<String>,
    artifact_id: String,
) -> Result<ArtifactSaveReceipt> {
    let downloads = handle
        .path()
        .download_dir()
        .map_err(|_| AppError::Storage)?;
    app.artifact_save(
        &server_id,
        &project_id,
        session_id.as_deref(),
        &artifact_id,
        &downloads,
    )
    .await
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let builder = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_notification::init());

    // Register before configured windows are created so initial restoration runs.
    #[cfg(desktop)]
    let builder = builder.plugin(tauri_plugin_window_state::Builder::default().build());

    let result = builder
        .setup(|app| {
            let flag = Arc::new(AtomicBool::new(false));
            let handle = app.handle().clone();
            let data_directory = app.path().app_data_dir()?;
            let application = Application::open(
                data_directory.clone(),
                Arc::new(NativeObserver(handle.clone())),
                Arc::new(NativeNotifications {
                    app: handle,
                    enabled: flag.clone(),
                }),
            )
            .map_err(|_| {
                std::io::Error::other(format!(
                    "Could not read app.json in {}. Check access permissions and JSON format.",
                    data_directory.display()
                ))
            })?;
            flag.store(
                application.conversations.store.snapshot().notifications,
                Ordering::Relaxed,
            );
            app.manage(flag);
            app.manage(Arc::new(application));
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            artifacts_list,
            artifact_preview,
            artifact_get,
            artifact_save,
            tasks_list,
            llm_endpoints,
            llm_select,
            llm_models,
            llm_select_model,
            task_get,
            task_submit,
            task_control,
            workspace_execute,
            checkpoint_resume,
            checkpoint_track,
            goal_track,
            schedule_track,
            background_submit,
            app_snapshot,
            vault_unlock,
            server_list,
            server_save,
            server_remove,
            server_select,
            server_test,
            credential_set,
            credential_delete,
            projects_list,
            session_list,
            workflow_definitions,
            workflow_propose,
            workflow_save,
            workflow_approve,
            workflow_reject,
            workflow_run,
            workflow_runs,
            workflow_run_get,
            workflow_retry,
            workflow_cancel,
            run_diagnostic_list,
            run_diagnostic_detail,
            session_get,
            session_turns,
            session_open,
            conversation_list,
            conversation_create,
            conversation_continue_new,
            conversation_select,
            conversation_delete,
            chat_submit,
            chat_guidance_targets,
            chat_guidance,
            run_input,
            run_get,
            run_subscribe,
            run_unsubscribe,
            run_cancel,
            run_list_active,
            notification_settings
        ])
        .run(tauri::generate_context!());
    if let Err(error) = result {
        eprintln!("Rei Client could not start: {error}");
        #[cfg(windows)]
        show_windows_startup_error();
        std::process::exit(1);
    }
}

#[cfg(windows)]
fn show_windows_startup_error() {
    #[link(name = "user32")]
    extern "system" {
        fn MessageBoxW(window: isize, message: *const u16, title: *const u16, style: u32) -> i32;
    }

    let title: Vec<_> = "Rei Client\0".encode_utf16().collect();
    let message: Vec<_> = "Rei Client を起動できませんでした。アプリデータへのアクセス権限と app.json の形式を確認してください。\0"
        .encode_utf16()
        .collect();
    // The two UTF-16 buffers remain alive and nul-terminated for the duration of the call.
    unsafe { MessageBoxW(0, message.as_ptr(), title.as_ptr(), 0x10) };
}
