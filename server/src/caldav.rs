use chrono::{Duration, NaiveDate, NaiveDateTime};
use rusqlite::{params, Connection, OptionalExtension};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::HashMap;

use crate::db::{now_iso, ApiError, Db};
use crate::http::{api_err_res, extract_api_key, percent_decode, AppState, HttpResponse};

const DAV_HEADER: &str = "1, 2, 3, calendar-access";
const ALLOW_HEADER: &str = "OPTIONS, GET, HEAD, PUT, DELETE, PROPFIND, PROPPATCH, REPORT, MKCALENDAR";

#[derive(Clone, Debug)]
struct CalCollection {
    id: String,
    name: String,
    color_hex: String, // #RRGGBBFF
    ctag: String,
}

#[derive(Clone, Debug)]
struct CalItem {
    uid: String,
    etag: String,
    ics: String,
}

fn etag_matches_header(raw_hdr: &str, current_etag: Option<&str>) -> bool {
    let trimmed = raw_hdr.trim();
    if trimmed == "*" {
        return current_etag.is_some();
    }
    let Some(cur) = current_etag else {
        return false;
    };
    for part in trimmed.split(',') {
        let p = part.trim();
        let no_weak = p.strip_prefix("W/").or_else(|| p.strip_prefix("w/")).unwrap_or(p).trim();
        let unquoted = no_weak.trim_matches('"');
        if unquoted == cur {
            return true;
        }
    }
    false
}

fn precondition_failed_caldav() -> HttpResponse {
    HttpResponse::with_headers(
        412,
        "text/plain; charset=utf-8",
        dav_headers(Vec::new()),
        b"Precondition Failed (ETag mismatch)".to_vec(),
    )
}

pub fn is_caldav_request(method: &str, path: &str) -> bool {
    if path == "/.well-known/caldav"
        || path == "/.well-known/caldav/"
        || path == "/caldav"
        || path.starts_with("/caldav/")
    {
        return true;
    }
    if path == "/" && matches!(method, "OPTIONS" | "PROPFIND" | "PROPPATCH" | "REPORT" | "MKCALENDAR") {
        return true;
    }
    false
}

fn dav_headers(mut extra: Vec<(String, String)>) -> Vec<(String, String)> {
    extra.push(("DAV".to_string(), DAV_HEADER.to_string()));
    extra.push(("Allow".to_string(), ALLOW_HEADER.to_string()));
    extra
}

fn xml_multistatus(inner_responses: &str) -> HttpResponse {
    let xml = format!(
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<D:multistatus xmlns:D=\"DAV:\" xmlns:C=\"urn:ietf:params:xml:ns:caldav\" xmlns:CS=\"http://calendarserver.org/ns/\" xmlns:A=\"http://apple.com/ns/ical/\">\n{}</D:multistatus>",
        inner_responses
    );
    HttpResponse::with_headers(
        207,
        "application/xml; charset=utf-8",
        dav_headers(Vec::new()),
        xml.into_bytes(),
    )
}

fn unauthorized_caldav() -> HttpResponse {
    HttpResponse::with_headers(
        401,
        "text/plain; charset=utf-8",
        dav_headers(vec![(
            "WWW-Authenticate".to_string(),
            "Basic realm=\"LaPlace List CalDAV\", charset=\"UTF-8\"".to_string(),
        )]),
        b"CalDAV authentication required (Username: any, Password: your LaPlace API Key)".to_vec(),
    )
}

