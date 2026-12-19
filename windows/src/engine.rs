//! What the app does, without any window: the list of TVs, the list of files, the sending thread,
//! and the few things remembered between runs. The window (gui.rs) and the test command line
//! (main.rs) both drive this and show `snapshot()`.
use crate::net::{self, Device, Me};
use serde_json::{json, Value};
use std::hash::{BuildHasher, Hasher};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering::Relaxed};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const READY: u8 = 0; // chosen, but no TV picked yet
pub const WAITING: u8 = 1;
pub const SENDING: u8 = 2;
pub const DONE: u8 = 3;
pub const FAILED: u8 = 4;

pub struct Item {
    pub id: u64,
    pub path: PathBuf,
    /// The name the TV gets; holds folders ("Holiday/day1/a.jpg") when a folder was added.
    pub name: String,
    pub size: u64,
    pub sent: Arc<AtomicU64>,
    pub state: u8,
    pub note: Option<String>,
    speed: f64,
    mark: (Instant, u64),
}

pub struct State {
    pub devices: Vec<Device>,
    pub searching: bool,
    pub target: Option<Device>,
    pub items: Vec<Item>,
    pub running: bool,
    pub message: Option<String>,
    key: String,
    hosts: Vec<String>,
    next_id: u64,
}

pub struct Engine {
    pub state: Mutex<State>,
    cancel: AtomicBool,
}

pub type Shared = Arc<Engine>;

pub fn data_dir() -> PathBuf {
    let base = if cfg!(windows) {
        std::env::var_os("APPDATA").map(PathBuf::from)
    } else {
        std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".config"))
    };
    base.unwrap_or_else(|| ".".into()).join("AirFiber")
}

fn config_file() -> PathBuf {
    data_dir().join("config.json")
}

/// 16 unpredictable bytes as text, from the randomness the standard library seeds its hash maps with.
fn random_key() -> String {
    let mut out = String::new();
    for i in 0..2u64 {
        let mut h = std::collections::hash_map::RandomState::new().build_hasher();
        h.write_u64(i);
        h.write_u128(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0));
        out.push_str(&format!("{:016x}", h.finish()));
    }
    out
}

pub fn my_name() -> String {
    std::env::var("COMPUTERNAME").or_else(|_| std::env::var("HOSTNAME")).ok().filter(|s| !s.is_empty()).unwrap_or_else(|| "PC".into())
}

pub fn new() -> Shared {
    let cfg: Value = std::fs::read_to_string(config_file()).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or(Value::Null);
    let key = cfg["key"].as_str().filter(|k| k.len() >= 16).map(str::to_string).unwrap_or_else(random_key);
    let target = cfg["host"].as_str().map(|h| Device {
        id: cfg["id"].as_str().unwrap_or("").into(),
        name: cfg["name"].as_str().unwrap_or(h).into(),
        host: h.into(),
        port: net::PORT,
        link: String::new(),
    });
    let hosts = cfg["hosts"].as_array().map(|a| a.iter().filter_map(|v| v.as_str().map(str::to_string)).collect()).unwrap_or_default();
    let e = Arc::new(Engine {
        state: Mutex::new(State { devices: Vec::new(), searching: false, target, items: Vec::new(), running: false, message: None, key, hosts, next_id: 1 }),
        cancel: AtomicBool::new(false),
    });
    save(&e.state.lock().unwrap());
    e
}

fn save(s: &State) {
    let j = json!({
        "key": s.key,
        "host": s.target.as_ref().map(|d| d.host.clone()),
        "name": s.target.as_ref().map(|d| d.name.clone()),
        "id": s.target.as_ref().map(|d| d.id.clone()),
        "hosts": s.hosts,
    });
    let _ = std::fs::create_dir_all(data_dir());
    let _ = std::fs::write(config_file(), serde_json::to_string_pretty(&j).unwrap_or_default());
}

