use axum::{
    extract::Query,
    http::{HeaderMap, Method, StatusCode},
    routing::get,
    Json, Router,
};
use rei_client_lib::{
    api::HttpReiClient,
    domain::{AppError, RunStatus, Secret},
    ports::ReiClient,
};
use serde_json::json;
use std::collections::HashMap;

const BASE: &str = "/api/v1/run-diagnostics";

async fn serve(router: Router) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move {
        axum::serve(listener, router).await.unwrap();
    });
    url
}

#[tokio::test]
async fn diagnostics_use_only_authenticated_scoped_get_and_project_typed_fields() {
    let url = serve(
        Router::new()
            .route(
                BASE,
                get(
                    |method: Method,
                     headers: HeaderMap,
                     Query(query): Query<HashMap<String, String>>| async move {
                        assert_eq!(method, Method::GET);
                        assert_eq!(headers["authorization"], "Bearer fixture-key");
                        assert_eq!(query.len(), 1);
                        assert_eq!(query["projectId"], "project");
                        Json(json!({
                            "projectId": "project", "sessionId": null, "runs": [],
                            "truncated": false, "prompt": "SECRET_MARKER"
                        }))
                    },
                ),
            )
            .route(
                &format!("{BASE}/detail"),
                get(
                    |method: Method,
                     headers: HeaderMap,
                     Query(query): Query<HashMap<String, String>>| async move {
                        assert_eq!(method, Method::GET);
                        assert_eq!(headers["authorization"], "Bearer fixture-key");
                        assert_eq!(query["projectId"], "project");
                        assert_eq!(query["sessionId"], "session:with+space &");
                        if query["runId"] == "missing" {
                            return (StatusCode::NOT_FOUND, Json(json!({})));
                        }
                        assert_eq!(query["runId"], "run:1");
                        let state = json!({
                            "projectId": "project", "sessionId": "session:with+space &",
                            "runId": "run:1", "status": "WAITING_APPROVAL",
                            "startedAt": "2026-10-06T12:00:00Z", "completedAt": null,
                            "prompt": "SECRET_MARKER"
                        });
                        (
                            StatusCode::OK,
                            Json(json!({
                                "projectId": "project", "sessionId": "session:with+space &",
                                "runId": "run:1", "availability": "AVAILABLE",
                                "observedAt": "2026-10-06T12:05:00Z", "run": state,
                                "stateSource": "LEDGER", "phases": [], "phasesTruncated": false,
                                "startObserved": false, "timingAvailability": "MISSING",
                                "wallElapsedMillis": 300000, "toolResult": "SECRET_MARKER"
                            })),
                        )
                    },
                ),
            ),
    )
    .await;
    let anonymous = HttpReiClient::new(&url, None).unwrap();
    assert_eq!(
        anonymous
            .run_diagnostic_list("project", None)
            .await
            .unwrap_err(),
        AppError::AuthenticationFailed
    );
    let client = HttpReiClient::new(&url, Some(Secret::new("fixture-key".into()))).unwrap();
    let list = client.run_diagnostic_list("project", None).await.unwrap();
    assert!(!serde_json::to_string(&list)
        .unwrap()
        .contains("SECRET_MARKER"));
    let detail = client
        .run_diagnostic_detail("project", Some("session:with+space &"), "run:1")
        .await
        .unwrap();
    assert_eq!(
        detail.run.as_ref().unwrap().status,
        RunStatus::WaitingApproval
    );
    assert!(!serde_json::to_string(&detail)
        .unwrap()
        .contains("SECRET_MARKER"));
    assert_eq!(
        client
            .run_diagnostic_detail("project", Some("session:with+space &"), "missing")
            .await
            .unwrap_err(),
        AppError::NotFound
    );
}

#[tokio::test]
async fn diagnostics_reject_response_from_a_different_scope() {
    let url = serve(Router::new().route(
        BASE,
        get(|| async {
            Json(json!({
                "projectId": "project", "sessionId": null, "truncated": false,
                "runs": [{"projectId": "other", "sessionId": null, "runId": "same", "status": "RUNNING"}]
            }))
        }),
    ))
    .await;
    let client = HttpReiClient::new(&url, Some(Secret::new("fixture-key".into()))).unwrap();
    assert_eq!(
        client
            .run_diagnostic_list("project", None)
            .await
            .unwrap_err(),
        AppError::InvalidResponse
    );
}