pub fn handle_caldav(
    method: &str,
    path: &str,
    query: &HashMap<String, String>,
    headers: &HashMap<String, String>,
    body_bytes: &[u8],
    state: &AppState,
) -> HttpResponse {
    // 1. OPTIONS preflight / capability check
    if method == "OPTIONS" {
        return HttpResponse::with_headers(200, "", dav_headers(Vec::new()), Vec::new());
    }

    // 2. RFC 6764 Well-Known CalDAV Discovery -> 301 Redirect to /caldav/
    if path == "/.well-known/caldav" || path == "/.well-known/caldav/" {
        return HttpResponse::with_headers(
            301,
            "text/plain; charset=utf-8",
            dav_headers(vec![("Location".to_string(), "/caldav/".to_string())]),
            Vec::new(),
        );
    }

    // 3. Authenticate via HTTP Basic (Password = API Key) or Bearer / api_key
    let Some(key_info) = extract_api_key(headers, query).as_deref().and_then(|k| state.db.verify_api_key(k)) else {
        return unauthorized_caldav();
    };
    let user_id = key_info.user_id.as_str();

    let depth = headers
        .get("depth")
        .map(|s| s.trim().to_ascii_lowercase())
        .unwrap_or_else(|| "1".to_string());
    let body_str = String::from_utf8_lossy(body_bytes);

    let trimmed = path.trim_end_matches('/');

    // 4. Service Root (`/` or `/caldav`) -> points client to Principal & Calendar Home
    if trimmed.is_empty() || trimmed == "/caldav" {
        if method == "PROPFIND" {
            let href = if trimmed.is_empty() { "/" } else { "/caldav/" };
            return xml_multistatus(&render_root_response(href));
        }
        if method == "GET" || method == "HEAD" {
            return match state.db.read(|tx| Ok(generate_full_ics_feed(tx, user_id, None))) {
                Ok((ics, _)) => HttpResponse::with_headers(
                    200,
                    "text/calendar; charset=utf-8",
                    dav_headers(Vec::new()),
                    ics.into_bytes(),
                ),
                Err(e) => api_err_res(e),
            };
        }
        return HttpResponse::with_headers(
            405,
            "text/plain; charset=utf-8",
            dav_headers(Vec::new()),
            b"Method Not Allowed".to_vec(),
        );
    }

    // 5. Principal Discovery (`/caldav/principals` or `/caldav/principals/<user>`)
    if trimmed == "/caldav/principals" || trimmed.starts_with("/caldav/principals/") {
        if method == "PROPFIND" {
            let href = format!("{}/", trimmed);
            return xml_multistatus(&render_principal_response(&href));
        }
        return HttpResponse::with_headers(200, "text/plain; charset=utf-8", dav_headers(Vec::new()), Vec::new());
    }

    // 6. Calendar Home Set (`/caldav/calendars` or `/caldav/calendars/<user>`)
    let segs: Vec<&str> = trimmed.trim_start_matches('/').split('/').collect();
    if segs.len() == 2 && segs[0] == "caldav" && segs[1] == "calendars" {
        if method == "PROPFIND" {
            return match state.db.read(|tx| Ok(load_collections(tx, user_id))) {
                Ok((cols, _)) => {
                    let mut out = render_home_response("/caldav/calendars/user/");
                    if depth != "0" {
                        for c in &cols {
                            out.push_str(&render_collection_response(c));
                        }
                    }
                    xml_multistatus(&out)
                }
                Err(e) => api_err_res(e),
            };
        }
    }

    if segs.len() == 3 && segs[0] == "caldav" && segs[1] == "calendars" {
        let user_seg = segs[2];
        let home_href = format!("/caldav/calendars/{}/", xml_escape(user_seg));
        if method == "PROPFIND" {
            return match state.db.read(|tx| Ok(load_collections(tx, user_id))) {
                Ok((cols, _)) => {
                    let mut out = render_home_response(&home_href);
                    if depth != "0" {
                        for c in &cols {
                            out.push_str(&render_collection_response_with_user(c, user_seg));
                        }
                    }
                    xml_multistatus(&out)
                }
                Err(e) => api_err_res(e),
            };
        }
        return HttpResponse::with_headers(405, "text/plain; charset=utf-8", dav_headers(Vec::new()), Vec::new());
    }

    // 7. Individual Calendar Collection (`/caldav/calendars/<user>/<cal_id>`)
    if segs.len() == 4 && segs[0] == "caldav" && segs[1] == "calendars" {
        let user_seg = segs[2];
        let raw_cal = segs[3];
        let cal_id = raw_cal.strip_suffix(".ics").unwrap_or(raw_cal);

        if method == "MKCALENDAR" {
            let display = extract_xml_tag_text(&body_str, "displayname")
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| cal_id.to_string());
            let color = extract_xml_tag_text(&body_str, "calendar-color")
                .map(|c| normalize_hex_color(&c))
                .unwrap_or_else(|| "#3B82F6".to_string());
            let ts = now_iso();
            return match state.db.mutate(|tx| {
                let existing_owner: Option<String> = tx
                    .query_row("SELECT user_id FROM calendars WHERE id=?1", params![cal_id], |r| r.get(0))
                    .optional()?;
                if let Some(owner) = existing_owner {
                    if owner != user_id {
                        return Err(ApiError::Conflict("CALENDAR_ID_CONFLICT", "Calendar ID already exists".into()));
                    }
                    return Ok(());
                }
                tx.execute(
                    "INSERT INTO calendars (id, user_id, name, color, is_default, is_visible, sort_order, created_at, updated_at)
                     VALUES (?1, ?2, ?3, ?4, 0, 1, 99, ?5, ?6)",
                    params![cal_id, user_id, display, color, ts, ts],
                )?;
                Ok(())
            }) {
                Ok(((), seq)) => {
                    state.ws.broadcast(user_id, "calendar", "create", Some(cal_id), seq);
                    HttpResponse::with_headers(201, "", dav_headers(Vec::new()), Vec::new())
                }
                Err(e) => api_err_res(e),
            };
        }

        match method {
            "PROPPATCH" => {
                let next_name = extract_xml_tag_text(&body_str, "displayname").filter(|s| !s.is_empty());
                let next_color = extract_xml_tag_text(&body_str, "calendar-color").map(|c| normalize_hex_color(&c));
                let res = state.db.mutate(|tx| {
                    let cols = load_collections(tx, user_id);
                    let Some(col) = cols.into_iter().find(|c| c.id == cal_id) else {
                        return Err(ApiError::NotFound("CALENDAR_NOT_FOUND"));
                    };
                    if next_name.is_some() || next_color.is_some() {
                        let ts = now_iso();
                        let n = next_name.unwrap_or(col.name);
                        let c = next_color.unwrap_or_else(|| col.color_hex[..7].to_string());
                        tx.execute(
                            "UPDATE calendars SET name=?1, color=?2, updated_at=?3 WHERE id=?4 AND user_id=?5",
                            params![n, c, ts, cal_id, user_id],
                        )?;
                        return Ok(true);
                    }
                    Ok(false)
                });
                match res {
                    Ok((changed, seq)) => {
                        if changed {
                            state.ws.broadcast(user_id, "calendar", "update", Some(cal_id), seq);
                        }
                        let href = format!("/caldav/calendars/{}/{}/", xml_escape(user_seg), xml_escape(cal_id));
                        let resp_xml = format!(
                            "<D:response><D:href>{}</D:href><D:propstat><D:prop><D:displayname/></D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>\n",
                            href
                        );
                        return xml_multistatus(&resp_xml);
                    }
                    Err(ApiError::NotFound(_)) => {
                        return HttpResponse::with_headers(
                            404,
                            "text/plain; charset=utf-8",
                            dav_headers(Vec::new()),
                            b"Calendar Not Found".to_vec(),
                        );
                    }
                    Err(e) => return api_err_res(e),
                }
            }
            "DELETE" => {
                return match state.db.mutate(|tx| {
                    let is_def: Option<i64> = tx
                        .query_row(
                            "SELECT is_default FROM calendars WHERE id=?1 AND user_id=?2",
                            params![cal_id, user_id],
                            |r| r.get(0),
                        )
                        .optional()?;
                    match is_def {
                        None => Err(ApiError::NotFound("CALENDAR_NOT_FOUND")),
                        Some(1) => Err(ApiError::Forbidden("CANNOT_DELETE_DEFAULT")),
                        _ => {
                            tx.execute(
                                "DELETE FROM calendar_subscriptions WHERE calendar_id=?1 AND user_id=?2",
                                params![cal_id, user_id],
                            )?;
                            tx.execute(
                                "DELETE FROM calendar_events WHERE calendar_id=?1 AND user_id=?2",
                                params![cal_id, user_id],
                            )?;
                            tx.execute(
                                "DELETE FROM calendars WHERE id=?1 AND user_id=?2",
                                params![cal_id, user_id],
                            )?;
                            Ok(())
                        }
                    }
                }) {
                    Ok(((), seq)) => {
                        state.ws.broadcast(user_id, "calendar", "delete", Some(cal_id), seq);
                        HttpResponse::with_headers(204, "", dav_headers(Vec::new()), Vec::new())
                    }
                    Err(ApiError::NotFound(_)) => HttpResponse::with_headers(
                        404,
                        "text/plain; charset=utf-8",
                        dav_headers(Vec::new()),
                        b"Calendar Not Found".to_vec(),
                    ),
                    Err(ApiError::Forbidden(_)) => HttpResponse::with_headers(
                        403,
                        "text/plain; charset=utf-8",
                        dav_headers(Vec::new()),
                        b"Forbidden".to_vec(),
                    ),
                    Err(e) => api_err_res(e),
                };
            }
            "GET" | "HEAD" | "PROPFIND" | "REPORT" => {
                return match state.db.read(|tx| {
                    let cols = load_collections(tx, user_id);
                    let Some(col) = cols.into_iter().find(|c| c.id == cal_id) else {
                        return Err(ApiError::NotFound("CALENDAR_NOT_FOUND"));
                    };
                    let resp = match method {
                        "GET" | "HEAD" => {
                            let ics = generate_full_ics_feed(tx, user_id, Some(cal_id));
                            HttpResponse::with_headers(
                                200,
                                "text/calendar; charset=utf-8",
                                dav_headers(vec![("ETag".to_string(), format!("\"{}\"", col.ctag))]),
                                ics.into_bytes(),
                            )
                        }
                        "PROPFIND" => {
                            let mut out = render_collection_response_with_user(&col, user_seg);
                            if depth != "0" {
                                let want_data = body_str.contains("calendar-data");
                                let items = load_calendar_items(tx, user_id, cal_id);
                                for item in &items {
                                    let item_href = format!(
                                        "/caldav/calendars/{}/{}/{}.ics",
                                        xml_escape(user_seg),
                                        xml_escape(cal_id),
                                        xml_escape(&item.uid)
                                    );
                                    out.push_str(&render_item_response(&item_href, item, want_data));
                                }
                            }
                            xml_multistatus(&out)
                        }
                        _ => handle_calendar_report(tx, user_id, user_seg, &col, &body_str),
                    };
                    Ok(resp)
                }) {
                    Ok((resp, _)) => resp,
                    Err(ApiError::NotFound(_)) => HttpResponse::with_headers(
                        404,
                        "text/plain; charset=utf-8",
                        dav_headers(Vec::new()),
                        b"Calendar Not Found".to_vec(),
                    ),
                    Err(e) => api_err_res(e),
                };
            }
            _ => {
                return HttpResponse::with_headers(405, "text/plain; charset=utf-8", dav_headers(Vec::new()), Vec::new());
            }
        }
    }

    // 8. Individual Calendar Object Resource (`/caldav/calendars/<user>/<cal_id>/<uid>.ics`)
    if segs.len() == 5 && segs[0] == "caldav" && segs[1] == "calendars" {
        let cal_id = segs[3];
        let raw_file = segs[4];
        let uid = raw_file.strip_suffix(".ics").unwrap_or(raw_file);

        match method {
            "GET" | "HEAD" => {
                return match state.db.read(|tx| {
                    let items = load_calendar_items(tx, user_id, cal_id);
                    Ok(items.into_iter().find(|i| i.uid == uid))
                }) {
                    Ok((Some(item), _)) => {
                        let etag_hdr = format!("\"{}\"", item.etag);
                        if let Some(inm) = headers.get("if-none-match") {
                            if etag_matches_header(inm, Some(&item.etag)) {
                                return HttpResponse::with_headers(
                                    304,
                                    "",
                                    dav_headers(vec![("ETag".to_string(), etag_hdr)]),
                                    Vec::new(),
                                );
                            }
                        }
                        HttpResponse::with_headers(
                            200,
                            "text/calendar; charset=utf-8; component=VEVENT",
                            dav_headers(vec![("ETag".to_string(), etag_hdr)]),
                            item.ics.into_bytes(),
                        )
                    }
                    Ok((None, _)) => HttpResponse::with_headers(
                        404,
                        "text/plain; charset=utf-8",
                        dav_headers(Vec::new()),
                        b"Not Found".to_vec(),
                    ),
                    Err(e) => api_err_res(e),
                };
            }
            "PUT" => {
                let if_match = headers.get("if-match").cloned();
                let if_none_match = headers.get("if-none-match").cloned();
                let res = state.db.mutate(|tx| {
                    let existing_row: Option<(String, String, i64)> = tx
                        .query_row(
                            "SELECT user_id, updated_at, is_deleted FROM calendar_events WHERE id=?1",
                            params![uid],
                            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
                        )
                        .optional()?;
                    if let Some((ref owner, _, _)) = existing_row {
                        if owner != user_id {
                            return Err(ApiError::Conflict("EVENT_UID_CONFLICT", "Event UID conflict".into()));
                        }
                    }
                    let cur_upd = existing_row.and_then(|(_, u, del)| if del == 0 { Some(u) } else { None });
                    let cur_etag = cur_upd.as_ref().map(|u| short_hash(&format!("{}:{}", uid, u)));

                    if let Some(ref inm) = if_none_match {
                        if inm.trim() == "*" && cur_etag.is_some() {
                            return Err(ApiError::PreconditionFailed);
                        }
                    }
                    if let Some(ref im) = if_match {
                        if !etag_matches_header(im, cur_etag.as_deref()) {
                            return Err(ApiError::PreconditionFailed);
                        }
                    }

                    upsert_ics_into_event(tx, user_id, cal_id, uid, &body_str)
                        .map_err(|msg| ApiError::BadRequest("INVALID_ICS", msg))
                });
                match res {
                    Ok(((created, etag), seq)) => {
                        state
                            .ws
                            .broadcast(user_id, "calendar_event", if created { "create" } else { "update" }, Some(uid), seq);
                        return HttpResponse::with_headers(
                            if created { 201 } else { 204 },
                            "",
                            dav_headers(vec![("ETag".to_string(), format!("\"{}\"", etag))]),
                            Vec::new(),
                        );
                    }
                    Err(ApiError::PreconditionFailed) => return precondition_failed_caldav(),
                    Err(ApiError::BadRequest(_, msg)) => {
                        return HttpResponse::with_headers(
                            400,
                            "text/plain; charset=utf-8",
                            dav_headers(Vec::new()),
                            msg.into_bytes(),
                        );
                    }
                    Err(e) => return api_err_res(e),
                }
            }
            "DELETE" => {
                let if_match = headers.get("if-match").cloned();
                return match state.db.mutate(|tx| {
                    let cur_upd: Option<String> = tx
                        .query_row(
                            "SELECT updated_at FROM calendar_events WHERE id=?1 AND user_id=?2 AND is_deleted=0",
                            params![uid, user_id],
                            |r| r.get(0),
                        )
                        .optional()?;
                    let cur_etag = cur_upd.as_ref().map(|u| short_hash(&format!("{}:{}", uid, u)));
                    if let Some(ref im) = if_match {
                        if !etag_matches_header(im, cur_etag.as_deref()) {
                            return Err(ApiError::PreconditionFailed);
                        }
                    }
                    if cur_etag.is_none() {
                        return Err(ApiError::NotFound("NOT_FOUND"));
                    }
                    let ts = now_iso();
                    tx.execute(
                        "UPDATE calendar_events SET is_deleted=1, updated_at=?1 WHERE id=?2 AND user_id=?3 AND is_deleted=0",
                        params![ts, uid, user_id],
                    )?;
                    Ok(())
                }) {
                    Ok(((), seq)) => {
                        state.ws.broadcast(user_id, "calendar_event", "delete", Some(uid), seq);
                        HttpResponse::with_headers(204, "", dav_headers(Vec::new()), Vec::new())
                    }
                    Err(ApiError::PreconditionFailed) => precondition_failed_caldav(),
                    Err(ApiError::NotFound(_)) => HttpResponse::with_headers(
                        404,
                        "text/plain; charset=utf-8",
                        dav_headers(Vec::new()),
                        b"Not Found".to_vec(),
                    ),
                    Err(e) => api_err_res(e),
                };
            }
            "PROPFIND" => {
                return match state.db.read(|tx| {
                    let items = load_calendar_items(tx, user_id, cal_id);
                    Ok(items.into_iter().find(|i| i.uid == uid))
                }) {
                    Ok((Some(item), _)) => {
                        let href = format!(
                            "/caldav/calendars/{}/{}/{}.ics",
                            xml_escape(segs[2]),
                            xml_escape(cal_id),
                            xml_escape(uid)
                        );
                        xml_multistatus(&render_item_response(&href, &item, body_str.contains("calendar-data")))
                    }
                    Ok((None, _)) => HttpResponse::with_headers(
                        404,
                        "text/plain; charset=utf-8",
                        dav_headers(Vec::new()),
                        b"Not Found".to_vec(),
                    ),
                    Err(e) => api_err_res(e),
                };
            }
            _ => {
                return HttpResponse::with_headers(405, "text/plain; charset=utf-8", dav_headers(Vec::new()), Vec::new());
            }
        }
    }

    HttpResponse::with_headers(404, "text/plain; charset=utf-8", dav_headers(Vec::new()), b"Not Found".to_vec())
}