/// Looks for TVs: a broadcast first, then the remembered addresses, then (if nothing answered)
/// every address next to ours.
pub fn search(e: &Shared) {
    {
        let mut s = e.state.lock().unwrap();
        if s.searching {
            return;
        }
        s.searching = true;
    }
    let e = e.clone();
    std::thread::spawn(move || {
        let mut found = net::discover(Duration::from_millis(1200));
        let (hosts, old) = {
            let s = e.state.lock().unwrap();
            (s.hosts.clone(), s.target.clone())
        };
        for h in hosts.iter().chain(old.iter().map(|d| &d.host)) {
            if !found.iter().any(|d| &d.host == h) {
                if let Some(d) = net::info(h, net::PORT, 2500) {
                    found.push(d);
                }
            }
        }
        if found.is_empty() {
            found = net::scan();
        }
        let mut s = e.state.lock().unwrap();
        let same = found.iter().find(|d| Some(&d.host) == old.as_ref().map(|o| &o.host))
            .or_else(|| found.iter().find(|d| !d.id.is_empty() && Some(&d.id) == old.as_ref().map(|o| &o.id)));
        if let Some(d) = same {
            s.target = Some(d.clone());
        } else if old.is_none() && found.len() == 1 {
            s.target = Some(found[0].clone());
        }
        s.devices = found;
        s.searching = false;
        save(&s);
        drop(s);
        start(&e);
    });
}

pub fn select(e: &Shared, host: &str) {
    {
        let mut s = e.state.lock().unwrap();
        let Some(d) = s.devices.iter().find(|d| d.host == host).cloned() else { return };
        s.target = Some(d);
        save(&s);
    }
    start(e);
}

/// "Enter the TV's address": checks that an Air Fiber TV answers there, then remembers it.
pub fn add_host(e: &Shared, text: &str) {
    let host = text.trim().trim_start_matches("http://").split(['/', ':']).next().unwrap_or("").to_string();
    if host.is_empty() {
        return;
    }
    let e = e.clone();
    std::thread::spawn(move || {
        let found = net::info(&host, net::PORT, 4000);
        let mut s = e.state.lock().unwrap();
        match found {
            None => s.message = Some(format!("No Air Fiber TV answered at {host}.")),
            Some(d) => {
                s.message = None;
                if !s.hosts.contains(&host) {
                    s.hosts.push(host.clone());
                }
                s.devices.retain(|x| x.host != host);
                s.devices.push(d.clone());
                s.target = Some(d);
                save(&s);
                drop(s);
                start(&e);
            }
        }
    });
}

fn walk(dir: &Path, prefix: &str, out: &mut Vec<(PathBuf, String, u64)>) {
    let Ok(read) = std::fs::read_dir(dir) else { return };
    let mut entries: Vec<_> = read.flatten().collect();
    entries.sort_by_key(|e| e.file_name());
    for entry in entries {
        let name = format!("{prefix}/{}", entry.file_name().to_string_lossy());
        let Ok(meta) = entry.metadata() else { continue };
        if meta.is_dir() {
            walk(&entry.path(), &name, out);
        } else if meta.is_file() {
            out.push((entry.path(), name, meta.len()));
        }
    }
}

/// Adds files, and everything inside folders, to the list; sending starts if a TV is chosen.
pub fn add_paths(e: &Shared, paths: Vec<PathBuf>) {
    let mut found = Vec::new();
    for p in paths {
        let Ok(meta) = std::fs::metadata(&p) else { continue };
        let name = p.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_else(|| "file".into());
        if meta.is_dir() {
            walk(&p, &name, &mut found);
        } else {
            found.push((p, name, meta.len()));
        }
    }
    {
        let mut s = e.state.lock().unwrap();
        for (path, name, size) in found {
            let id = s.next_id;
            s.next_id += 1;
            s.items.push(Item { id, path, name, size, sent: Arc::new(AtomicU64::new(0)), state: READY, note: None, speed: 0.0, mark: (Instant::now(), 0) });
        }
    }
    start(e);
}

