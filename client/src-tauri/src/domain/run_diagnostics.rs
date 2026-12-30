use super::RunStatus;
use serde::{Deserialize, Serialize};

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RunDiagnosticState {
    pub project_id: String,
    pub session_id: Option<String>,
    pub run_id: String,
    pub status: RunStatus,
    pub started_at: Option<String>,
    pub completed_at: Option<String>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RunDiagnosticList {
    pub project_id: String,
    pub session_id: Option<String>,
    pub runs: Vec<RunDiagnosticState>,
    pub truncated: bool,
}

#[derive(Debug, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum DiagnosticAvailability {
    Available,
    Expired,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum DiagnosticStateSource {
    Ledger,
    TerminalEvent,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum TimingAvailability {
    Recorded,
    Disabled,
    Expired,
    Missing,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct DiagnosticPhase {
    #[serde(rename = "type")]
    pub event_type: String,
    pub at: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DiagnosticActivity {
    pub awaiting_llm: u32,
    pub receiving_llm: u32,
    pub processing_tools: u32,
    pub incomplete: bool,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct DiagnosticTaskCounts {
    pub completed: u32,
    pub pending: u32,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DiagnosticTiming {
    pub elapsed_nanos: u64,
    pub incomplete: bool,
    pub summary: DiagnosticTimingSummary,
    pub categories: Vec<DiagnosticTimingCategory>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DiagnosticTimingSummary {
    pub work_nanos: u64,
    pub occupied_nanos: u64,
    pub overlap_nanos: u64,
    pub cross_category_overlap_nanos: u64,
    pub unmeasured_nanos: u64,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DiagnosticTimingCategory {
    pub category: String,
    pub spans: u32,
    pub occupied_nanos: u64,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RunDiagnosticDetail {
    pub project_id: String,
    pub session_id: Option<String>,
    pub run_id: String,
    pub availability: DiagnosticAvailability,
    pub observed_at: String,
    pub run: Option<RunDiagnosticState>,
    pub state_source: Option<DiagnosticStateSource>,
    pub failure_code: Option<String>,
    pub last_progress: Option<DiagnosticPhase>,
    pub phases: Vec<DiagnosticPhase>,
    pub phases_truncated: bool,
    pub start_observed: bool,
    pub activity: Option<DiagnosticActivity>,
    pub tasks: Option<DiagnosticTaskCounts>,
    pub timing_availability: Option<TimingAvailability>,
    pub timing: Option<DiagnosticTiming>,
    pub wall_elapsed_millis: Option<u64>,
}