// MARK: - REPORT Handlers (calendar-multiget / sync-collection / calendar-query)

fn handle_calendar_report(
    conn: &Connection,
    user_id: &str,
    user_seg: &str,
    col: &CalCollection,
    body_str: &str,
) -> HttpResponse {
    let items = load_calendar_items(conn, user_id, &col.id);
    let want_data = body_str.contains("calendar-data") || body_str.contains("allprop");

    // 1. calendar-multiget
    if body_str.contains("calendar-multiget") {
        let hrefs = extract_all_hrefs(body_str);
        let by_uid: HashMap<&str, &CalItem> = items.iter().map(|i| (i.uid.as_str(), i)).collect();
        let mut out = String::new();
        for raw_href in hrefs {
            let decoded = strip_host_and_decode(&raw_href);
            let file = decoded.rsplit('/').next().unwrap_or("");
            let uid = file.strip_suffix(".ics").unwrap_or(file);
            if let Some(item) = by_uid.get(uid) {
                out.push_str(&render_item_response(&decoded, item, true));
            } else {
                out.push_str(&format!(
                    "<D:response><D:href>{}</D:href><D:status>HTTP/1.1 404 Not Found</D:status></D:response>\n",
                    xml_escape(&decoded)
                ));
            }
        }
        return xml_multistatus(&out);
    }

    // 2. WebDAV RFC 6578 sync-collection
    if body_str.contains("sync-collection") {
        let client_token = extract_xml_tag_text(body_str, "sync-token").unwrap_or_default();
        let mut out = String::new();
        for item in &items {
            let item_href = format!(
                "/caldav/calendars/{}/{}/{}.ics",
                xml_escape(user_seg),
                xml_escape(&col.id),
                xml_escape(&item.uid)
            );
            out.push_str(&render_item_response(&item_href, item, want_data));
        }
        // If client had a previous sync token, include soft-deleted calendar events as 404 removals
        if !client_token.is_empty() {
            if let Ok(mut stmt) = conn.prepare(
                "SELECT id FROM calendar_events WHERE calendar_id=?1 AND user_id=?2 AND is_deleted=1 LIMIT 300",
            ) {
                if let Ok(rows) = stmt.query_map(params![col.id, user_id], |r| r.get::<_, String>(0)) {
                    for did in rows.flatten() {
                        let dhref = format!(
                            "/caldav/calendars/{}/{}/{}.ics",
                            xml_escape(user_seg),
                            xml_escape(&col.id),
                            xml_escape(&did)
                        );
                        out.push_str(&format!(
                            "<D:response><D:href>{}</D:href><D:status>HTTP/1.1 404 Not Found</D:status></D:response>\n",
                            dhref
                        ));
                    }
                }
            }
        }
        out.push_str(&format!(
            "<D:sync-token>http://laplace.local/ns/sync/{}</D:sync-token>\n",
            xml_escape(&col.ctag)
        ));
        return xml_multistatus(&out);
    }

    // 3. calendar-query (RFC 4791)
    if body_str.contains("name=\"VTODO\"") && !body_str.contains("name=\"VEVENT\"") {
        return xml_multistatus("");
    }

    let mut out = String::new();
    for item in &items {
        let item_href = format!(
            "/caldav/calendars/{}/{}/{}.ics",
            xml_escape(user_seg),
            xml_escape(&col.id),
            xml_escape(&item.uid)
        );
        out.push_str(&render_item_response(&item_href, item, want_data));
    }
    xml_multistatus(&out)
}