pub fn cancel(e: &Shared) {
    e.cancel.store(true, Relaxed);
}

/// Removes everything that is not on its way.
pub fn clear(e: &Shared) {
    e.state.lock().unwrap().items.retain(|i| i.state == WAITING || i.state == SENDING);
}

pub fn retry(e: &Shared) {
    {
        let mut s = e.state.lock().unwrap();
        for i in s.items.iter_mut().filter(|i| i.state == FAILED) {
            i.state = READY;
            i.note = None;
        }
    }
    start(e);
}

/// Starts the sending thread when there is something to send, a TV to send to, and no thread yet.
pub fn start(e: &Shared) {
    {
        let mut s = e.state.lock().unwrap();
        if s.target.is_none() {
            return;
        }
        let mut any = false;
        for i in s.items.iter_mut().filter(|i| i.state == READY) {
            i.state = WAITING;
            any = true;
        }
        if !any || s.running {
            return;
        }
        s.running = true;
    }
    e.cancel.store(false, Relaxed);
    let e = e.clone();
    std::thread::spawn(move || {
        work(&e);
        let mut s = e.state.lock().unwrap();
        s.running = false;
        if s.message.as_deref().is_some_and(|m| m.starts_with("Asking")) {
            s.message = None;
        }
    });
}

fn fail_waiting(e: &Shared, why: &str) {
    for i in e.state.lock().unwrap().items.iter_mut().filter(|i| i.state == WAITING || i.state == SENDING) {
        i.state = FAILED;
        i.note = Some(why.to_string());
    }
}

fn work(e: &Shared) {
    let (dev, key) = {
        let mut s = e.state.lock().unwrap();
        let Some(dev) = s.target.clone() else { return };
        s.message = Some(format!("Asking {}… If this is the first time, press Allow on the TV.", dev.name));
        (dev, s.key.clone())
    };
    let name = my_name();
    let me = Me { key: &key, name: &name };
    match net::hello(&dev, &me) {
        Err(_) => return fail_waiting(e, &format!("Could not reach {}. Is the TV on, and on the same network?", dev.name)),
        Ok(r) if !r.ok() => return fail_waiting(e, &r.error()),
        Ok(_) => {}
    }
    e.state.lock().unwrap().message = None;
    // Several files travel at once: together they fill the link better than one after another,
    // and a folder of small files goes many times faster.
    std::thread::scope(|scope| {
        for _ in 0..STREAMS {
            scope.spawn(|| send_loop(e, &dev, &me));
        }
    });
}

/// How many files are sent at the same time.
const STREAMS: usize = 3;

fn send_loop(e: &Shared, dev: &Device, me: &Me) {
    loop {
        if e.cancel.load(Relaxed) {
            return fail_waiting(e, "Cancelled");
        }
        let next = {
            let mut s = e.state.lock().unwrap();
            s.items.iter_mut().find(|i| i.state == WAITING).map(|i| {
                i.state = SENDING;
                i.mark = (Instant::now(), 0);
                (i.id, i.path.clone(), i.name.clone(), i.size, i.sent.clone())
            })
        };
        let Some((id, path, file_name, size, sent)) = next else { return };
        let result = send_one(e, dev, me, id, &path, &file_name, size, &sent);
        let mut s = e.state.lock().unwrap();
        if let Some(i) = s.items.iter_mut().find(|i| i.id == id) {
            match result {
                Ok(()) => {
                    i.state = DONE;
                    i.note = None;
                    i.sent.store(size, Relaxed);
                }
                Err(why) => {
                    i.state = FAILED;
                    i.note = Some(why);
                }
            }
        }
    }
}

fn set_note(e: &Shared, id: u64, note: Option<String>) {
    if let Some(i) = e.state.lock().unwrap().items.iter_mut().find(|i| i.id == id) {
        i.note = note;
    }
}

