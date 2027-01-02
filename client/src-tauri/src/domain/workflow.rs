use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct WorkflowDefinition {
    pub id: String,
    pub project_id: String,
    pub session_id: Option<String>,
    pub title: String,
    pub source_json: String,
    pub status: String,
    pub created_by: String,
    pub created_at: String,
    pub updated_at: String,
    pub approved_by: Option<String>,
    pub approved_at: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct WorkflowStepResult {
    pub step_id: String,
    pub state: String,
    pub assignee_kind: Option<String>,
    pub assignee_label: Option<String>,
    pub output: Option<String>,
    pub detail: Option<String>,
    pub attempts: i32,
    pub started_at: Option<String>,
    pub completed_at: Option<String>,
    pub team_run_id: Option<String>,
    pub sub_agent_run_id: Option<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct WorkflowRun {
    pub id: String,
    pub definition_id: String,
    pub project_id: String,
    pub session_id: Option<String>,
    pub title: String,
    pub source_json: String,
    pub status: String,
    pub run_id: String,
    pub owner_run_id: Option<String>,
    pub plan_hash: Option<String>,
    pub checkpoint_json: Option<String>,
    pub attempt_count: i32,
    pub created_at: String,
    pub updated_at: String,
    pub completed_at: Option<String>,
    pub steps: Vec<WorkflowStepResult>,
}
