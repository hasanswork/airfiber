//! The sending side of the Air Fiber protocol (docs/PROTOCOL.md): find receivers, ask to be
//! allowed, push files. Only the standard library, so it also builds and runs on a Mac for tests.
use serde_json::Value;
use std::fs::File;
use std::io::{self, Read, Write};
use std::net::{Ipv4Addr, SocketAddr, TcpStream, ToSocketAddrs, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::Relaxed};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const PORT: u16 = 47820;
pub const DISCOVERY_PORT: u16 = 47821;
const PROBE: &[u8] = b"AIRFIBER?1";

#[derive(Clone, Debug, PartialEq)]
pub struct Device {
    pub id: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    /// How the TV says it is connected, e.g. "Wi-Fi 5 GHz · 866 Mbps".
    pub link: String,
}

pub struct Reply {
    pub code: u16,
    pub json: Value,
}

impl Reply {
    pub fn ok(&self) -> bool {
        self.code == 200
    }
    /// The receiver's own words for what went wrong.
    pub fn error(&self) -> String {
        self.json["error"].as_str().map(str::to_string).unwrap_or_else(|| format!("The TV answered with error {}", self.code))
    }
}

/// Who is asking: the secret pass the TV remembers, and the name it shows.
pub struct Me<'a> {
    pub key: &'a str,
    pub name: &'a str,
}

pub fn encode(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

fn connect(host: &str, port: u16, timeout: Duration) -> io::Result<TcpStream> {
    let addr: SocketAddr = (host, port).to_socket_addrs()?.next().ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "address not found"))?;
    TcpStream::connect_timeout(&addr, timeout)
}

fn read_reply(stream: &mut TcpStream) -> io::Result<Reply> {
    let mut all = Vec::new();
    stream.take(65536).read_to_end(&mut all)?;
    let text = String::from_utf8_lossy(&all);
    let code = text.split(' ').nth(1).and_then(|c| c.parse().ok()).ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "The TV did not answer"))?;
    let body = text.split_once("\r\n\r\n").map(|x| x.1).unwrap_or("");
    Ok(Reply { code, json: serde_json::from_str(body).unwrap_or(Value::Null) })
}

fn request(host: &str, port: u16, method: &str, path: &str, me: Option<&Me>, connect_ms: u64, read_ms: u64) -> io::Result<Reply> {
    let mut s = connect(host, port, Duration::from_millis(connect_ms))?;
    s.set_read_timeout(Some(Duration::from_millis(read_ms)))?;
    let mut head = format!("{method} {path} HTTP/1.1\r\nHost: {host}:{port}\r\nConnection: close\r\nContent-Length: 0\r\n");
    if let Some(me) = me {
        head.push_str(&format!("X-AF-Key: {}\r\nX-AF-Name: {}\r\n", me.key, encode(me.name)));
    }
    head.push_str("\r\n");
    s.write_all(head.as_bytes())?;
    read_reply(&mut s)
}

pub fn info(host: &str, port: u16, timeout_ms: u64) -> Option<Device> {
    let r = request(host, port, "GET", "/info", None, timeout_ms, timeout_ms).ok()?;
    if !r.ok() || r.json["app"] != "airfiber" {
        return None;
    }
    Some(Device {
        id: r.json["id"].as_str().unwrap_or("").into(),
        name: r.json["name"].as_str().unwrap_or(host).into(),
        host: host.into(),
        port,
        link: r.json["link"].as_str().unwrap_or("").into(),
    })
}

/// Asks the TV to accept this PC. Waits while the person at the TV decides.
pub fn hello(d: &Device, me: &Me) -> io::Result<Reply> {
    request(&d.host, d.port, "POST", "/hello", Some(me), 5000, 75_000)
}

/// How much of this file the TV already has (to continue a broken transfer), and its free space.
pub fn probe(d: &Device, me: &Me, name: &str, size: u64) -> io::Result<Reply> {
    request(&d.host, d.port, "GET", &format!("/probe?name={}&size={size}", encode(name)), Some(me), 5000, 10_000)
}

pub fn cancelled() -> io::Error {
    io::Error::new(io::ErrorKind::Interrupted, "cancelled")
}