#[allow(clippy::too_many_arguments)]
fn send_one(e: &Shared, dev: &Device, me: &Me, id: u64, path: &Path, name: &str, size: u64, sent: &AtomicU64) -> Result<(), String> {
    use std::io::{Seek, SeekFrom};
    let mut attempt = 0;
    loop {
        attempt += 1;
        let step = (|| -> std::io::Result<Result<(), String>> {
            let p = net::probe(dev, me, name, size)?;
            if !p.ok() {
                return Ok(Err(p.error()));
            }
            let offset = p.json["offset"].as_u64().unwrap_or(0).min(size);
            let free = p.json["free"].as_u64().unwrap_or(u64::MAX);
            if free < size - offset {
                return Ok(Err(format!("Not enough free space on the TV ({} free)", human(free))));
            }
            let mut file = match std::fs::File::open(path) {
                Ok(f) => f,
                Err(err) => return Ok(Err(format!("Could not open the file: {err}"))),
            };
            file.seek(SeekFrom::Start(offset))?;
            sent.store(offset, Relaxed);
            set_note(e, id, None);
            let r = net::upload(dev, me, name, size, offset, &mut file, &e.cancel, sent)?;
            Ok(if r.ok() { Ok(()) } else { Err(r.error()) })
        })();
        match step {
            Ok(done) => return done,
            Err(err) if err.kind() == std::io::ErrorKind::Interrupted => return Err("Cancelled".into()),
            Err(_) if attempt >= 4 || e.cancel.load(Relaxed) => return Err("The connection was lost. Send again to continue.".into()),
            Err(_) => {
                // A dropped connection: wait a moment and continue from where the TV got to.
                set_note(e, id, Some("Connection lost, trying again…".into()));
                std::thread::sleep(Duration::from_secs(2 * attempt));
            }
        }
    }
}

pub fn human(bytes: u64) -> String {
    let units = ["B", "KB", "MB", "GB", "TB"];
    let mut v = bytes as f64;
    let mut i = 0;
    while v >= 1024.0 && i < units.len() - 1 {
        v /= 1024.0;
        i += 1;
    }
    if i == 0 { format!("{bytes} B") } else if v >= 100.0 { format!("{v:.0} {}", units[i]) } else { format!("{v:.1} {}", units[i]) }
}

/// Everything the window shows, as JSON. Also works out each file's current speed.
pub fn snapshot(e: &Shared) -> Value {
    let mut s = e.state.lock().unwrap();
    let now = Instant::now();
    let mut items = Vec::new();
    for i in s.items.iter_mut() {
        let sent = i.sent.load(Relaxed);
        if i.state == SENDING {
            let dt = now.duration_since(i.mark.0).as_secs_f64();
            if dt >= 0.5 {
                let rate = sent.saturating_sub(i.mark.1) as f64 / dt;
                i.speed = if i.speed == 0.0 { rate } else { i.speed * 0.6 + rate * 0.4 };
                i.mark = (now, sent);
            }
        } else {
            i.speed = 0.0;
        }
        items.push(json!({ "id": i.id, "name": i.name, "size": i.size, "sent": sent, "speed": i.speed as u64, "state": i.state, "note": i.note }));
    }
    let target = s.target.clone();
    let mut devices: Vec<Value> = s.devices.iter().map(|d| json!({ "host": d.host, "name": d.name, "link": d.link, "online": true, "selected": Some(&d.host) == target.as_ref().map(|t| &t.host) })).collect();
    if let Some(t) = &target {
        if !s.devices.iter().any(|d| d.host == t.host) {
            devices.insert(0, json!({ "host": t.host, "name": t.name, "link": "", "online": false, "selected": true }));
        }
    }
    json!({ "me": my_name(), "searching": s.searching, "devices": devices, "items": items, "running": s.running, "message": s.message })
}
