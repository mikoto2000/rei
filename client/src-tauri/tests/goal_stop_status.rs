use axum::{extract::Path, http::HeaderMap, routing::get, Json, Router};
use rei_client_lib::{api::HttpReiClient, domain::*, ports::ReiClient};
use serde_json::json;

#[tokio::test]
async fn native_goal_stop_status_checks_the_requested_receipt_id() {
    let asked = "00000000-0000-4000-8000-000000000002";
    let foreign = "00000000-0000-4000-8000-000000000003";
    let app = Router::new().route(
        "/api/v1/projects/p/goals/{id}/stops/{request}",
        get(
            move |Path((id, request)): Path<(String, String)>, headers: HeaderMap| async move {
                assert_eq!(request, asked);
                assert_eq!(headers["authorization"], "Bearer synthetic");
                let mut receipt = json!({
                    "requestId": asked, "target": {"generation": 2, "runId": "goal-run"},
                    "acceptance": "ACCEPTED", "savedGoalState": "CANCELLED",
                    "requestResult": "CANCELLED", "runState": "CANCELLED",
                    "externalState": "UNKNOWN", "diagnostic": null
                });
                match id.as_str() {
                    "matching" => {}
                    "foreign" => receipt["requestId"] = json!(foreign),
                    "missing" => {
                        receipt.as_object_mut().unwrap().remove("requestId");
                    }
                    _ => unreachable!(),
                }
                Json(receipt)
            },
        ),
    );
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    let task = tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    let api = HttpReiClient::new(&url, Some(Secret::new("synthetic".into()))).unwrap();
    let status = |id: &str| {
        api.workspace(WorkspaceOperation::GoalStopStatus {
            project_id: "p".into(),
            id: id.into(),
            request_id: asked.parse().unwrap(),
        })
    };
    let matching = status("matching").await.unwrap();
    assert_eq!(matching.items[0].id.as_deref(), Some("matching"));
    let fields = &matching.items[0].fields;
    assert!(fields.contains(&("Stop request".into(), asked.into())));
    assert!(fields.contains(&("Stop result".into(), "CANCELLED".into())));
    assert!(fields.contains(&("Original Run state".into(), "CANCELLED".into())));
    assert!(fields.contains(&("External state".into(), "UNKNOWN".into())));
    println!("matching: {asked} / CANCELLED");
    for id in ["foreign", "missing"] {
        assert_eq!(
            status(id).await.unwrap_err(),
            AppError::InvalidResponse,
            "{id}"
        );
        println!("{id}: InvalidResponse");
    }
    task.abort();
}
