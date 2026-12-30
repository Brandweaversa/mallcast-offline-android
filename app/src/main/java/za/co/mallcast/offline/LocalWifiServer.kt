package za.co.mallcast.offline

import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.security.MessageDigest

/**
 * PIN-protected media manager available to devices on the same local network.
 * Uploaded files are copied into the same private playlist directory as USB imports.
 */
class LocalWifiServer(
    private val mediaDirectory: File,
    private val pin: String,
    private val deviceId: String,
    private val deviceName: () -> String,
    private val playlistFiles: () -> List<File>,
    private val settingsJson: () -> String,
    private val onMediaChanged: () -> Unit,
    private val onApplyRemote: (String) -> Unit
) : NanoHTTPD("0.0.0.0", 8765) {

    private val supportedExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "mp4", "m4v", "3gp", "webm", "mkv")
    private val maxUploadBytes = 512L * 1024L * 1024L

    override fun serve(session: IHTTPSession): Response {
        return try {
            when {
                session.method == Method.GET && session.uri == "/" ->
                    newFixedLengthResponse(Response.Status.OK, MIME_HTML, page)
                session.method == Method.GET && session.uri == "/api/device" -> deviceResponse()
                session.method == Method.GET && session.uri == "/api/list" ->
                    if (authorized(session)) listResponse(session) else forbidden()
                session.method == Method.GET && session.uri == "/media" ->
                    if (authorized(session)) mediaResponse(session) else forbidden()
                session.method == Method.POST && session.uri == "/api/apply" -> applyRemote(session)
                session.method == Method.POST && session.uri == "/upload" -> upload(session)
                session.method == Method.POST && session.uri == "/api/delete" -> delete(session)
                session.method == Method.POST && session.uri == "/api/restore" -> restore(session)
                session.method == Method.POST && session.uri == "/api/clear" -> clear(session)
                else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
            }
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Request failed: " + (e.message ?: "unknown error"))
        }
    }

    private fun authorized(session: IHTTPSession): Boolean {
        val supplied = session.parameters["pin"]?.firstOrNull() ?: return false
        return MessageDigest.isEqual(pin.toByteArray(Charsets.UTF_8), supplied.toByteArray(Charsets.UTF_8))
    }

    private fun forbidden(): Response =
        newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Incorrect PIN")

    private fun upload(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        val length = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (length > maxUploadBytes) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "File is larger than the 512 MB limit")
        }

        val tempFiles = HashMap<String, String>()
        session.parseBody(tempFiles)
        val tempPath = tempFiles["media"]
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "No media file received")
        val requestedName = session.parameters["filename"]?.firstOrNull() ?: ("media_" + System.currentTimeMillis())
        val safeName = requestedName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(100)
        val extension = safeName.substringAfterLast('.', "").lowercase()
        if (extension !in supportedExtensions) {
            File(tempPath).delete()
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Only supported image and video files can be uploaded")
        }

        mediaDirectory.mkdirs()
        val destination = uniqueTarget(safeName)
        val source = File(tempPath)
        if (!source.exists() || source.length() <= 0L) {
            source.delete()
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "The uploaded file was empty")
        }
        source.copyTo(destination, overwrite = false)
        source.delete()
        onMediaChanged()
        return jsonResponse("{\"ok\":true,\"name\":\"" + jsonEscape(destination.name) + "\",\"bytes\":" + destination.length() + "}")
    }

    private fun deviceResponse(): Response = jsonResponse("""{"ok":true,"id":"${jsonEscape(deviceId)}","name":"${jsonEscape(deviceName())}"}""")

    private fun listResponse(session: IHTTPSession): Response {
        mediaDirectory.mkdirs()
        val files = playlistFiles().filter { it.isFile && it.exists() && it.extension.lowercase() in supportedExtensions }
        val pinValue = session.parameters["pin"]?.firstOrNull() ?: ""
        val entries = files.joinToString(",") { file ->
            val kind = if (file.extension.lowercase() in setOf("mp4", "m4v", "3gp", "webm", "mkv")) "video" else "image"
            "{\"name\":\"" + jsonEscape(file.name) + "\",\"bytes\":" + file.length() + ",\"kind\":\"" + kind + "\",\"url\":\"/media?pin=" + pinValue + "&name=" + java.net.URLEncoder.encode(file.name, "UTF-8") + "\"}"
        }
        return jsonResponse("{\"ok\":true,\"count\":" + files.size + ",\"files\":[" + entries + "],\"settings\":" + settingsJson() + "}")
    }

    private fun mediaResponse(session: IHTTPSession): Response {
        val name = session.parameters["name"]?.firstOrNull() ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing file name")
        if (name != File(name).name) return forbidden()
        val file = File(mediaDirectory, name)
        if (!file.isFile || file.extension.lowercase() !in supportedExtensions) return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        val mime = when (file.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"
            "mp4", "m4v" -> "video/mp4"; "3gp" -> "video/3gpp"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"
            else -> "application/octet-stream"
        }
        return newFixedLengthResponse(Response.Status.OK, mime, java.io.FileInputStream(file), file.length())
    }

    private fun applyRemote(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        val body = HashMap<String, String>()
        session.parseBody(body)
        val payload = body["postData"] ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing settings")
        if (payload.length > 64_000) return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Settings payload too large")
        onApplyRemote(payload)
        return jsonResponse("{\"ok\":true}")
    }
    private fun delete(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        val name = session.parameters["name"]?.firstOrNull()
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing file name")
        if (name != File(name).name) return forbidden()
        val target = File(mediaDirectory, name)
        if (!target.isFile || target.extension.lowercase() !in supportedExtensions) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "File not found")
        }
        if (session.parameters["undo"]?.firstOrNull() == "1") {
            val undoDirectory = File(mediaDirectory, ".mallcast-undo")
            if (!undoDirectory.exists() && !undoDirectory.mkdirs()) {
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Could not prepare undo storage")
            }
            val token = java.util.UUID.randomUUID().toString()
            val backup = File(undoDirectory, token + "__" + target.name)
            if (!target.renameTo(backup)) {
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Could not safely remove this item")
            }
            onMediaChanged()
            return jsonResponse("{\"ok\":true,\"undoToken\":\"" + token + "\",\"name\":\"" + jsonEscape(name) + "\"}")
        }
        if (!target.delete()) {
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Could not delete file")
        }
        onMediaChanged()
        return jsonResponse("{\"ok\":true}")
    }

    private fun restore(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        val token = session.parameters["token"]?.firstOrNull()
            ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Missing undo token")
        if (!token.matches(Regex("[A-Fa-f0-9-]{36}"))) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Invalid undo token")
        }
        val undoDirectory = File(mediaDirectory, ".mallcast-undo")
        val backup = undoDirectory.listFiles()?.firstOrNull { it.isFile && it.name.startsWith(token + "__") }
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "This undo action is no longer available")
        val originalName = backup.name.substringAfter("__")
        if (originalName != File(originalName).name || originalName.substringAfterLast('.', "").lowercase() !in supportedExtensions) {
            return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Invalid recovered file")
        }
        mediaDirectory.mkdirs()
        val destination = uniqueTarget(originalName)
        if (!backup.renameTo(destination)) {
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Could not restore the file")
        }
        onMediaChanged()
        return jsonResponse("{\"ok\":true,\"name\":\"" + jsonEscape(destination.name) + "\"}")
    }

    private fun clear(session: IHTTPSession): Response {
        if (!authorized(session)) return forbidden()
        mediaDirectory.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in supportedExtensions }
            ?.forEach { it.delete() }
        onMediaChanged()
        return jsonResponse("{\"ok\":true}")
    }

    private fun uniqueTarget(name: String): File {
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "")
        var candidate = File(mediaDirectory, name)
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(mediaDirectory, base + "_" + suffix + "." + extension)
            suffix++
        }
        return candidate
    }

    private fun jsonResponse(body: String): Response =
        newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body)

    private fun jsonEscape(value: String): String = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")

    private val page = """
<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="theme-color" content="#07111f"><title>MallCast · TV Control</title>
<style>
:root{color-scheme:dark;--bg:#07111f;--panel:#101f32;--panel2:#142941;--line:rgba(148,181,210,.16);--muted:#91a8bd;--text:#f3f8fc;--teal:#48d7c1;--blue:#4a9cf5;--danger:#f07883}
*{box-sizing:border-box}body{margin:0;min-height:100vh;background:radial-gradient(ellipse at 15% -10%,rgba(34,126,157,.23),transparent 42%),radial-gradient(ellipse at 100% 15%,rgba(38,102,178,.18),transparent 35%),var(--bg);color:var(--text);font:15px Inter,"Segoe UI",Roboto,Arial,sans-serif;padding:24px 16px 48px}
main{width:100%;max-width:1040px;margin:0 auto}.topbar{display:flex;align-items:center;justify-content:space-between;gap:16px;margin:0 0 30px}.brand{display:flex;align-items:center;gap:12px}.brandmark{width:42px;height:42px;border-radius:14px;background:linear-gradient(145deg,#163c55,#0e2639);border:1px solid rgba(72,215,193,.35);display:grid;place-items:center;color:var(--teal);font-size:22px;font-weight:900;box-shadow:0 8px 28px #02091480}.brandname{font-weight:800;letter-spacing:.12em;font-size:14px}.brandtag{font-size:11px;color:var(--muted);margin-top:3px;letter-spacing:.08em}.local-pill{display:flex;align-items:center;gap:7px;border:1px solid rgba(72,215,193,.24);background:rgba(72,215,193,.08);color:#9ceadd;border-radius:999px;padding:8px 12px;font-size:11px;font-weight:700;letter-spacing:.06em}.dot{width:7px;height:7px;border-radius:50%;background:var(--teal);box-shadow:0 0 12px var(--teal)}
h1{font-size:clamp(26px,5vw,38px);letter-spacing:-.04em;line-height:1.12;margin:0 0 10px}h2{font-size:18px;letter-spacing:-.02em;margin:0 0 8px}.intro{color:var(--muted);line-height:1.65;margin:0;max-width:620px}.eyebrow{font-size:10px;font-weight:800;letter-spacing:.18em;text-transform:uppercase;color:var(--teal);margin:0 0 10px}.hero{margin-bottom:24px}.card{background:linear-gradient(145deg,rgba(20,41,65,.96),rgba(13,29,47,.96));border:1px solid var(--line);border-radius:20px;padding:22px;margin:16px 0;box-shadow:0 16px 45px rgba(0,0,0,.16)}.cardhead{display:flex;justify-content:space-between;align-items:flex-start;gap:16px;margin-bottom:16px}.sub{color:var(--muted);font-size:13px;line-height:1.55;margin:5px 0 0}.muted{color:var(--muted)}
#login{max-width:520px;margin:28px auto;padding:clamp(22px,5vw,34px)}.login-icon{width:54px;height:54px;border-radius:17px;display:grid;place-items:center;background:rgba(72,215,193,.1);border:1px solid rgba(72,215,193,.22);color:var(--teal);font-size:25px;margin-bottom:20px}.pinrow{display:flex;gap:10px;margin-top:22px}.pininput{width:100%;min-width:0;letter-spacing:.34em;text-align:center;font-size:23px;font-weight:800;padding:16px 12px!important}.hint{font-size:12px;color:var(--muted);margin-top:12px}
input,select,button{font:inherit;border-radius:12px;padding:12px 14px;border:1px solid var(--line);outline:none}input,select{background:#091827;color:var(--text);max-width:100%}input:focus,select:focus{border-color:var(--teal);box-shadow:0 0 0 3px rgba(72,215,193,.1)}button{background:linear-gradient(135deg,var(--teal),#55b9e9);color:#061522;font-weight:800;cursor:pointer;transition:transform .18s,filter .18s;border:0}button:hover{filter:brightness(1.08);transform:translateY(-1px)}button:disabled{opacity:.55;cursor:wait;transform:none}button.red{background:rgba(240,120,131,.13);border:1px solid rgba(240,120,131,.3);color:#ffabb2}button.primary{width:100%;padding:15px;font-size:15px;margin-top:18px}
#manager{display:none}.connectedbar{display:flex;align-items:center;gap:12px;padding:15px 18px;border:1px solid rgba(72,215,193,.2);background:rgba(72,215,193,.07);border-radius:16px;margin:20px 0 18px}.connectedicon{width:38px;height:38px;flex:0 0 38px;border-radius:12px;background:rgba(72,215,193,.13);display:grid;place-items:center;color:var(--teal);font-size:19px}.connectedtitle{font-weight:750;font-size:14px}.connectedmeta{font-size:12px;color:var(--muted);margin-top:3px;overflow-wrap:anywhere}
#message{min-height:20px;color:#9de8dc;font-size:13px;margin:10px 0 0}.statusline{min-height:20px}.countpill{border:1px solid var(--line);background:rgba(255,255,255,.04);color:#b8cce0;border-radius:999px;padding:6px 10px;font-size:11px;white-space:nowrap}
.playlist-list{display:flex;flex-direction:column;gap:9px}.playlist-row{display:flex;align-items:center;gap:12px;min-width:0;padding:9px 11px;background:rgba(5,17,30,.48);border:1px solid var(--line);border-radius:14px;transition:border-color .18s,background .18s,transform .18s;touch-action:pan-y}.playlist-row:hover{border-color:rgba(72,215,193,.35)}.playlist-row.drag{opacity:.45;border-color:var(--teal)}.thumb{width:68px;height:58px;flex:0 0 68px;object-fit:cover;background:#07111f;border-radius:9px}.fname{flex:1;min-width:0;font-size:13px;color:#e4edf5;overflow-wrap:anywhere;margin:0}.reorder-handle{width:34px;height:38px;flex:0 0 34px;display:grid;place-items:center;border:1px solid rgba(145,168,189,.2);border-radius:9px;color:#9bb2c7;font-size:19px;cursor:grab;touch-action:none;user-select:none}.reorder-handle:active{color:var(--teal);border-color:var(--teal)}.remove-swipe{color:#ffabb2;font-size:11px;font-weight:750;white-space:nowrap;padding:0 5px}.empty{border:1px dashed rgba(145,168,189,.25);border-radius:15px;padding:28px;text-align:center;color:var(--muted);line-height:1.6}.uploadrow{display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin-top:18px}.uploadrow input{flex:1;min-width:190px;font-size:12px}.uploadrow button{white-space:nowrap}.toolbar{display:flex;justify-content:space-between;gap:10px;margin-top:10px}.toolbar button{min-width:110px}.toolbar button:disabled{opacity:.4;cursor:not-allowed;filter:saturate(.4)}
.preview-layout{display:flex;flex-direction:column;align-items:center;gap:14px}.preview-device{width:min(100%,260px);aspect-ratio:9/16;padding:8px;border-radius:28px;background:linear-gradient(145deg,#26384c,#050b13);border:1px solid rgba(160,190,215,.32);box-shadow:0 20px 48px rgba(0,0,0,.38)}.preview-screen{position:relative;width:100%;height:100%;overflow:hidden;border-radius:20px;background:#fff;display:grid;place-items:center}.preview-screen img,.preview-screen video{width:100%;height:100%;object-fit:contain;background:#fff;display:none}.preview-screen .preview-empty{color:#64748b;text-align:center;font-size:12px;line-height:1.6;padding:20px}.preview-controls{display:flex;align-items:center;justify-content:center;gap:10px;flex-wrap:wrap}.preview-controls button{min-width:46px}.preview-meta{font-size:12px;color:var(--muted);text-align:center;overflow-wrap:anywhere}.media-preview-thumb{cursor:zoom-in}.preview-screen .rotated-90{transform:rotate(90deg);width:178%;height:56%;max-width:none;max-height:none}.preview-screen .rotated-270{transform:rotate(270deg);width:178%;height:56%;max-width:none;max-height:none}.preview-screen .rotated-180{transform:rotate(180deg)}.media-modal{position:fixed;inset:0;z-index:9999;display:none;align-items:center;justify-content:center;padding:18px;background:rgba(1,7,15,.88);backdrop-filter:blur(12px)}.media-modal.open{display:flex}.media-modal-panel{width:min(100%,900px);max-height:92vh;background:#0d1d2f;border:1px solid var(--line);border-radius:18px;padding:14px;box-shadow:0 24px 80px #0009}.media-modal-head{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:12px}.media-modal-title{font-size:13px;overflow-wrap:anywhere;color:#dce8f2}.media-modal-content{display:grid;place-items:center;min-height:180px;max-height:76vh;overflow:hidden;border-radius:12px;background:#030912}.media-modal-content img,.media-modal-content video{display:block;max-width:100%;max-height:76vh;object-fit:contain}.settings{display:grid;grid-template-columns:repeat(auto-fit,minmax(210px,1fr));gap:18px}.field{display:flex;flex-direction:column;gap:9px}.field label{font-size:12px;color:#b7c9d9;font-weight:650}.field input[type=range]{width:100%;padding:0;accent-color:var(--teal)}.field select{width:100%;padding:12px}.field b{color:var(--teal)}.helper{font-size:12px;color:var(--muted);line-height:1.6;margin:12px 0 0}
@media(max-width:600px){body{padding:17px 13px 34px}.topbar{margin-bottom:25px}.brandmark{width:38px;height:38px}.brandtag{font-size:10px}.local-pill{font-size:9px;padding:7px 9px}.card{padding:17px;border-radius:17px}.pinrow{flex-direction:column}.pinrow button{width:100%;padding:15px}.grid{grid-template-columns:repeat(2,minmax(0,1fr))}.thumb{height:112px}.uploadrow{align-items:stretch}.uploadrow input,.uploadrow button{width:100%}}
</style></head><body><main>
<header class="topbar"><div class="brand"><div class="brandmark">M</div><div><div class="brandname">MALLCAST</div><div class="brandtag">LOCAL TV CONTROL</div></div></div><div class="local-pill"><span class="dot"></span> LOCAL NETWORK</div></header>
<section class="hero"><p class="eyebrow">Your screens, connected</p><h1 id="pageTitle">Manage your MallCast TV</h1><p class="intro" id="deviceInfo">Connect securely to your TV over the same Wi-Fi network. No internet connection required.</p></section>
<section class="card" id="login"><div class="login-icon">⌁</div><p class="eyebrow">Secure connection</p><h2>Enter your TV PIN</h2><p class="sub">Enter the six-digit PIN displayed on your MallCast TV screen to access its playlist and playback settings.</p><div class="pinrow"><input class="pininput" id="pin" inputmode="numeric" autocomplete="one-time-code" maxlength="6" placeholder="••••••" aria-label="Six digit PIN"><button id="connectButton" onclick="connect()">Connect <span aria-hidden="true">→</span></button></div><p class="hint">Make sure your phone and TV are connected to the same Wi-Fi network.</p><div id="message"></div></section>
<section id="manager">
<div class="connectedbar"><div class="connectedicon">✓</div><div><div class="connectedtitle">Connected successfully</div><div class="connectedmeta" id="connectedMeta">Your TV is ready to manage.</div></div></div>
<div class="card"><div class="cardhead"><div><p class="eyebrow">Media library</p><h2>TV playlist</h2><p class="sub">A vertical reorder list. Use the grip handle to move items, or swipe left to remove one.</p></div><span class="countpill" id="count">0 items</span></div><div id="items" class="playlist-list" aria-label="Reorderable TV playlist"></div>
<div class="uploadrow"><input id="files" type="file" accept="image/*,video/*" multiple><button onclick="upload()">＋ Upload media</button></div><div class="toolbar"><button id="undoButton" class="red" onclick="undoLast()" disabled>↶ Undo</button><button class="red" onclick="clearAll()">Clear playlist</button></div><div id="messageManager" class="statusline"></div></div>
<div class="card" id="screenPreviewCard"><div class="cardhead"><div><p class="eyebrow">Live layout preview</p><h2>Portrait screen preview</h2><p class="sub">A 9:16 preview of the full-screen playlist output. It follows your playlist order, image fit and rotation settings.</p></div><span class="countpill">9:16 PORTRAIT</span></div><div class="preview-layout"><div class="preview-device"><div class="preview-screen" id="previewScreen"><img id="screenPreviewImage" alt="Playlist screen preview"><video id="screenPreviewVideo" muted playsinline></video><div class="preview-empty" id="screenPreviewEmpty">Upload media to see your playlist here.</div></div></div><div class="preview-controls"><button class="red" type="button" onclick="previousPreview()" aria-label="Previous item">‹</button><button type="button" id="previewPlayButton" onclick="togglePreview()">▶ Preview playlist</button><button class="red" type="button" onclick="nextPreview()" aria-label="Next item">›</button></div><div class="preview-meta" id="previewMeta">No media selected</div></div></div><div class="card"><p class="eyebrow">Playback experience</p><h2>Playback settings</h2><p class="sub" style="margin-bottom:20px">Fine-tune how your content appears on the connected TV.</p><div class="settings">
<div class="field"><label>Image duration · <b id="durationText">10 sec</b></label><input id="duration" type="range" min="1" max="300" value="10" oninput="durationText.textContent=this.value+' sec'"></div>
<div class="field"><label>Playlist order</label><select id="order"><option>Import order</option><option>Name A–Z</option><option>Name Z–A</option></select></div>
<div class="field"><label>Transition effect</label><select id="transition"><option>Random</option><option>Fade</option><option>Slide Left</option><option>Slide Right</option><option>Slide Up</option><option>Slide Down</option><option>Zoom In</option><option>Zoom Out</option><option>Rotate</option><option>Bounce</option><option>Drift</option><option>Curtain</option><option>Flip X</option><option>Flip Y</option><option>Ripple</option><option>Ken Burns</option><option>None</option></select></div>
<div class="field"><label>Animation speed · <b id="speedText">900 ms</b></label><input id="speed" type="range" min="200" max="3000" step="100" value="900" oninput="speedText.textContent=this.value+' ms'"></div>
<div class="field"><label>Image display</label><select id="fit"><option>Fit</option><option>Fill / Crop</option></select></div>
<div class="field"><label>Playback rotation</label><select id="rotation"><option value="0">0° — Normal landscape</option><option value="90">90° — Portrait clockwise</option><option value="180">180° — Upside down</option><option value="270">270° — Portrait counter-clockwise</option></select></div>
</div><button class="primary" onclick="apply()">Apply changes to TV <span aria-hidden="true">→</span></button><p class="helper">Your TV continues playing while settings are updated. Changes are saved directly on the TV box.</p></div>
</section></main><div class="media-modal" id="mediaModal" onclick="if(event.target===this)closeMediaPreview()"><div class="media-modal-panel"><div class="media-modal-head"><div class="media-modal-title" id="mediaModalTitle">Media preview</div><button class="red" type="button" onclick="closeMediaPreview()">✕ Close</button></div><div class="media-modal-content" id="mediaModalContent"></div></div></div>
<script>
let pin='',files=[],dragFrom=-1,undoStack=[],previewIndex=0,previewTimer=null,previewPlaying=false;
const $=id=>document.getElementById(id),msg=s=>{const a=$('message'),b=$('messageManager');if(a)a.textContent=s;if(b)b.textContent=s;};
async function connect(){pin=$('pin').value.trim();if(!/^\d{6}$/.test(pin)){msg('Please enter the six-digit PIN shown on your TV.');return;}const btn=$('connectButton');btn.disabled=true;btn.textContent='Connecting…';try{const d=await fetch('/api/device').then(r=>r.json());const r=await fetch('/api/list?pin='+encodeURIComponent(pin));if(!r.ok)throw Error('Incorrect PIN. Please check the code on your TV and try again.');$('pageTitle').textContent='You’re connected';$('deviceInfo').textContent='Manage the content and playback experience on your connected screen.';$('connectedMeta').textContent=d.name+' · Device ID '+d.id.slice(0,8).toUpperCase();$('login').style.display='none';$('manager').style.display='block';await refresh();msg('Connected to '+d.name+'.');}catch(e){msg(e.message);btn.disabled=false;btn.innerHTML='Connect <span aria-hidden="true">→</span>';}}
$('pin').addEventListener('input',e=>{e.target.value=e.target.value.replace(/[^0-9]/g,'').slice(0,6)});$('pin').addEventListener('keydown',e=>{if(e.key==='Enter')connect()});
async function refresh(){const r=await fetch('/api/list?pin='+encodeURIComponent(pin));if(!r.ok)throw Error('Could not read TV playlist');const d=await r.json();files=d.files;$('count').textContent=files.length+' '+(files.length===1?'item':'items');render();if(d.settings){$('duration').value=d.settings.duration/1000;$('durationText').textContent=$('duration').value+' sec';$('order').value=d.settings.order;$('transition').value=d.settings.transition;$('speed').value=d.settings.speed;$('speedText').textContent=$('speed').value+' ms';$('fit').value=d.settings.fit;$('rotation').value=d.settings.rotation;}updateScreenPreview();}
function updateUndoButton(){const b=$('undoButton');if(b){b.disabled=undoStack.length===0;b.textContent=undoStack.length?'↶ Undo ('+undoStack.length+')':'↶ Undo';}}
function rememberUndo(action){undoStack.push(action);if(undoStack.length>20)undoStack.shift();updateUndoButton()}
function restoreLocalOrder(names){const byName=new Map(files.map(f=>[f.name,f]));const ordered=names.map(n=>byName.get(n)).filter(Boolean);const used=new Set(ordered.map(f=>f.name));files=[...ordered,...files.filter(f=>!used.has(f.name))];render()}
function moveTile(to){if(dragFrom<0||dragFrom===to)return;rememberUndo({type:'order',names:files.map(f=>f.name)});const x=files.splice(dragFrom,1)[0];files.splice(to,0,x);dragFrom=-1;render()}
function render(){const root=$('items');root.innerHTML='';if(!files.length){const empty=document.createElement('div');empty.className='empty';empty.textContent='Your playlist is empty. Upload images or videos to get started.';root.append(empty);updateScreenPreview();return;}files.forEach((f,i)=>{const row=document.createElement('div');row.className='playlist-row';row.dataset.index=i;row.draggable=true;row.ondragstart=e=>{if(e.target.closest('.reorder-handle')){dragFrom=i;row.classList.add('drag');e.dataTransfer.effectAllowed='move';}};row.ondragend=()=>row.classList.remove('drag');row.ondragover=e=>e.preventDefault();row.ondrop=e=>{e.preventDefault();moveTile(i)};let swipeStart=null;row.addEventListener('touchstart',e=>{if(e.target.closest('.reorder-handle'))return;const t=e.changedTouches[0];swipeStart={x:t.clientX,y:t.clientY};},{passive:true});row.addEventListener('touchend',e=>{if(!swipeStart)return;const t=e.changedTouches[0],dx=t.clientX-swipeStart.x,dy=t.clientY-swipeStart.y;swipeStart=null;if(dx < -70 && Math.abs(dx)>Math.abs(dy)*1.35)removeFile(f.name,false);},{passive:true});const handle=document.createElement('div');handle.className='reorder-handle';handle.textContent='⠿';handle.title='Drag to reorder';handle.setAttribute('aria-label','Drag to reorder '+f.name);handle.draggable=true;handle.ondragstart=e=>{dragFrom=i;row.classList.add('drag');e.dataTransfer.effectAllowed='move';};handle.addEventListener('touchstart',()=>{dragFrom=i;},{passive:true});handle.addEventListener('touchend',e=>{if(dragFrom<0)return;const t=e.changedTouches[0],target=document.elementFromPoint(t.clientX,t.clientY)?.closest('.playlist-row'),to=target?[...root.children].indexOf(target):-1;if(to>=0)moveTile(to);else dragFrom=-1;},{passive:true});const media=f.kind==='video'?document.createElement('video'):document.createElement('img');media.className='thumb media-preview-thumb';media.src=f.url;media.title='Tap to preview '+f.name;media.addEventListener('click',()=>openMediaPreview(f));if(f.kind==='video'){media.muted=true;media.playsInline=true;media.preload='metadata';media.onloadedmetadata=()=>{try{media.currentTime=.1}catch(e){}}}const name=document.createElement('div');name.className='fname';name.textContent=(i+1)+'. '+f.name;const hint=document.createElement('span');hint.className='remove-swipe';hint.textContent='Swipe ←';row.append(handle,media,name,hint);root.append(row);});updateScreenPreview();}
function clearPreviewTimer(){if(previewTimer){clearTimeout(previewTimer);previewTimer=null;}}
function updateScreenPreview(){
  clearPreviewTimer();
  const image=$('screenPreviewImage'),video=$('screenPreviewVideo'),empty=$('screenPreviewEmpty'),meta=$('previewMeta'),button=$('previewPlayButton');
  if(!files.length){image.style.display='none';video.pause();video.style.display='none';empty.style.display='block';meta.textContent='No media selected';button.disabled=true;button.textContent='▶ Preview playlist';return;}
  previewIndex=Math.max(0,Math.min(previewIndex,files.length-1));
  const item=files[previewIndex],rotation=Number($('rotation').value),rotationClass=rotation===90?'rotated-90':rotation===270?'rotated-270':rotation===180?'rotated-180':'';
  empty.style.display='none';image.style.display='none';video.style.display='none';image.classList.remove('rotated-90','rotated-180','rotated-270');video.classList.remove('rotated-90','rotated-180','rotated-270');
  if(item.kind==='video'){
    image.removeAttribute('src');video.src=item.url;video.style.display='block';video.style.objectFit=$('fit').value==='Fill / Crop'?'cover':'contain';if(rotationClass)video.classList.add(rotationClass);
    video.onended=()=>{if(previewPlaying)nextPreview();};
    video.onerror=()=>{meta.textContent='Video preview unavailable for this format';};
    if(previewPlaying)video.play().catch(()=>{});else video.pause();
  }else{
    video.pause();video.removeAttribute('src');image.src=item.url;image.style.display='block';image.style.objectFit=$('fit').value==='Fill / Crop'?'cover':'contain';if(rotationClass)image.classList.add(rotationClass);
    if(previewPlaying)previewTimer=setTimeout(nextPreview,Math.max(1000,Number($('duration').value)*1000));
  }
  meta.textContent=(previewIndex+1)+' of '+files.length+' · '+item.name+' · '+(item.kind==='video'?'VIDEO':'IMAGE');
  button.disabled=false;button.textContent=previewPlaying?'Ⅱ Pause preview':'▶ Preview playlist';
}
function nextPreview(){if(!files.length)return;previewIndex=(previewIndex+1)%files.length;updateScreenPreview();}
function previousPreview(){if(!files.length)return;previewIndex=(previewIndex-1+files.length)%files.length;updateScreenPreview();}
function togglePreview(){if(!files.length)return;previewPlaying=!previewPlaying;updateScreenPreview();}
function openMediaPreview(item){
  const modal=$('mediaModal'),content=$('mediaModalContent');content.innerHTML='';$('mediaModalTitle').textContent=item.name;
  const media=document.createElement(item.kind==='video'?'video':'img');media.src=item.url;media.style.maxWidth='100%';media.style.maxHeight='76vh';
  if(item.kind==='video'){media.controls=true;media.autoplay=true;media.playsInline=true;media.preload='metadata';}else media.alt=item.name;
  content.append(media);modal.classList.add('open');previewIndex=Math.max(0,files.findIndex(f=>f.name===item.name));updateScreenPreview();
  if(item.kind==='video')media.play().catch(()=>{});
}
function closeMediaPreview(){const modal=$('mediaModal');modal.querySelectorAll('video').forEach(v=>{v.pause();v.removeAttribute('src');v.load();});modal.classList.remove('open');$('mediaModalContent').innerHTML='';}
document.addEventListener('keydown',e=>{if(e.key==='Escape')closeMediaPreview();});
['duration','fit','rotation'].forEach(id=>$(id).addEventListener('input',updateScreenPreview));
['duration','fit','rotation'].forEach(id=>$(id).addEventListener('change',updateScreenPreview));
async function upload(){const selected=[...$('files').files];if(!selected.length)return alert('Choose media first.');for(let i=0;i<selected.length;i++){msg('Uploading '+(i+1)+'/'+selected.length+' '+selected[i].name);const fd=new FormData();fd.append('media',selected[i],selected[i].name);const r=await fetch('/upload?pin='+encodeURIComponent(pin)+'&filename='+encodeURIComponent(selected[i].name),{method:'POST',body:fd});if(!r.ok){msg('Upload failed: '+await r.text());return;}}$('files').value='';await refresh();msg('Upload complete. Press Apply changes to TV to commit your playlist order.');}
async function removeFile(name,ask=true){if(ask&&!confirm('Delete '+name+' from the TV?'))return;const previousNames=files.map(f=>f.name);const r=await fetch('/api/delete?pin='+encodeURIComponent(pin)+'&name='+encodeURIComponent(name)+'&undo=1',{method:'POST'});if(!r.ok){msg(await r.text());return;}const result=await r.json();if(!result.ok||!result.undoToken){msg('The item was removed, but an Undo copy could not be created.');await refresh();return;}rememberUndo({type:'remove',token:result.undoToken,name:name,names:previousNames});await refresh();msg('Removed '+name+'. You can undo this action.');}
async function undoLast(){if(!undoStack.length)return;const action=undoStack[undoStack.length-1];const button=$('undoButton');button.disabled=true;try{if(action.type==='remove'){const r=await fetch('/api/restore?pin='+encodeURIComponent(pin)+'&token='+encodeURIComponent(action.token),{method:'POST'});if(!r.ok)throw Error(await r.text());await refresh();restoreLocalOrder(action.names);msg('↶ Restored '+action.name+' to the playlist.');}else if(action.type==='order'){restoreLocalOrder(action.names);msg('↶ Previous playlist order restored.');}undoStack.pop();updateUndoButton();}catch(e){msg('Undo failed: '+e.message);updateUndoButton();}}
async function clearAll(){if(!confirm('Delete every file from this TV?'))return;const r=await fetch('/api/clear?pin='+encodeURIComponent(pin),{method:'POST'});if(r.ok)await refresh();else msg(await r.text());}
async function apply(){if(!confirm('Apply the current playlist order and playback settings to the connected TV?'))return;const payload={names:files.map(f=>f.name),duration:Number($('duration').value)*1000,order:$('order').value,transition:$('transition').value,speed:Number($('speed').value),fit:$('fit').value,rotation:Number($('rotation').value)};msg('Applying changes to TV…');try{const r=await fetch('/api/apply?pin='+encodeURIComponent(pin),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});if(!r.ok){msg('Apply failed: '+await r.text());return;}const result=await r.json();if(result.ok!==true)throw Error('The TV did not confirm the update.');msg('✓ Changes applied successfully. Your TV has received the updated playlist and playback settings.');alert('MallCast TV updated successfully.');}catch(e){msg('Could not confirm the update: '+e.message);}}
</script></body></html>
    """.trimIndent()
}
