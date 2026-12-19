//! Air Fiber for Windows: sends files and folders over the local network to the Air Fiber app on
//! an Android TV. The same .exe is also its own setup program (see install.rs).
//!
//! `--cli find` and `--cli send <tv address> <files…>` run without a window; they also work on a
//! Mac or Linux build, which is how the sending code is tested.
#![cfg_attr(windows, windows_subsystem = "windows")]

mod engine;
#[cfg(windows)]
mod gui;
#[cfg(windows)]
mod install;
mod net;

use std::path::PathBuf;
use std::time::Duration;

fn cli(args: &[String]) -> i32 {
    match args.first().map(String::as_str) {
        Some("find") => {
            let mut found = net::discover(Duration::from_millis(1500));
            if found.is_empty() {
                found = net::scan();
            }
            for d in &found {
                println!("{}\t{}", d.host, d.name);
            }
            if found.is_empty() { 1 } else { 0 }
        }
        Some("send") if args.len() >= 3 => {
            let (host, port) = match args[1].rsplit_once(':') {
                Some((h, p)) => (h.to_string(), p.parse().unwrap_or(net::PORT)),
                None => (args[1].clone(), net::PORT),
            };
            let Some(dev) = net::info(&host, port, 4000) else {
                eprintln!("No Air Fiber TV answered at {host}:{port}");
                return 1;
            };
            println!("Sending to {}", dev.name);
            let e = engine::new();
            {
                let mut s = e.state.lock().unwrap();
                s.devices = vec![dev.clone()];
                s.target = Some(dev);
            }
            engine::add_paths(&e, args[2..].iter().map(PathBuf::from).collect());
            loop {
                std::thread::sleep(Duration::from_millis(500));
                let snap = engine::snapshot(&e);
                if let Some(m) = snap["message"].as_str() {
                    println!("{m}");
                }
                for i in snap["items"].as_array().unwrap() {
                    if i["state"] == engine::SENDING {
                        println!("  {}  {} of {}  {}/s", i["name"].as_str().unwrap_or(""), engine::human(i["sent"].as_u64().unwrap_or(0)), engine::human(i["size"].as_u64().unwrap_or(0)), engine::human(i["speed"].as_u64().unwrap_or(0)));
                    }
                }
                if snap["running"] == false {
                    let mut failed = 0;
                    for i in snap["items"].as_array().unwrap() {
                        let ok = i["state"] == engine::DONE;
                        failed += !ok as i32;
                        println!("{}  {}  {}", if ok { "sent  " } else { "FAILED" }, i["name"].as_str().unwrap_or(""), i["note"].as_str().unwrap_or(""));
                    }
                    return failed.min(1);
                }
            }
        }
        _ => {
            eprintln!("usage: airfiber --cli find | --cli send <tv address> <files or folders…>");
            2
        }
    }
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args.first().map(String::as_str) == Some("--cli") {
        std::process::exit(cli(&args[1..]));
    }
    #[cfg(windows)]
    {
        if args.iter().any(|a| a == "--uninstall") {
            return install::uninstall();
        }
        if install::is_setup() {
            return install::run_setup();
        }
        // Files given on the command line ("Send to" in Explorer, or dropped on the icon) are sent right away.
        let paths: Vec<PathBuf> = args.iter().filter(|a| !a.starts_with("--")).map(PathBuf::from).collect();
        gui::run(engine::new(), paths);
    }
    #[cfg(not(windows))]
    std::process::exit(cli(&args));
}
