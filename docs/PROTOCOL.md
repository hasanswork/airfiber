# Air Fiber protocol, version 1

Plain HTTP/1.1 on TCP **47820**, one request per connection (`Connection: close`). Answers are
JSON; an error answer carries `{"error": "words for the person sending"}`.

## Finding a TV

- A sender broadcasts the text `AIRFIBER?1` to UDP **47821** (to `255.255.255.255` and to its
  subnet's broadcast address). Each TV answers the sender directly with the same JSON as `/info`.
- Fallback when broadcasts are blocked: `GET /info` on every address of the sender's /24.
- Fallback when that fails too: the person types the address shown on the TV.

## Who may send

Every sender makes a random 16-byte pass once and sends it with each request:

```
X-AF-Key: <32 hex characters>
X-AF-Name: <the sender's name, URL-encoded>
```

`POST /hello` asks to be allowed. A known pass is answered `200` at once. An unknown one makes
the TV show "Allow …?" and the request waits up to 60 s for the answer: `200` and the pass is
remembered, or `403`. If the TV app is not on screen the answer is `403` straight away, telling
the person to open it. With "Ask before a new device can send" off, every pass is accepted.

## Requests

| Request | Answer |
|---|---|
| `GET /info` | `{"app":"airfiber","v":1,"name","id","port","link","free"}`; `link` is e.g. `Wi-Fi 5 GHz · 866 Mbps` or `Cable`. No pass needed. |
| `GET /` | A web page that sends files from a browser (it makes its own pass). |
| `POST /hello` | `{"ok":true,"name"}` or `403`. |
| `GET /probe?name=&size=` | `{"offset":N,"free":bytes}`. `offset` is how much of this file the TV already holds from a broken transfer (0 if none). |
| `PUT /upload?name=&size=&offset=` | Body: the file's bytes from `offset` to the end; `Content-Length` must be `size - offset`. `{"ok":true,"saved":"name on the TV"}`. |

- `name` may hold folders (`Trip/day1/a.jpg`); the TV creates them below `Download/AirFiber`.
  `..`, empty parts and characters that are not allowed in file names are removed or replaced.
- While a file arrives it is `<name>.afpart`; it is renamed when the last byte is in. An existing
  file is never overwritten: the new one becomes `name (2).ext`.
- `409` means the part on the TV no longer matches `offset`: probe again. `507`: not enough space.
- A sender may open several connections and send several files at once (the apps use three).