// MARK: - XML Response Builders

fn render_root_response(href: &str) -> String {
    format!(
        "<D:response>
  <D:href>{}</D:href>
  <D:propstat>
    <D:prop>
      <D:resourcetype><D:collection/></D:resourcetype>
      <D:displayname>LaPlace List CalDAV</D:displayname>
      <D:current-user-principal><D:href>/caldav/principals/user/</D:href></D:current-user-principal>
      <D:principal-URL><D:href>/caldav/principals/user/</D:href></D:principal-URL>
      <C:calendar-home-set><D:href>/caldav/calendars/user/</D:href></C:calendar-home-set>
    </D:prop>
    <D:status>HTTP/1.1 200 OK</D:status>
  </D:propstat>
</D:response>\n",
        xml_escape(href)
    )
}

fn render_principal_response(href: &str) -> String {
    format!(
        "<D:response>
  <D:href>{}</D:href>
  <D:propstat>
    <D:prop>
      <D:resourcetype><D:collection/><D:principal/></D:resourcetype>
      <D:displayname>LaPlace List</D:displayname>
      <D:current-user-principal><D:href>/caldav/principals/user/</D:href></D:current-user-principal>
      <D:principal-URL><D:href>/caldav/principals/user/</D:href></D:principal-URL>
      <C:calendar-home-set><D:href>/caldav/calendars/user/</D:href></C:calendar-home-set>
      <C:calendar-user-address-set>
        <D:href>mailto:laplace@local</D:href>
        <D:href>/caldav/principals/user/</D:href>
      </C:calendar-user-address-set>
    </D:prop>
    <D:status>HTTP/1.1 200 OK</D:status>
  </D:propstat>
</D:response>\n",
        xml_escape(href)
    )
}