/// Streams the file from `offset` to the end. `sent` is updated as bytes leave.
pub fn upload(d: &Device, me: &Me, name: &str, size: u64, offset: u64, file: &mut File, cancel: &AtomicBool, sent: &AtomicU64) -> io::Result<Reply> {
    let mut s = connect(&d.host, d.port, Duration::from_secs(5))?;
    s.set_read_timeout(Some(Duration::from_secs(60)))?;
    s.set_write_timeout(Some(Duration::from_secs(30)))?;
    let head = format!(
        "PUT /upload?name={}&size={size}&offset={offset} HTTP/1.1\r\nHost: {}:{}\r\nConnection: close\r\nContent-Length: {}\r\nX-AF-Key: {}\r\nX-AF-Name: {}\r\n\r\n",
        encode(name), d.host, d.port, size - offset, me.key, encode(me.name)
    );
    s.write_all(head.as_bytes())?;
    let mut buf = vec![0u8; 1 << 20];
    let mut done = offset;
    let mut write_error = None;
    while done < size {
        if cancel.load(Relaxed) {
            return Err(cancelled());
        }
        let want = buf.len().min((size - done) as usize);
        let n = file.read(&mut buf[..want])?;
        if n == 0 {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "The file ended early"));
        }
        if let Err(e) = s.write_all(&buf[..n]) {
            write_error = Some(e); // the TV may have refused and closed: its answer says why
            break;
        }
        done += n as u64;
        sent.store(done, Relaxed);
    }
    match read_reply(&mut s) {
        Ok(r) => Ok(r),
        Err(e) => Err(write_error.unwrap_or(e)),
    }
}

/// This computer's address on the local network (the one the default route uses).
pub fn local_ip() -> Option<Ipv4Addr> {
    let s = UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect("10.255.255.255:9").ok()?; // nothing is sent; this only picks the interface
    match s.local_addr().ok()? {
        SocketAddr::V4(a) if !a.ip().is_unspecified() && !a.ip().is_loopback() => Some(*a.ip()),
        _ => None,
    }
}

/// Shouts on the local network and collects the receivers that answer.
pub fn discover(wait: Duration) -> Vec<Device> {
    let mut found: Vec<Device> = Vec::new();
    let Ok(s) = UdpSocket::bind("0.0.0.0:0") else { return found };
    let _ = s.set_broadcast(true);
    let _ = s.set_read_timeout(Some(Duration::from_millis(250)));
    let mut targets = vec![Ipv4Addr::BROADCAST];
    if let Some(ip) = local_ip() {
        let o = ip.octets();
        targets.push(Ipv4Addr::new(o[0], o[1], o[2], 255));
    }
    let end = Instant::now() + wait;
    let mut next_send = Instant::now();
    let mut buf = [0u8; 2048];
    while Instant::now() < end {
        if Instant::now() >= next_send {
            for t in &targets {
                let _ = s.send_to(PROBE, (*t, DISCOVERY_PORT));
            }
            next_send = Instant::now() + Duration::from_millis(400);
        }
        let Ok((n, from)) = s.recv_from(&mut buf) else { continue };
        let Ok(j) = serde_json::from_slice::<Value>(&buf[..n]) else { continue };
        if j["app"] != "airfiber" {
            continue;
        }
        let host = from.ip().to_string();
        if found.iter().any(|d| d.host == host) {
            continue;
        }
        found.push(Device {
            id: j["id"].as_str().unwrap_or("").into(),
            name: j["name"].as_str().unwrap_or(&host).into(),
            host,
            port: j["port"].as_u64().unwrap_or(PORT as u64) as u16,
            link: j["link"].as_str().unwrap_or("").into(),
        });
    }
    found
}

/// For networks that block broadcasts: knocks on every address next to ours.
pub fn scan() -> Vec<Device> {
    let Some(ip) = local_ip() else { return Vec::new() };
    let o = ip.octets();
    let found = Arc::new(Mutex::new(Vec::new()));
    let threads: Vec<_> = (1..=254u8)
        .filter(|i| *i != o[3])
        .map(|i| {
            let found = found.clone();
            std::thread::spawn(move || {
                let host = format!("{}.{}.{}.{}", o[0], o[1], o[2], i);
                if let Some(d) = info(&host, PORT, 600) {
                    found.lock().unwrap().push(d);
                }
            })
        })
        .collect();
    for t in threads {
        let _ = t.join();
    }
    let mut v = found.lock().unwrap().clone();
    v.sort_by(|a, b| a.host.cmp(&b.host));
    v
}
