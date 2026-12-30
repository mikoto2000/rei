use super::*;

impl HttpReiClient {
    fn diagnostic_request(
        &self,
        path: &str,
        project: &str,
        session: Option<&str>,
    ) -> Result<reqwest::RequestBuilder> {
        let mut request = self
            .request(Method::GET, path, true)?
            .query(&[("projectId", project)]);
        if let Some(session) = session {
            request = request.query(&[("sessionId", session)]);
        }
        Ok(request)
    }

    pub(super) async fn diagnostic_list(
        &self,
        project: &str,
        session: Option<&str>,
    ) -> Result<RunDiagnosticList> {
        let request = self.diagnostic_request("/api/v1/run-diagnostics", project, session)?;
        let list: RunDiagnosticList = Self::json(request, Operation::Resource).await?;
        if list.project_id != project
            || list.session_id.as_deref() != session
            || list
                .runs
                .iter()
                .any(|run| run.project_id != project || run.session_id.as_deref() != session)
        {
            return Err(AppError::InvalidResponse);
        }
        Ok(list)
    }

    pub(super) async fn diagnostic_detail(
        &self,
        project: &str,
        session: Option<&str>,
        run: &str,
    ) -> Result<RunDiagnosticDetail> {
        let request = self
            .diagnostic_request("/api/v1/run-diagnostics/detail", project, session)?
            .query(&[("runId", run)]);
        let detail: RunDiagnosticDetail = Self::json(request, Operation::Resource).await?;
        if detail.project_id != project
            || detail.session_id.as_deref() != session
            || detail.run_id != run
            || match (&detail.availability, &detail.run) {
                (DiagnosticAvailability::Available, Some(state)) => {
                    state.project_id != project
                        || state.session_id.as_deref() != session
                        || state.run_id != run
                }
                (DiagnosticAvailability::Expired, None) => false,
                _ => true,
            }
        {
            return Err(AppError::InvalidResponse);
        }
        Ok(detail)
    }
}