fn render_home_response(href: &str) -> String {
    format!(
        "<D:response>
  <D:href>{}</D:href>
  <D:propstat>
    <D:prop>
      <D:resourcetype><D:collection/></D:resourcetype>
      <D:displayname>LaPlace List 日历集</D:displayname>
      <D:current-user-principal><D:href>/caldav/principals/user/</D:href></D:current-user-principal>
      <D:owner><D:href>/caldav/principals/user/</D:href></D:owner>
    </D:prop>
    <D:status>HTTP/1.1 200 OK</D:status>
  </D:propstat>
</D:response>\n",
        xml_escape(href)
    )
}

fn render_collection_response(c: &CalCollection) -> String {
    render_collection_response_with_user(c, "user")
}

fn render_collection_response_with_user(c: &CalCollection, user_seg: &str) -> String {
    let href = format!("/caldav/calendars/{}/{}/", xml_escape(user_seg), xml_escape(&c.id));
    let write_privs = "<D:privilege><D:write/></D:privilege><D:privilege><D:write-content/></D:privilege><D:privilege><D:write-properties/></D:privilege><D:privilege><D:bind/></D:privilege><D:privilege><D:unbind/></D:privilege>";
    format!(
        "<D:response>
  <D:href>{href}</D:href>
  <D:propstat>
    <D:prop>
      <D:resourcetype><D:collection/><C:calendar/></D:resourcetype>
      <D:displayname>{name}</D:displayname>
      <C:calendar-description>LaPlace 日历 - {name}</C:calendar-description>
      <A:calendar-color>{color}</A:calendar-color>
      <CS:getctag>{ctag}</CS:getctag>
      <D:sync-token>http://laplace.local/ns/sync/{ctag}</D:sync-token>
      <D:owner><D:href>/caldav/principals/user/</D:href></D:owner>
      <C:supported-calendar-component-set>
        <C:comp name=\"VEVENT\"/>
      </C:supported-calendar-component-set>
      <D:supported-report-set>
        <D:supported-report><D:report><C:calendar-query/></D:report></D:supported-report>
        <D:supported-report><D:report><C:calendar-multiget/></D:report></D:supported-report>
        <D:supported-report><D:report><D:sync-collection/></D:report></D:supported-report>
      </D:supported-report-set>
      <D:current-user-privilege-set>
        <D:privilege><D:read/></D:privilege>{write_privs}
      </D:current-user-privilege-set>
    </D:prop>
    <D:status>HTTP/1.1 200 OK</D:status>
  </D:propstat>
</D:response>\n",
        href = href,
        name = xml_escape(&c.name),
        color = xml_escape(&c.color_hex),
        ctag = xml_escape(&c.ctag),
        write_privs = write_privs
    )
}

fn render_item_response(href: &str, item: &CalItem, include_data: bool) -> String {
    let data_xml = if include_data {
        format!("\n      <C:calendar-data>{}</C:calendar-data>", xml_escape(&item.ics))
    } else {
        String::new()
    };
    format!(
        "<D:response>
  <D:href>{}</D:href>
  <D:propstat>
    <D:prop>
      <D:resourcetype/>
      <D:getetag>\"{}\"</D:getetag>
      <D:getcontenttype>text/calendar; charset=utf-8; component=VEVENT</D:getcontenttype>{}
    </D:prop>
    <D:status>HTTP/1.1 200 OK</D:status>
  </D:propstat>
</D:response>\n",
        xml_escape(href),
        xml_escape(&item.etag),
        data_xml
    )
}

// MARK: - SQLite <-> Independent Calendar Mapping (Zero Task / List Mixing)

fn load_collections(conn: &Connection, user_id: &str) -> Vec<CalCollection> {
    let Ok(mut stmt) = conn.prepare(
        "SELECT id, name, COALESCE(color, '#3B82F6'), is_default, updated_at FROM calendars WHERE user_id=?1 ORDER BY is_default DESC, sort_order ASC, created_at ASC",
    ) else {
        return Vec::new();
    };
    let cals: Vec<(String, String, String, String)> = stmt
        .query_map(params![user_id], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(4)?)))
        .map(|rows| rows.flatten().collect())
        .unwrap_or_default();

    let mut out = Vec::new();
    for (cid, cname, ccolor, cupd) in cals {
        let ev_sig: String = conn
            .query_row(
                "SELECT COUNT(*) || ':' || COALESCE(SUM(is_deleted), 0) || ':' || COALESCE(MAX(updated_at), '') FROM calendar_events WHERE calendar_id=?1 AND user_id=?2",
                params![cid, user_id],
                |r| r.get(0),
            )
            .unwrap_or_default();
        let ctag = short_hash(&format!("{}:{}:{}", cid, cupd, ev_sig));
        out.push(CalCollection {
            id: cid,
            name: cname,
            color_hex: to_ical_rgba(&ccolor),
            ctag,
        });
    }
    out
}

fn load_calendar_items(conn: &Connection, user_id: &str, cal_id: &str) -> Vec<CalItem> {
    let Ok(cal_name) = conn.query_row(
        "SELECT name FROM calendars WHERE id=?1 AND user_id=?2",
        params![cal_id, user_id],
        |r| r.get::<_, String>(0),
    ) else {
        return Vec::new();
    };

    let Ok(mut stmt) = conn.prepare(
        "SELECT id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, created_at, updated_at
         FROM calendar_events
         WHERE calendar_id=?1 AND user_id=?2 AND is_deleted=0
         ORDER BY start_at ASC, created_at ASC",
    ) else {
        return Vec::new();
    };
    let Ok(rows) = stmt.query_map(params![cal_id, user_id], |r| {
        Ok((
            r.get::<_, String>(0)?,
            r.get::<_, String>(1)?,
            r.get::<_, String>(2)?,
            r.get::<_, String>(3)?,
            r.get::<_, String>(4)?,
            r.get::<_, String>(5)?,
            r.get::<_, i64>(6)?,
            r.get::<_, Option<String>>(7)?,
            r.get::<_, String>(8)?,
            r.get::<_, String>(9)?,
        ))
    }) else {
        return Vec::new();
    };

    let mut items = Vec::new();
    for (id, title, location, notes, start_at, end_at, all_day_i, rep_opt, created_at, updated_at) in rows.flatten() {
        let vevent = build_event_vevent(
            &id,
            &title,
            &location,
            &notes,
            &start_at,
            &end_at,
            all_day_i == 1,
            rep_opt.as_deref(),
            &created_at,
            &updated_at,
        );
        let ics = wrap_vcalendar(&cal_name, &vevent);
        let etag = short_hash(&format!("{}:{}", id, updated_at));
        items.push(CalItem { uid: id, etag, ics });
    }
    items
}

