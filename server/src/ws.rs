use base64::Engine;
use serde_json::json;
use sha1::{Digest, Sha1};
use std::io::{Read, Write};
use std::net::TcpStream;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, MutexGuard};
use std::time::Duration;

use crate::db::now_iso;

const WS_GUID: &str = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

fn lock_unpoisoned<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
}

pub struct WsHub {
    next_id: AtomicU64,
    clients: Mutex<Vec<(u64, String, TcpStream)>>,
}

impl WsHub {
    pub fn new() -> Self {
        Self {
            next_id: AtomicU64::new(1),
            clients: Mutex::new(Vec::new()),
        }
    }

    pub fn online_count(&self) -> usize {
        lock_unpoisoned(&self.clients).len()
    }

    pub fn online_count_for_user(&self, user_id: &str) -> usize {
        lock_unpoisoned(&self.clients)
            .iter()
            .filter(|(_, uid, _)| uid == user_id)
            .count()
    }

    pub fn handle_upgrade(
        &self,
        mut stream: TcpStream,
        ws_key: &str,
        user_id: &str,
        key_name: &str,
        current_seq: u64,
    ) {
        let mut hasher = Sha1::new();
        hasher.update(ws_key.as_bytes());
        hasher.update(WS_GUID.as_bytes());
        let accept = base64::engine::general_purpose::STANDARD.encode(hasher.finalize());

        let handshake = format!(
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {}\r\n\r\n",
            accept
        );
        if stream.write_all(handshake.as_bytes()).is_err() {
            return;
        }
        let _ = stream.set_nodelay(true);
        // Bound write stalls so a frozen/half-open peer never blocks broadcast_seq
        let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));

        let cid = self.next_id.fetch_add(1, Ordering::Relaxed);
        if let Ok(cloned) = stream.try_clone() {
            lock_unpoisoned(&self.clients).push((cid, user_id.to_string(), cloned));
        }

        let hello = json!({
            "type": "connected",
            "userId": user_id,
            "keyName": key_name,
            "onlineClients": self.online_count_for_user(user_id),
            "seq": current_seq,
            "timestamp": now_iso()
        })
        .to_string();
        let _ = stream.write_all(&encode_frame(0x81, hello.as_bytes()));

        // Lightweight RFC 6455 control frame loop (handles Close & masked Ping/Pong cleanly)
        let mut buf = [0u8; 512];
        loop {
            match stream.read(&mut buf) {
                Ok(0) | Err(_) => break,
                Ok(n) => {
                    if n >= 2 {
                        let opcode = buf[0] & 0x0f;
                        if opcode == 0x8 {
                            let _ = stream.write_all(&[0x88, 0x00]);
                            break;
                        } else if opcode == 0x9 {
                            let masked = (buf[1] & 0x80) != 0;
                            let plen = (buf[1] & 0x7f) as usize;
                            let mut payload = Vec::new();
                            if masked && plen <= 125 && n >= 6 + plen {
                                let mask = &buf[2..6];
                                for i in 0..plen {
                                    payload.push(buf[6 + i] ^ mask[i % 4]);
                                }
                            } else if !masked && plen <= 125 && n >= 2 + plen {
                                payload.extend_from_slice(&buf[2..2 + plen]);
                            }
                            let _ = stream.write_all(&encode_frame(0x8a, &payload));
                        }
                    }
                }
            }
        }

        // Remove disconnected client immediately to prevent FD leak & stale online count
        lock_unpoisoned(&self.clients).retain(|(id, _, _)| *id != cid);
    }

    pub fn broadcast(&self, user_id: &str, entity: &str, action: &str, id: Option<&str>, seq: u64) {
        let mut guard = lock_unpoisoned(&self.clients);
        if guard.is_empty() {
            return;
        }
        let payload = json!({
            "type": "sync",
            "entity": entity,
            "action": action,
            "id": id,
            "seq": seq,
            "timestamp": now_iso()
        })
        .to_string();
        let frame = encode_frame(0x81, payload.as_bytes());
        guard.retain_mut(|(_, uid, sock)| {
            if uid != user_id {
                return true;
            }
            sock.write_all(&frame).is_ok()
        });
    }
}

fn encode_frame(first_byte: u8, bytes: &[u8]) -> Vec<u8> {
    let len = bytes.len();
    let mut out = Vec::with_capacity(len + 10);
    out.push(first_byte);
    if len < 126 {
        out.push(len as u8);
    } else if len < 65536 {
        out.push(126);
        out.extend_from_slice(&(len as u16).to_be_bytes());
    } else {
        out.push(127);
        out.extend_from_slice(&(len as u64).to_be_bytes());
    }
    out.extend_from_slice(bytes);
    out
}
