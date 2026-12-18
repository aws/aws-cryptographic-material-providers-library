//! rpcv2Cbor HTTP wire layer.

use crate::error::ServerError;
use crate::handlers::AppState;
use crate::model::*;
use axum::body::{Body, Bytes};
use axum::extract::{Path, State};
use axum::http::{header, HeaderMap, StatusCode};
use axum::response::Response;
use axum::routing::post;
use axum::Router;
use serde::de::DeserializeOwned;
use serde::Serialize;
use std::sync::Arc;

/// Build the router. Shared with tests so they can drive the real wire in-process.
pub fn app(state: Arc<AppState>) -> Router {
    let router = Router::new().route("/service/:service/operation/:operation", post(dispatch));
    #[cfg(testserver_coverage)]
    let router = router.route("/control/coverage", post(crate::control::dump_coverage));
    #[cfg(testserver_mutants)]
    let router = router.route("/control/mutant", post(crate::control::set_mutant));
    router.with_state(state)
}

async fn dispatch(
    State(state): State<Arc<AppState>>,
    Path((service, operation)): Path<(String, String)>,
    headers: HeaderMap,
    body: Bytes,
) -> Response {
    if service != "MPLTestServer" {
        return error_response(&ServerError::generic(format!(
            "unknown service: {service}; expected MPLTestServer"
        )));
    }
    let protocol_ok = headers
        .get("smithy-protocol")
        .and_then(|value| value.to_str().ok())
        == Some("rpc-v2-cbor");
    if !protocol_ok {
        return error_response(&ServerError::generic(
            "missing or invalid smithy-protocol header; expected rpc-v2-cbor",
        ));
    }
    let content_type_ok = headers
        .get(header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        == Some("application/cbor");
    if !content_type_ok {
        return error_response(&ServerError::generic(
            "missing or invalid content-type; expected application/cbor",
        ));
    }

    // The operation runs in its own task, so a panic in the MPL comes back as a
    // JoinError here instead of dropping the connection.
    let outcome = match tokio::spawn(run(state, operation, body)).await {
        Ok(outcome) => outcome,
        Err(e) if e.is_panic() => Err(ServerError::crash(crate::control::panic_message(
            e.into_panic(),
        ))),
        Err(e) => Err(ServerError::generic(format!(
            "the operation did not finish: {e}"
        ))),
    };

    match outcome {
        Ok(body) => build(StatusCode::OK, body),
        Err(e) => error_response(&e),
    }
}

/// Runs one operation; returns its encoded response.
async fn run(state: Arc<AppState>, operation: String, body: Bytes) -> Result<Vec<u8>, ServerError> {
    match operation.as_str() {
        "CreateRawAesKeyring" => match decode::<CreateRawAesKeyringRequest>(&body) {
            Ok(req) => state
                .create_raw_aes_keyring(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "CreateStaticKeyring" => match decode::<CreateStaticKeyringRequest>(&body) {
            Ok(req) => state
                .create_static_keyring(req)
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "CreateDefaultCmm" => match decode::<CreateDefaultCmmRequest>(&body) {
            Ok(req) => state
                .create_default_cmm(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "CreateKeyStoreClient" => match decode::<CreateKeyStoreClientRequest>(&body) {
            Ok(req) => state
                .create_key_store_client(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "CreateCryptographicMaterialsCache" => {
            match decode::<CreateCryptographicMaterialsCacheRequest>(&body) {
                Ok(req) => state
                    .create_cryptographic_materials_cache(req)
                    .await
                    .and_then(|resp| encode(&resp)),
                Err(e) => Err(e),
            }
        }
        "PutCacheEntry" => match decode::<PutCacheEntryRequest>(&body) {
            Ok(req) => state
                .put_cache_entry(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "GetCacheEntry" => match decode::<GetCacheEntryRequest>(&body) {
            Ok(req) => state
                .get_cache_entry(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "DeleteCacheEntry" => match decode::<DeleteCacheEntryRequest>(&body) {
            Ok(req) => state
                .delete_cache_entry(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "UpdateUsageMetadata" => match decode::<UpdateUsageMetadataRequest>(&body) {
            Ok(req) => state
                .update_usage_metadata(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "CreateAwsKmsHierarchicalKeyring" => {
            match decode::<CreateAwsKmsHierarchicalKeyringRequest>(&body) {
                Ok(req) => state
                    .create_aws_kms_hierarchical_keyring(req)
                    .await
                    .and_then(|resp| encode(&resp)),
                Err(e) => Err(e),
            }
        }
        "InitializeEncryptionMaterials" => {
            match decode::<InitializeEncryptionMaterialsRequest>(&body) {
                Ok(req) => state
                    .initialize_encryption_materials(req)
                    .await
                    .and_then(|resp| encode(&resp)),
                Err(e) => Err(e),
            }
        }
        "InitializeDecryptionMaterials" => {
            match decode::<InitializeDecryptionMaterialsRequest>(&body) {
                Ok(req) => state
                    .initialize_decryption_materials(req)
                    .await
                    .and_then(|resp| encode(&resp)),
                Err(e) => Err(e),
            }
        }
        "OnEncrypt" => match decode::<OnEncryptRequest>(&body) {
            Ok(req) => state.on_encrypt(req).await.and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "OnDecrypt" => match decode::<OnDecryptRequest>(&body) {
            Ok(req) => state.on_decrypt(req).await.and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "GetEncryptionMaterials" => match decode::<GetEncryptionMaterialsRequest>(&body) {
            Ok(req) => state
                .get_encryption_materials(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "DecryptMaterials" => match decode::<DecryptMaterialsRequest>(&body) {
            Ok(req) => state
                .decrypt_materials(req)
                .await
                .and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        "GetProcessCpuTime" => match decode::<GetProcessCpuTimeRequest>(&body) {
            Ok(_) => crate::handlers::get_process_cpu_time().and_then(|resp| encode(&resp)),
            Err(e) => Err(e),
        },
        other => Err(ServerError::generic(format!("unknown operation: {other}"))),
    }
}

fn decode<T: DeserializeOwned>(bytes: &[u8]) -> Result<T, ServerError> {
    ciborium::from_reader(bytes)
        .map_err(|e| ServerError::generic(format!("failed to decode CBOR request: {e}")))
}

fn encode<T: Serialize>(value: &T) -> Result<Vec<u8>, ServerError> {
    let mut buf = Vec::new();
    ciborium::into_writer(value, &mut buf)
        .map_err(|e| ServerError::generic(format!("failed to encode CBOR response: {e}")))?;
    Ok(buf)
}

fn error_response(error: &ServerError) -> Response {
    build(StatusCode::BAD_REQUEST, error.to_cbor())
}

fn build(status: StatusCode, body: Vec<u8>) -> Response {
    Response::builder()
        .status(status)
        .header("smithy-protocol", "rpc-v2-cbor")
        .header(header::CONTENT_TYPE, "application/cbor")
        .body(Body::from(body))
        .expect("response builder")
}