pub fn generate_full_ics_feed(conn: &Connection, user_id: &str, filter_cal_id: Option<&str>) -> String {
    let mut vevents = Vec::new();
    let cal_name = if let Some(cid) = filter_cal_id {
        let name: String = conn
            .query_row(
                "SELECT name FROM calendars WHERE id=?1 AND user_id=?2",
                params![cid, user_id],
                |r| r.get(0),
            )
            .unwrap_or_else(|_| "LaPlace 日历".to_string());
        for item in load_calendar_items(conn, user_id, cid) {
            if let Some(ev) = extract_vevent_block(&item.ics) {
                vevents.push(ev);
            }
        }
        format!("LaPlace 日历 - {}", name)
    } else {
        for col in load_collections(conn, user_id) {
            for item in load_calendar_items(conn, user_id, &col.id) {
                if let Some(ev) = extract_vevent_block(&item.ics) {
                    vevents.push(ev);
                }
            }
        }
        "LaPlace 日历".to_string()
    };

    wrap_vcalendar(&cal_name, &vevents.join("\r\n"))
}

// MARK: - RFC 5545 iCalendar Builder & Parser (Two-Way Sync for Independent Calendar Events)

fn wrap_vcalendar(cal_name: &str, body_events: &str) -> String {
    let mut out = format!(
        "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//LaPlace List//CalDAV Server 2.0//CN\r\nCALSCALE:GREGORIAN\r\nX-WR-CALNAME:{}\r\n",
        ics_escape(cal_name)
    );
    if !body_events.is_empty() {
        out.push_str(body_events);
        if !body_events.ends_with("\r\n") {
            out.push_str("\r\n");
        }
    }
    out.push_str("END:VCALENDAR\r\n");
    out
}

#[allow(clippy::too_many_arguments)]
fn build_event_vevent(
    id: &str,
    title: &str,
    location: &str,
    notes: &str,
    start_raw: &str,
    end_raw: &str,
    is_all_day_flag: bool,
    repeat_json_opt: Option<&str>,
    created_at: &str,
    updated_at: &str,
) -> String {
    let all_day = is_all_day_flag || !start_raw.contains('T');
    let mut lines = vec![
        "BEGIN:VEVENT".to_string(),
        fold_ics_line(&format!("UID:{}", id)),
        format!("DTSTAMP:{}", iso_to_utc_stamp(updated_at)),
        format!("CREATED:{}", iso_to_utc_stamp(created_at)),
        format!("LAST-MODIFIED:{}", iso_to_utc_stamp(updated_at)),
        fold_ics_line(&format!("SUMMARY:{}", ics_escape(title))),
        "STATUS:CONFIRMED".to_string(),
    ];

    if !location.trim().is_empty() {
        lines.push(fold_ics_line(&format!("LOCATION:{}", ics_escape(location.trim()))));
    }
    if !notes.trim().is_empty() {
        lines.push(fold_ics_line(&format!("DESCRIPTION:{}", ics_escape(notes.trim()))));
    }

    if all_day {
        let s_ymd = parse_ymd_prefix(start_raw).unwrap_or_else(|| NaiveDate::from_ymd_opt(2026, 1, 1).unwrap());
        let e_ymd = parse_ymd_prefix(end_raw).unwrap_or(s_ymd);
        // RFC 5545 §3.6.1: DTEND on VALUE=DATE is non-inclusive (+1 day)
        let exclusive_end = e_ymd.max(s_ymd) + Duration::days(1);
        lines.push(format!("DTSTART;VALUE=DATE:{}", s_ymd.format("%Y%m%d")));
        lines.push(format!("DTEND;VALUE=DATE:{}", exclusive_end.format("%Y%m%d")));
    } else {
        let s_dt = parse_local_dt(start_raw);
        let mut e_dt = parse_local_dt(if end_raw.is_empty() { start_raw } else { end_raw });
        if e_dt <= s_dt {
            e_dt = s_dt + Duration::hours(1);
        }
        lines.push(format!("DTSTART:{}", s_dt.format("%Y%m%dT%H%M%S")));
        lines.push(format!("DTEND:{}", e_dt.format("%Y%m%dT%H%M%S")));
    }

    if let Some(rjson) = repeat_json_opt {
        if let Ok(rval) = serde_json::from_str::<Value>(rjson) {
            if let Some(rt) = rval.get("type").and_then(|v| v.as_str()) {
                let interval = rval.get("interval").and_then(|v| v.as_i64()).unwrap_or(1).max(1);
                let mut rrule = match rt {
                    "daily" => Some(format!("FREQ=DAILY;INTERVAL={}", interval)),
                    "workday" => Some("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR".to_string()),
                    "weekly" => Some(format!("FREQ=WEEKLY;INTERVAL={}", interval)),
                    "monthly" => Some(format!("FREQ=MONTHLY;INTERVAL={}", interval)),
                    "yearly" => Some(format!("FREQ=YEARLY;INTERVAL={}", interval)),
                    _ => None,
                };
                if let (Some(ref mut rr), Some(until_raw)) = (&mut rrule, rval.get("until").and_then(|v| v.as_str())) {
                    if let Some(u_ymd) = parse_ymd_prefix(until_raw) {
                        if all_day {
                            rr.push_str(&format!(";UNTIL={}", u_ymd.format("%Y%m%d")));
                        } else {
                            rr.push_str(&format!(";UNTIL={}T235959", u_ymd.format("%Y%m%d")));
                        }
                    }
                }
                if let Some(rr) = rrule {
                    lines.push(format!("RRULE:{}", rr));
                }
            }
        }
    }

    lines.push("END:VEVENT".to_string());
    lines.join("\r\n")
}

fn upsert_ics_into_event(
    conn: &Connection,
    user_id: &str,
    cal_id: &str,
    url_uid: &str,
    ics_raw: &str,
) -> Result<(bool, String), String> {
    let unfolded = unfold_ics(ics_raw);
    let mut in_component = false;
    let mut summary: Option<String> = None;
    let mut location: Option<String> = None;
    let mut description: Option<String> = None;
    let mut dtstart_raw: Option<(String, String)> = None;
    let mut dtend_raw: Option<(String, String)> = None;
    let mut rrule_raw: Option<String> = None;

    for line in unfolded.lines() {
        let trimmed = line.trim();
        if trimmed.eq_ignore_ascii_case("BEGIN:VEVENT") {
            in_component = true;
            continue;
        }
        if trimmed.eq_ignore_ascii_case("END:VEVENT") {
            if in_component {
                break;
            }
        }
        if !in_component {
            continue;
        }
        let Some((left, val)) = trimmed.split_once(':') else {
            continue;
        };
        let prop_upper = left.split(';').next().unwrap_or("").to_ascii_uppercase();
        let params_upper = left.to_ascii_uppercase();

        match prop_upper.as_str() {
            "SUMMARY" => summary = Some(ics_unescape(val)),
            "LOCATION" => location = Some(ics_unescape(val)),
            "DESCRIPTION" => description = Some(ics_unescape(val)),
            "DTSTART" => dtstart_raw = Some((params_upper, val.trim().to_string())),
            "DTEND" | "DUE" => dtend_raw = Some((params_upper, val.trim().to_string())),
            "RRULE" => rrule_raw = Some(val.trim().to_ascii_uppercase()),
            _ => {}
        }
    }

    let clean_title = summary.unwrap_or_else(|| "新日程".to_string()).trim().to_string();
    if clean_title.is_empty() {
        return Err("Empty SUMMARY in VEVENT".to_string());
    }

    let (start_opt, end_opt, is_all_day) = parse_ics_dates(dtstart_raw.as_ref(), dtend_raw.as_ref());
    let today = chrono::Local::now().format("%Y-%m-%d").to_string();
    let start_at = start_opt.unwrap_or_else(|| today.clone());
    let end_at = end_opt.unwrap_or_else(|| start_at.clone());

    let repeat_json = rrule_raw.and_then(|rr| {
        let rtype = if rr.contains("BYDAY=MO,TU,WE,TH,FR") {
            Some("workday")
        } else if rr.contains("FREQ=DAILY") {
            Some("daily")
        } else if rr.contains("FREQ=WEEKLY") {
            Some("weekly")
        } else if rr.contains("FREQ=MONTHLY") {
            Some("monthly")
        } else if rr.contains("FREQ=YEARLY") {
            Some("yearly")
        } else {
            None
        }?;

        let until_opt = rr.split(';').find_map(|part| {
            let val = part.strip_prefix("UNTIL=")?;
            parse_compact_ymd(val).map(|d| d.format("%Y-%m-%d").to_string())
        });

        let mut obj = json!({"type": rtype, "interval": 1});
        if let Some(u) = until_opt {
            obj["until"] = json!(u);
        }
        Some(obj.to_string())
    });

    let ts = now_iso();
    let loc_str = location.unwrap_or_default();
    let notes_str = description.unwrap_or_default();
    let all_day_i = if is_all_day { 1 } else { 0 };

    // Ensure target calendar exists and belongs to user_id, fallback to user's own default calendar
    let target_cal_id = Db::resolve_valid_calendar(conn, user_id, Some(cal_id)).map_err(|e| format!("DB error: {}", e))?;

    let existing: bool = conn
        .query_row(
            "SELECT 1 FROM calendar_events WHERE id=?1 AND user_id=?2",
            params![url_uid, user_id],
            |_| Ok(true),
        )
        .optional()
        .map_err(|e| format!("DB query error: {}", e))?
        .unwrap_or(false);

    let created = !existing;
    if created {
        conn.execute(
            "INSERT INTO calendar_events (id, user_id, calendar_id, title, location, notes, start_at, end_at, is_all_day, repeat_rule_json, reminders_json, is_deleted, created_at, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, '[]', 0, ?11, ?12)",
            params![url_uid, user_id, target_cal_id, clean_title, loc_str, notes_str, start_at, end_at, all_day_i, repeat_json, ts, ts],
        )
        .map_err(|e| format!("DB insert error: {}", e))?;
        let _ = Db::log_activity(conn, user_id, "calendar_event", url_uid, "create", &format!("[CalDAV] 同步新建日程：{}", clean_title));
    } else {
        conn.execute(
            "UPDATE calendar_events SET calendar_id=?1, title=?2, location=?3, notes=?4, start_at=?5, end_at=?6, is_all_day=?7, repeat_rule_json=?8, is_deleted=0, updated_at=?9 WHERE id=?10 AND user_id=?11",
            params![target_cal_id, clean_title, loc_str, notes_str, start_at, end_at, all_day_i, repeat_json, ts, url_uid, user_id],
        )
        .map_err(|e| format!("DB update error: {}", e))?;
    }

    let etag = short_hash(&format!("{}:{}", url_uid, ts));
    Ok((created, etag))
}

fn parse_ics_dates(
    dtstart: Option<&(String, String)>,
    dtend: Option<&(String, String)>,
) -> (Option<String>, Option<String>, bool) {
    let Some((s_params, s_val)) = dtstart else {
        let today = chrono::Local::now().format("%Y-%m-%d").to_string();
        return (Some(today.clone()), Some(today), true);
    };

    let is_date_only = s_params.contains("VALUE=DATE") || (!s_val.contains('T') && s_val.len() >= 8);
    if is_date_only {
        let s_ymd = parse_compact_ymd(s_val).unwrap_or_else(|| chrono::Local::now().date_naive());
        let mut e_ymd = dtend
            .and_then(|(_, ev)| parse_compact_ymd(ev))
            .unwrap_or(s_ymd + Duration::days(1));
        // Convert exclusive RFC 5545 DTEND back to inclusive due_date
        if e_ymd > s_ymd {
            e_ymd -= Duration::days(1);
        }
        let s_str = s_ymd.format("%Y-%m-%d").to_string();
        let e_str = e_ymd.format("%Y-%m-%d").to_string();
        return (Some(s_str), Some(e_str), true);
    }

    let s_str = parse_compact_datetime_to_local_iso(s_val);
    let e_str = dtend
        .map(|(_, ev)| parse_compact_datetime_to_local_iso(ev))
        .unwrap_or_else(|| s_str.clone());
    (Some(s_str), Some(e_str), false)
}

// MARK: - Formatting & XML / iCalendar Utilities

fn parse_ymd_prefix(s: &str) -> Option<NaiveDate> {
    if s.len() >= 10 {
        NaiveDate::parse_from_str(&s[..10], "%Y-%m-%d").ok()
    } else {
        None
    }
}

fn parse_compact_ymd(s: &str) -> Option<NaiveDate> {
    let digits: String = s.chars().filter(|c| c.is_ascii_digit()).take(8).collect();
    if digits.len() == 8 {
        NaiveDate::parse_from_str(&digits, "%Y%m%d").ok()
    } else {
        None
    }
}

fn parse_local_dt(s: &str) -> NaiveDateTime {
    let clean = s.trim_end_matches('Z');
    if clean.len() >= 19 {
        if let Ok(dt) = NaiveDateTime::parse_from_str(&clean[..19], "%Y-%m-%dT%H:%M:%S") {
            return dt;
        }
    }
    if clean.len() >= 16 {
        if let Ok(dt) = NaiveDateTime::parse_from_str(&clean[..16], "%Y-%m-%dT%H:%M") {
            return dt;
        }
    }
    if let Some(d) = parse_ymd_prefix(clean) {
        return d.and_hms_opt(9, 0, 0).unwrap();
    }
    chrono::Local::now().naive_local()
}

fn parse_compact_datetime_to_local_iso(raw: &str) -> String {
    let is_utc = raw.ends_with('Z');
    let clean = raw.trim_end_matches('Z');
    if let Ok(ndt) = NaiveDateTime::parse_from_str(clean, "%Y%m%dT%H%M%S") {
        if is_utc {
            let utc_dt = chrono::DateTime::<chrono::Utc>::from_naive_utc_and_offset(ndt, chrono::Utc);
            return utc_dt.with_timezone(&chrono::Local).format("%Y-%m-%dT%H:%M:%S").to_string();
        }
        return ndt.format("%Y-%m-%dT%H:%M:%S").to_string();
    }
    if let Ok(ndt) = NaiveDateTime::parse_from_str(clean, "%Y%m%dT%H%M") {
        return ndt.format("%Y-%m-%dT%H:%M:00").to_string();
    }
    chrono::Local::now().format("%Y-%m-%dT09:00:00").to_string()
}

fn iso_to_utc_stamp(iso: &str) -> String {
    if let Ok(dt) = chrono::DateTime::parse_from_rfc3339(iso) {
        return dt.with_timezone(&chrono::Utc).format("%Y%m%dT%H%M%SZ").to_string();
    }
    chrono::Utc::now().format("%Y%m%dT%H%M%SZ").to_string()
}

fn unfold_ics(raw: &str) -> String {
    let normalized = raw.replace("\r\n", "\n");
    let mut out = String::with_capacity(normalized.len());
    for (idx, line) in normalized.lines().enumerate() {
        if let Some(stripped) = line.strip_prefix(' ').or_else(|| line.strip_prefix('\t')) {
            out.push_str(stripped);
        } else {
            if idx > 0 {
                out.push('\n');
            }
            out.push_str(line);
        }
    }
    out
}

fn fold_ics_line(line: &str) -> String {
    if line.len() <= 74 {
        return line.to_string();
    }
    let mut out = String::new();
    let mut cur_bytes = 0usize;
    for ch in line.chars() {
        let clen = ch.len_utf8();
        if cur_bytes + clen > 73 {
            out.push_str("\r\n ");
            cur_bytes = 1;
        }
        out.push(ch);
        cur_bytes += clen;
    }
    out
}

fn extract_vevent_block(ics: &str) -> Option<String> {
    let s = ics.find("BEGIN:VEVENT")?;
    let e = ics.find("END:VEVENT")?;
    Some(ics[s..e + "END:VEVENT".len()].to_string())
}

fn ics_escape(s: &str) -> String {
    s.replace('\\', "\\\\")
        .replace("\r\n", "\\n")
        .replace('\n', "\\n")
        .replace(',', "\\,")
        .replace(';', "\\;")
}

fn ics_unescape(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let chars: Vec<char> = s.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '\\' && i + 1 < chars.len() {
            match chars[i + 1] {
                'n' | 'N' => out.push('\n'),
                ',' => out.push(','),
                ';' => out.push(';'),
                '\\' => out.push('\\'),
                other => out.push(other),
            }
            i += 2;
        } else {
            out.push(chars[i]);
            i += 1;
        }
    }
    out
}

fn xml_escape(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

fn xml_unescape(s: &str) -> String {
    s.replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")
}

fn extract_xml_tag_text(xml: &str, local_name: &str) -> Option<String> {
    let mut search_from = 0usize;
    while let Some(rel_close) = xml[search_from..].find("</") {
        let close_start = search_from + rel_close;
        let after_slash = &xml[close_start + 2..];
        let Some(close_gt) = after_slash.find('>') else { break };
        let close_name = after_slash[..close_gt].trim();
        let close_bare = close_name.rsplit(':').next().unwrap_or(close_name);
        if close_bare.eq_ignore_ascii_case(local_name) {
            let before = &xml[..close_start];
            let gt = before.rfind('>')?;
            let lt = before[..gt].rfind('<')?;
            let open_head = &before[lt + 1..gt];
            if !open_head.ends_with('/') {
                return Some(xml_unescape(before[gt + 1..].trim()));
            }
        }
        search_from = close_start + 2 + close_gt + 1;
    }
    None
}

fn extract_all_hrefs(xml: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut rest = xml;
    while let Some(lt) = rest.find('<') {
        let after_lt = &rest[lt + 1..];
        let Some(gt) = after_lt.find('>') else { break };
        let tag_head = &after_lt[..gt];
        let is_closing = tag_head.starts_with('/') || tag_head.ends_with('/');
        let tag_name = tag_head.split_whitespace().next().unwrap_or("");
        let bare = tag_name.rsplit(':').next().unwrap_or(tag_name);
        let content_start = &after_lt[gt + 1..];
        if !is_closing && bare.eq_ignore_ascii_case("href") {
            if let Some(close_lt) = content_start.find("</") {
                let raw_val = xml_unescape(content_start[..close_lt].trim());
                if !raw_val.is_empty() {
                    out.push(raw_val);
                }
                rest = &content_start[close_lt + 2..];
                continue;
            }
        }
        rest = content_start;
    }
    out
}

fn strip_host_and_decode(href: &str) -> String {
    let path_part = if let Some(idx) = href.find("://") {
        let after_scheme = &href[idx + 3..];
        match after_scheme.find('/') {
            Some(slash) => &after_scheme[slash..],
            None => "/",
        }
    } else {
        href
    };
    percent_decode(path_part)
}

fn to_ical_rgba(hex: &str) -> String {
    let clean = normalize_hex_color(hex);
    format!("{}FF", clean)
}

fn normalize_hex_color(raw: &str) -> String {
    let h = raw.trim().trim_start_matches('#');
    if h.len() >= 6 && h[..6].chars().all(|c| c.is_ascii_hexdigit()) {
        format!("#{}", h[..6].to_ascii_uppercase())
    } else {
        "#3B82F6".to_string()
    }
}

fn short_hash(input: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(input.as_bytes());
    let digest = hasher.finalize();
    let mut s = String::with_capacity(16);
    for b in &digest[..8] {
        s.push_str(&format!("{:02x}", b));
    }
    s
}
